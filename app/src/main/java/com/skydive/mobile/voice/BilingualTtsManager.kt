package com.skydive.mobile.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.VoiceFeedback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bilingual (Simplified Chinese + US English) Android TextToSpeech manager.
 *
 * - Automatically detects CJK ratio of outgoing text and dynamically switches TTS Locale.
 * - Coordinates with [AudioFocusAecHelper] so TTS playback never loops back into the mic.
 * - Gracefully degrades to overlay caption-only feedback if no TTS engine is installed
 *   or if OEM MagicOS TTS fails to initialize.
 */
class BilingualTtsManager(
    context: Context,
    private val audioFocusAecHelper: AudioFocusAecHelper,
    private val onSpeakingStateChanged: ((Boolean) -> Unit)? = null
) : VoiceFeedback {

    companion object {
        private const val TAG = "BilingualTtsManager"
        private const val UTTERANCE_WATCHDOG_MS = 14_000L

        /**
         * Determines whether [text] should be spoken with Simplified Chinese or US English
         * based on CJK Unified Ideographs character density.
         */
        fun detectLocale(text: String): Locale {
            var cjkCount = 0
            var latinCount = 0
            for (ch in text) {
                when {
                    ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' -> cjkCount++
                    ch in 'A'..'Z' || ch in 'a'..'z' -> latinCount++
                }
            }
            val totalLetters = cjkCount + latinCount
            if (totalLetters == 0) return Locale.SIMPLIFIED_CHINESE
            val cjkRatio = cjkCount.toFloat() / totalLetters.toFloat()
            return if (cjkCount >= 2 || cjkRatio >= 0.18f) {
                Locale.SIMPLIFIED_CHINESE
            } else {
                Locale.US
            }
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val isShutdown = AtomicBoolean(false)

    private var tts: TextToSpeech? = null
    private var chineseSupported = false
    private var englishSupported = false
    private var currentLocale: Locale? = null
    private var watchdogJob: Job? = null

    private val _isAvailable = MutableStateFlow(false)
    val isAvailable: StateFlow<Boolean> = _isAvailable.asStateFlow()

    private val _engineSummary = MutableStateFlow("TTS 初始化中 / Initializing")
    val engineSummary: StateFlow<String> = _engineSummary.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    init {
        initializeEngine(preferredEnginePackage = null)
    }

    private fun initializeEngine(preferredEnginePackage: String?) {
        if (isShutdown.get()) return
        runCatching {
            val listener = TextToSpeech.OnInitListener { status ->
                if (isShutdown.get()) return@OnInitListener
                if (status == TextToSpeech.SUCCESS) {
                    onEngineReady()
                } else {
                    Log.w(TAG, "TTS init failed (status=$status, engine=$preferredEnginePackage)")
                    if (preferredEnginePackage == null) {
                        // Try discovering an alternative installed TTS engine on Chinese OEM ROMs
                        val fallbackEngine = discoverFallbackEnginePackage()
                        if (fallbackEngine != null) {
                            Log.i(TAG, "Retrying TTS with fallback engine: $fallbackEngine")
                            runCatching { tts?.shutdown() }
                            initializeEngine(fallbackEngine)
                            return@OnInitListener
                        }
                    }
                    _isAvailable.value = false
                    _engineSummary.value = "无系统语音合成(字幕模式) / Caption-Only"
                }
            }
            tts = if (preferredEnginePackage != null) {
                TextToSpeech(appContext, listener, preferredEnginePackage)
            } else {
                TextToSpeech(appContext, listener)
            }
        }.onFailure { e ->
            Log.e(TAG, "Exception creating TextToSpeech instance", e)
            _isAvailable.value = false
            _engineSummary.value = "语音合成不可用(字幕模式) / Caption-Only"
        }
    }

    private fun discoverFallbackEnginePackage(): String? {
        return runCatching {
            val probe = tts ?: return null
            val defaultPkg = probe.defaultEngine
            val engines = probe.engines ?: emptyList()
            engines.firstOrNull { it.name != defaultPkg }?.name
        }.getOrNull()
    }

    private fun onEngineReady() {
        val engine = tts ?: return
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            engine.setSpeechRate(1.08f)
            engine.setPitch(1.0f)

            val zhAvail = engine.isLanguageAvailable(Locale.SIMPLIFIED_CHINESE)
            val enAvail = engine.isLanguageAvailable(Locale.US)
            chineseSupported = zhAvail >= TextToSpeech.LANG_AVAILABLE
            englishSupported = enAvail >= TextToSpeech.LANG_AVAILABLE

            val defaultEngineName = runCatching { engine.defaultEngine }.getOrNull().orEmpty()
            val langTag = buildString {
                if (chineseSupported) append("ZH")
                if (chineseSupported && englishSupported) append("+")
                if (englishSupported) append("EN")
                if (isEmpty()) append("Default")
            }
            _engineSummary.value = if (defaultEngineName.isNotBlank()) {
                val shortName = defaultEngineName.substringAfterLast('.')
                "TTS 就绪 ($shortName · $langTag)"
            } else {
                "TTS 就绪 ($langTag)"
            }
            _isAvailable.value = true

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    notifySpeakingStart()
                }

                override fun onDone(utteranceId: String?) {
                    notifySpeakingEnd()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    notifySpeakingEnd()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    Log.w(TAG, "TTS utterance error: id=$utteranceId code=$errorCode")
                    notifySpeakingEnd()
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    notifySpeakingEnd()
                }
            })

            Log.i(
                TAG,
                "TTS ready: engine=$defaultEngineName, zh=$chineseSupported, en=$englishSupported"
            )
        }.onFailure { e ->
            Log.e(TAG, "Error configuring TTS engine", e)
            _isAvailable.value = false
            _engineSummary.value = "TTS 配置异常(字幕模式) / Caption-Only"
        }
    }

    override fun speak(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || isShutdown.get()) return

        // Always update overlay caption even if TTS is unavailable or muted
        runCatching { SkydiveRuntime.overlayFeedback?.showCaption(cleaned) }

        val engine = tts
        if (!_isAvailable.value || engine == null) {
            Log.d(TAG, "TTS unavailable, delivered caption only: $cleaned")
            return
        }

        runCatching {
            val targetLocale = detectLocale(cleaned)
            applyLocaleIfNeeded(engine, targetLocale)

            // Pre-arm AEC speaking guard BEFORE audio starts to avoid initial pop leaking into mic
            notifySpeakingStart()
            audioFocusAecHelper.requestPlaybackFocus()

            val utteranceId = "landsoar-${UUID.randomUUID()}"
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            val code = engine.speak(cleaned, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (code != TextToSpeech.SUCCESS) {
                Log.w(TAG, "TTS speak returned error code=$code")
                notifySpeakingEnd()
            } else {
                armWatchdog(cleaned)
            }
        }.onFailure { e ->
            Log.e(TAG, "TTS speak threw exception", e)
            notifySpeakingEnd()
        }
    }

    override fun stopSpeaking() {
        watchdogJob?.cancel()
        watchdogJob = null
        runCatching { tts?.stop() }
        notifySpeakingEnd()
    }

    private fun applyLocaleIfNeeded(engine: TextToSpeech, target: Locale) {
        if (currentLocale == target) return
        val candidates = if (target == Locale.SIMPLIFIED_CHINESE) {
            listOf(Locale.SIMPLIFIED_CHINESE, Locale.CHINESE, Locale.getDefault())
        } else {
            listOf(Locale.US, Locale.ENGLISH, Locale.getDefault())
        }
        for (locale in candidates) {
            val res = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (res >= TextToSpeech.LANG_AVAILABLE) {
                currentLocale = locale
                return
            }
        }
    }

    private fun armWatchdog(text: String) {
        watchdogJob?.cancel()
        val estimatedMs = (text.length * 260L).coerceIn(3_500L, UTTERANCE_WATCHDOG_MS)
        watchdogJob = scope.launch {
            delay(estimatedMs)
            val stillSpeaking = runCatching { tts?.isSpeaking == true }.getOrDefault(false)
            if (!stillSpeaking && _isSpeaking.value) {
                Log.w(TAG, "TTS watchdog released stuck speaking guard")
                notifySpeakingEnd()
            } else if (stillSpeaking) {
                delay(4_000L)
                if (_isSpeaking.value) {
                    notifySpeakingEnd()
                }
            }
        }
    }

    private fun notifySpeakingStart() {
        audioFocusAecHelper.markSpeakingStart()
        val wasSpeaking = _isSpeaking.value
        _isSpeaking.value = true
        if (!wasSpeaking) {
            onSpeakingStateChanged?.invoke(true)
        }
    }

    private fun notifySpeakingEnd() {
        watchdogJob?.cancel()
        watchdogJob = null
        audioFocusAecHelper.abandonPlaybackFocus()
        audioFocusAecHelper.markSpeakingEnd()
        val wasSpeaking = _isSpeaking.value
        _isSpeaking.value = false
        if (wasSpeaking) {
            onSpeakingStateChanged?.invoke(false)
        }
    }

    fun shutdown() {
        if (!isShutdown.compareAndSet(false, true)) return
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
        _isAvailable.value = false
    }
}
