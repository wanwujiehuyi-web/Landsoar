package com.skydive.mobile.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Manages Android AudioManager focus, hardware Acoustic Echo Cancellation (AEC),
 * Noise Suppression (NS), Automatic Gain Control (AGC), and an anti-feedback
 * speaking guard so TTS output never triggers self-interruption on the mic.
 */
class AudioFocusAecHelper(context: Context) {

    companion object {
        private const val TAG = "AudioFocusAecHelper"
        /** Cooldown after TTS finishes so room reverb / speaker tail doesn't re-trigger mic. */
        private const val POST_TTS_GUARD_MS = 380L
        /** Soft target peak (-3 dBFS) when normalizing quiet recordings before ASR. */
        private const val TARGET_PEAK_LEVEL = 0.707f
        /** Maximum gain multiplier so quiet room hiss is never over-amplified. */
        private const val MAX_SOFT_GAIN = 4.5f

        /**
         * Clean audio front-end conditioning prior to SenseVoice decoding:
         * 1. Removes DC offset bias.
         * 2. Applies gentle soft peak normalization up to -3 dBFS (capped at 4.5x gain)
         *    so quiet indoor speech decodes cleanly without ever clipping loud voices.
         */
        fun preprocessPcmForAsr(samples: FloatArray): FloatArray {
            if (samples.isEmpty()) return samples
            var sum = 0.0
            for (s in samples) sum += s
            val mean = (sum / samples.size).toFloat()

            var peak = 0f
            val out = FloatArray(samples.size)
            for (i in samples.indices) {
                val centered = samples[i] - mean
                out[i] = centered
                val a = abs(centered)
                if (a > peak) peak = a
            }

            // Only gently boost genuinely quiet speech (avoid boosting silence or clipping loud speech)
            if (peak in 0.015f..0.68f) {
                val gain = (TARGET_PEAK_LEVEL / peak).coerceAtMost(MAX_SOFT_GAIN)
                for (i in out.indices) {
                    out[i] = (out[i] * gain).coerceIn(-0.98f, 0.98f)
                }
            } else if (peak > 0.98f) {
                val scale = 0.96f / peak
                for (i in out.indices) {
                    out[i] *= scale
                }
            }
            return out
        }
    }

    data class AttachedAudioEffects(
        val aec: AcousticEchoCanceler?,
        val ns: NoiseSuppressor?,
        val agc: AutomaticGainControl?
    ) {
        val aecEnabled: Boolean get() = aec?.enabled == true
        val nsEnabled: Boolean get() = ns?.enabled == true

        fun release() {
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { agc?.release() }
        }
    }

    private val audioManager: AudioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    @Volatile
    private var speakingFlag: Boolean = false

    @Volatile
    private var lastSpeakingEndedElapsedMs: Long = 0L

    private var recordFocusRequest: AudioFocusRequest? = null
    private var playbackFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int? = null

    val hasHardwareAec: Boolean
        get() = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)

    val hasHardwareNs: Boolean
        get() = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)

    fun markSpeakingStart() {
        speakingFlag = true
        _isSpeaking.value = true
    }

    fun markSpeakingEnd() {
        lastSpeakingEndedElapsedMs = SystemClock.elapsedRealtime()
        speakingFlag = false
        _isSpeaking.value = false
    }

    /**
     * Returns true while TTS is actively speaking OR within the short post-TTS
     * acoustic tail cooldown window, preventing mic self-triggering.
     */
    fun isMicBlockedByTts(): Boolean {
        if (speakingFlag) return true
        val endedAt = lastSpeakingEndedElapsedMs
        if (endedAt == 0L) return false
        return (SystemClock.elapsedRealtime() - endedAt) < POST_TTS_GUARD_MS
    }

    /**
     * Requests transient audio focus suitable for voice command capture
     * with VOICE_COMMUNICATION routing when hardware AEC is beneficial.
     */
    fun requestCaptureFocus(
        useVoiceCommunicationMode: Boolean = false,
        onFocusLost: (() -> Unit)? = null
    ): Boolean {
        abandonCaptureFocus()
        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    ) {
                        onFocusLost?.invoke()
                    }
                }
                .build()

            val result = audioManager.requestAudioFocus(request)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                recordFocusRequest = request
                if (useVoiceCommunicationMode && hasHardwareAec) {
                    previousAudioMode = audioManager.mode
                    runCatching { audioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
                }
                true
            } else {
                Log.w(TAG, "Capture audio focus not granted: result=$result")
                false
            }
        }.getOrElse { e ->
            Log.w(TAG, "Failed requesting capture audio focus", e)
            false
        }
    }

    fun abandonCaptureFocus() {
        recordFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
            recordFocusRequest = null
        }
        previousAudioMode?.let { mode ->
            runCatching { audioManager.mode = mode }
            previousAudioMode = null
        }
    }

    /**
     * Requests ducking audio focus for short TTS feedback prompts.
     */
    fun requestPlaybackFocus(): Boolean {
        abandonPlaybackFocus()
        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .build()

            val result = audioManager.requestAudioFocus(request)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                playbackFocusRequest = request
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun abandonPlaybackFocus() {
        playbackFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
            playbackFocusRequest = null
        }
    }

    /**
     * Attaches hardware audio effects cleanly without degrading ASR consonant clarity.
     *
     * IMPORTANT: On Android OEM ROMs, `AudioSource.VOICE_RECOGNITION` already applies
     * vendor-tuned ASR front-end processing. Stacking Android's generic `NoiseSuppressor`
     * or `AutomaticGainControl` on top of `VOICE_RECOGNITION` clips Chinese fricatives
     * (`x/sh/s/q`) and harms SenseVoice accuracy — so for `VOICE_RECOGNITION` / `MIC` we keep
     * the PCM stream completely raw & clean (relying on our TTS-pause guard for anti-feedback),
     * attaching AEC only when explicitly using `VOICE_COMMUNICATION`.
     */
    fun attachAudioEffects(
        audioSessionId: Int,
        audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION
    ): AttachedAudioEffects {
        if (audioSource != MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
            Log.d(
                TAG,
                "Keeping clean OEM ASR front-end (source=$audioSource, skipping stacked NS/AGC/AEC)"
            )
            return AttachedAudioEffects(aec = null, ns = null, agc = null)
        }

        val aec = if (hasHardwareAec) {
            runCatching {
                AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        } else {
            null
        }

        Log.d(
            TAG,
            "Audio effects attached for VOICE_COMMUNICATION (session=$audioSessionId): aec=${aec?.enabled}"
        )
        return AttachedAudioEffects(aec = aec, ns = null, agc = null)
    }

    fun releaseAll() {
        abandonCaptureFocus()
        abandonPlaybackFocus()
        markSpeakingEnd()
    }
}
