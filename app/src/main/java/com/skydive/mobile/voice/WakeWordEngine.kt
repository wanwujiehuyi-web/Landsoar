package com.skydive.mobile.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.Vad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Ultra-low-CPU two-stage always-on wake word engine for **"你好 Landsoar"** / **"Hey Landsoar"**,
 * powered by **Silero Neural VAD** (Stage 1: ~0.6MB tiny neural speech detector, zero false triggers
 * from desk knocks/fans) + **Alibaba SenseVoice-Small int8** (Stage 2: ~70–100ms high-accuracy
 * burst decode + `<1ms` [SpeechPostProcessor] + [WakeWordMatcher]).
 *
 * Supports both bare wake (`"你好 Landsoar"`) and seamless one-shot wake+command in one breath
 * (`"你好 Landsoar 打开淘宝帮我选支红笔"`), with strict single-AudioRecord mutual exclusion.
 */
class WakeWordEngine(
    context: Context,
    private val sherpaEngine: OfflineSherpaAsrEngine,
    private val audioFocusAecHelper: AudioFocusAecHelper,
    private val onStandbyStateChanged: (active: Boolean, status: String) -> Unit,
    private val onWakeTriggered: (matchedPhrase: String, trailingCommand: String) -> Unit
) {

    companion object {
        private const val TAG = "LandsoarVoice"
        private const val SAMPLE_RATE_HZ = OfflineSherpaAsrEngine.SAMPLE_RATE_HZ
        private const val VAD_WINDOW_SAMPLES = OfflineSherpaAsrEngine.VAD_WINDOW_SIZE // 512 (32ms)
        private const val MIN_BURST_SAMPLES = 5_600 // 350ms minimum speech burst to decode
    }

    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val runningFlag = AtomicBoolean(false)
    @Volatile
    private var standbyJob: Job? = null

    private val _isStandbyActive = MutableStateFlow(false)
    val isStandbyActive: StateFlow<Boolean> = _isStandbyActive.asStateFlow()

    val isRunning: Boolean
        get() = runningFlag.get()

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun start() {
        if (!hasRecordAudioPermission()) {
            Log.w(TAG, "WakeWordEngine start skipped: RECORD_AUDIO missing")
            updateStandby(false, "等待麦克风权限")
            return
        }
        if (!runningFlag.compareAndSet(false, true)) {
            return
        }

        val job = scope.launch {
            runStandbyLoop()
        }
        standbyJob = job
    }

    fun stop() {
        if (!runningFlag.compareAndSet(true, false)) {
            updateStandby(false, "")
            return
        }
        standbyJob?.cancel()
        standbyJob = null
        updateStandby(false, "")
    }

    /**
     * Cancels standby and suspends until [AudioRecord] and Silero [Vad] are fully released,
     * guaranteeing zero overlapping mic handles when active listening starts immediately after.
     */
    suspend fun stopAndAwaitRelease() {
        runningFlag.set(false)
        val job = standbyJob
        standbyJob = null
        if (job != null) {
            runCatching { job.cancelAndJoin() }
        }
        updateStandby(false, "")
    }

    fun playWakeConfirmationCue() {
        runCatching {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(35L, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            }
        }

        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 46)
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 90)
            mainHandler.postDelayed({ runCatching { tone.release() } }, 180L)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runStandbyLoop() {
        if (!sherpaEngine.isReady) {
            updateStandby(false, "正在加载离线唤醒引擎…")
            val ready = sherpaEngine.awaitReady(timeoutMs = 15_000L)
            if (!ready || !runningFlag.get()) {
                runningFlag.set(false)
                updateStandby(false, "离线唤醒引擎未就绪")
                return
            }
        }

        var audioRecord: AudioRecord? = null
        var effects: AudioFocusAecHelper.AttachedAudioEffects? = null
        var vad: Vad? = null
        var triggeredMatch: WakeWordMatcher.WakeMatch? = null

        try {
            val (rec, chosenSource) = openStandbyAudioRecord()
            audioRecord = rec
            if (rec == null) {
                Log.w(TAG, "WakeWordEngine: unable to open AudioRecord (mic may be busy)")
                updateStandby(false, "麦克风被占用，唤醒暂挂")
                return
            }

            vad = sherpaEngine.createVad(
                threshold = 0.45f,
                minSilenceDuration = 0.40f,
                minSpeechDuration = 0.20f,
                maxSpeechDuration = 5.5f
            )
            if (vad == null) {
                Log.w(TAG, "WakeWordEngine: Silero VAD unavailable")
                updateStandby(false, "神经VAD未就绪")
                return
            }

            // Clean OEM VOICE_RECOGNITION front-end without stacked software NS
            effects = audioFocusAecHelper.attachAudioEffects(rec.audioSessionId, chosenSource)
            rec.startRecording()

            Log.i(
                TAG,
                "WakeWordEngine STANDBY ACTIVE (Silero Neural VAD + SenseVoice-Small, source=${audioSourceName(chosenSource)})"
            )
            updateStandby(true, "唤醒待命 · 说「你好 Landsoar」")

            val shortChunk = ShortArray(VAD_WINDOW_SAMPLES)

            while (coroutineContext.isActive && runningFlag.get()) {
                val read = rec.read(shortChunk, 0, shortChunk.size, AudioRecord.READ_BLOCKING)
                if (read != VAD_WINDOW_SAMPLES) continue

                if (audioFocusAecHelper.isMicBlockedByTts() || isPhoneCallActive()) {
                    vad.clear()
                    continue
                }

                // Stage 1: Lightweight Silero Neural VAD (zero SenseVoice decode while quiet!)
                val floatChunk = FloatArray(VAD_WINDOW_SAMPLES) { i -> shortChunk[i] / 32768.0f }
                vad.acceptWaveform(floatChunk)

                // Stage 2: When Silero emits a clean speech burst, decode in ~70–100ms via SenseVoice
                while (!vad.empty() && runningFlag.get()) {
                    val segment = vad.front()
                    vad.pop()
                    if (segment.samples.size < MIN_BURST_SAMPLES) continue

                    val output = sherpaEngine.recognizeFloatSamples(segment.samples)
                    if (output.cleanText.isEmpty()) continue

                    val match = WakeWordMatcher.match(output.cleanText)
                    if (match != null) {
                        triggeredMatch = match
                        Log.i(
                            TAG,
                            "WakeWordEngine HIT (${output.decodeMs}ms): phrase='${match.matchedPhrase}', " +
                                "trailing='${match.trailingCommand}', clean='${output.cleanText}'"
                        )
                        break
                    } else {
                        Log.d(
                            TAG,
                            "WakeWordEngine ignored non-wake speech (${output.decodeMs}ms): '${output.cleanText}'"
                        )
                    }
                }

                if (triggeredMatch != null) break
            }

            runCatching { rec.stop() }
        } catch (e: SecurityException) {
            Log.e(TAG, "WakeWordEngine SecurityException", e)
            updateStandby(false, "缺少麦克风权限")
        } catch (e: Exception) {
            if (coroutineContext.isActive) {
                Log.w(TAG, "WakeWordEngine error: ${e.message}")
            }
        } finally {
            runCatching { vad?.release() }
            effects?.release()
            runCatching { audioRecord?.release() }
            runningFlag.set(false)
            updateStandby(false, if (triggeredMatch != null) "已唤醒" else "")
            Log.i(TAG, "WakeWordEngine standby released (triggered=${triggeredMatch != null})")
        }

        // Fire wake callback AFTER AudioRecord & Silero VAD are 100% released
        val match = triggeredMatch
        if (match != null) {
            playWakeConfirmationCue()
            delay(80L)
            withContext(Dispatchers.Main) {
                onWakeTriggered(match.matchedPhrase, match.trailingCommand)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openStandbyAudioRecord(): Pair<AudioRecord?, Int> {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(VAD_WINDOW_SAMPLES * 2 * 4)

        val preferredSources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        )

        for (source in preferredSources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 4
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate to source
            } else {
                runCatching { candidate?.release() }
            }
        }
        return null to -1
    }

    private fun isPhoneCallActive(): Boolean {
        return runCatching {
            val mode = audioManager.mode
            mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_RINGTONE ||
                mode == AudioManager.MODE_CALL_SCREENING
        }.getOrDefault(false)
    }

    private fun updateStandby(active: Boolean, status: String) {
        _isStandbyActive.value = active
        mainHandler.post {
            onStandbyStateChanged(active, status)
        }
    }

    private fun audioSourceName(source: Int): String = when (source) {
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        else -> "SOURCE_$source"
    }
}
