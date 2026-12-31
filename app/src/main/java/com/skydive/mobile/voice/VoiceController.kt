package com.skydive.mobile.voice

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.VoiceMode
import com.skydive.mobile.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates bilingual speech recognition ([BilingualSpeechRecognizer]),
 * always-on wake word standby ([WakeWordEngine]), bilingual TTS ([BilingualTtsManager]),
 * and hardware AEC/focus ([AudioFocusAecHelper]) for Landsoar.
 *
 * Guarantees strict single-AudioRecord mutual exclusion between [WakeWordEngine]
 * standby and active [BilingualSpeechRecognizer] capture.
 */
class VoiceController(context: Context) {

    data class VoiceBannerState(
        val message: String,
        val isError: Boolean,
        val timestampMs: Long = System.currentTimeMillis()
    )

    companion object {
        private const val TAG = "LandsoarVoice"
        private const val PREFS_NAME = "landsoar_voice_prefs"
        private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
        private const val CONTINUOUS_RESTART_DELAY_MS = 480L
        private const val WAKE_STANDBY_RESUME_DELAY_MS = 450L

        private val EMERGENCY_CANCEL_PHRASES = setOf(
            "停止", "暂停", "别动", "取消", "取消任务", "紧急停止",
            "stop", "cancel", "abort", "halt"
        )

        @Volatile
        var current: VoiceController? = null
            private set
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val audioFocusAecHelper = AudioFocusAecHelper(appContext)

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _activeEngine = MutableStateFlow(BilingualSpeechRecognizer.ActiveEngine.OFFLINE_SHERPA)
    val activeEngine: StateFlow<BilingualSpeechRecognizer.ActiveEngine> = _activeEngine.asStateFlow()

    private val _isPushToTalkActive = MutableStateFlow(false)
    val isPushToTalkActive: StateFlow<Boolean> = _isPushToTalkActive.asStateFlow()

    private val _lastVoiceBanner = MutableStateFlow<VoiceBannerState?>(null)
    val lastVoiceBanner: StateFlow<VoiceBannerState?> = _lastVoiceBanner.asStateFlow()

    private var continuousRestartJob: Job? = null
    private var wakeResumeJob: Job? = null
    private val isDestroyed = AtomicBoolean(false)
    private var continuousConsecutiveErrors = 0
    private var sessionStartElapsedMs: Long = 0L

    val ttsManager: BilingualTtsManager = BilingualTtsManager(
        context = appContext,
        audioFocusAecHelper = audioFocusAecHelper,
        onSpeakingStateChanged = { speaking ->
            handleTtsSpeakingStateChanged(speaking)
        }
    )

    val speechRecognizer: BilingualSpeechRecognizer = BilingualSpeechRecognizer(
        context = appContext,
        audioFocusAecHelper = audioFocusAecHelper,
        voiceModeProvider = { SkydiveRuntime.voiceMode.value },
        brainsProvider = { SkydiveRuntime.activeBrain.value to SkydiveRuntime.allBrains.value },
        listener = createRecognizerListener()
    )

    val wakeWordEngine: WakeWordEngine = WakeWordEngine(
        context = appContext,
        sherpaEngine = speechRecognizer.sherpaEngine,
        audioFocusAecHelper = audioFocusAecHelper,
        onStandbyStateChanged = { active, status ->
            SkydiveRuntime.setWakeWordActive(active)
            SkydiveRuntime.setWakeWordStatus(status)
        },
        onWakeTriggered = { phrase, trailing ->
            handleWakeTriggered(phrase, trailing, simulated = false)
        }
    )

    val ttsStatus: StateFlow<String>
        get() = ttsManager.engineSummary

    init {
        current = this
        bindToRuntime()
        restorePersistedWakeWordPreference()
        observeContinuousResumeConditions()
        observeWakeStandbyLifecycle()
        observeBrainProfileUpdates()
        refreshEngineStatus()
    }

    private fun bindToRuntime() {
        SkydiveRuntime.voiceFeedback = ttsManager
        SkydiveRuntime.onVoiceToggle = { toggleListening() }
        SkydiveRuntime.onVoiceStopRequested = { cancelAllVoiceAndContinuous() }
        SkydiveRuntime.onContinuousListenChanged = { enabled -> onContinuousModeUpdated(enabled) }
        SkydiveRuntime.onWakeWordChanged = { enabled -> onWakeWordSettingChanged(enabled) }
        SkydiveRuntime.onSimulateWakeWord = { text -> handleSimulatedWakeWord(text) }

        val previousVoiceModeListener = SkydiveRuntime.onVoiceModeChanged
        SkydiveRuntime.onVoiceModeChanged = { mode ->
            previousVoiceModeListener?.invoke(mode)
            onVoiceModeUpdated(mode)
        }
    }

    private fun restorePersistedWakeWordPreference() {
        // Default ON when RECORD_AUDIO is granted for true out-of-the-box hands-free wake!
        val savedEnabled = prefs.getBoolean(KEY_WAKE_WORD_ENABLED, true)
        SkydiveRuntime.updateWakeWordEnabled(savedEnabled)
        if (savedEnabled && speechRecognizer.hasRecordAudioPermission()) {
            ensureOverlayStartedForBackgroundWake()
            scheduleWakeStandbyResume(delayMs = 300L)
        }
    }

    fun refreshEngineStatus(): String {
        val status = speechRecognizer.probeAndReportEngineStatus()
        SkydiveRuntime.setVoiceEngineStatus(status)
        // Re-evaluate wake standby whenever permissions/resume refresh happens
        if (SkydiveRuntime.wakeWordEnabled.value &&
            speechRecognizer.hasRecordAudioPermission() &&
            !SkydiveRuntime.isListening.value &&
            !SkydiveRuntime.isExecuting.value &&
            !SkydiveRuntime.continuousListenEnabled.value &&
            !wakeWordEngine.isRunning
        ) {
            ensureOverlayStartedForBackgroundWake()
            scheduleWakeStandbyResume(delayMs = 350L)
        }
        return status
    }

    fun clearVoiceBanner() {
        _lastVoiceBanner.value = null
    }

    fun toggleListening() {
        if (isDestroyed.get()) return
        _isPushToTalkActive.value = false

        if (!speechRecognizer.hasRecordAudioPermission()) {
            handleMissingMicPermissionFromAnySurface()
            return
        }

        if (SkydiveRuntime.isListening.value) {
            speechRecognizer.stopListening(commitAudio = true)
        } else {
            scope.launch {
                startActiveListeningWithMutex()
            }
        }
    }

    fun startPushToTalk() {
        if (isDestroyed.get()) return
        if (!speechRecognizer.hasRecordAudioPermission()) {
            handleMissingMicPermissionFromAnySurface()
            return
        }
        cancelScheduledRestart()
        _isPushToTalkActive.value = true
        scope.launch {
            startActiveListeningWithMutex()
        }
    }

    fun releasePushToTalk() {
        if (!_isPushToTalkActive.value) return
        _isPushToTalkActive.value = false
        if (SkydiveRuntime.isListening.value) {
            speechRecognizer.stopListening(commitAudio = true)
        }
    }

    fun setContinuousMode(enabled: Boolean) {
        if (enabled && !speechRecognizer.hasRecordAudioPermission()) {
            handleMissingMicPermissionFromAnySurface()
            return
        }
        if (SkydiveRuntime.continuousListenEnabled.value != enabled) {
            SkydiveRuntime.setContinuousListen(enabled)
        } else {
            onContinuousModeUpdated(enabled)
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        SkydiveRuntime.setWakeWordEnabled(enabled)
    }

    fun cancelAllVoiceAndContinuous() {
        cancelScheduledRestart()
        cancelWakeResume()
        _isPushToTalkActive.value = false
        if (SkydiveRuntime.continuousListenEnabled.value) {
            SkydiveRuntime.updateContinuousListen(false)
        }
        wakeWordEngine.stop()
        speechRecognizer.stopListening(commitAudio = false)
        ttsManager.stopSpeaking()
        SkydiveRuntime.setListening(false)
        SkydiveRuntime.setPartialTranscript("")
        if (SkydiveRuntime.wakeWordEnabled.value) {
            scheduleWakeStandbyResume(delayMs = 600L)
        }
    }

    fun speak(text: String) {
        ttsManager.speak(text)
    }

    fun stopSpeaking() {
        ttsManager.stopSpeaking()
    }

    fun destroy() {
        if (!isDestroyed.compareAndSet(false, true)) return
        cancelScheduledRestart()
        cancelWakeResume()
        wakeWordEngine.stop()
        speechRecognizer.destroy()
        ttsManager.shutdown()
        audioFocusAecHelper.releaseAll()
        if (current === this) {
            current = null
        }
    }

    private suspend fun startActiveListeningWithMutex() {
        if (isDestroyed.get()) return
        cancelWakeResume()
        // Guarantee wake standby releases AudioRecord before active ASR opens it
        if (wakeWordEngine.isRunning) {
            wakeWordEngine.stopAndAwaitRelease()
        }
        if (ttsManager.isSpeaking.value) {
            ttsManager.stopSpeaking()
        }
        continuousConsecutiveErrors = 0
        _lastVoiceBanner.value = null
        SkydiveRuntime.setPartialTranscript("")
        sessionStartElapsedMs = System.currentTimeMillis()
        if (!SkydiveRuntime.isListening.value) {
            speechRecognizer.startListening()
        }
    }

    private fun onWakeWordSettingChanged(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_WORD_ENABLED, enabled).apply()
        cancelWakeResume()
        if (enabled) {
            if (!speechRecognizer.hasRecordAudioPermission()) {
                handleMissingMicPermissionFromAnySurface()
                return
            }
            ensureOverlayStartedForBackgroundWake()
            Log.i(TAG, "Wake word ENABLED by user/runtime")
            SkydiveRuntime.setWakeWordStatus("唤醒待命 · 说「你好 Landsoar」")
            scheduleWakeStandbyResume(delayMs = 250L)
        } else {
            Log.i(TAG, "Wake word DISABLED by user/runtime")
            wakeWordEngine.stop()
            SkydiveRuntime.setWakeWordActive(false)
            SkydiveRuntime.setWakeWordStatus("语音唤醒已关闭")
        }
    }

    private fun ensureOverlayStartedForBackgroundWake() {
        if (!SkydiveRuntime.overlayActive.value &&
            runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
        ) {
            runCatching { SkydiveRuntime.requestStartOverlay(appContext) }
        }
    }

    private fun handleSimulatedWakeWord(rawTranscript: String) {
        val cleaned = SpeechPostProcessor.process(rawTranscript)
        val match = WakeWordMatcher.match(cleaned)
        if (match == null) {
            Log.w(TAG, "simulate_wake ignored: no wake phrase matched in '$rawTranscript' (cleaned='$cleaned')")
            SkydiveRuntime.setWakeWordStatus("未匹配唤醒词: $cleaned")
            return
        }
        wakeWordEngine.playWakeConfirmationCue()
        handleWakeTriggered(match.matchedPhrase, match.trailingCommand, simulated = true)
    }

    private fun handleWakeTriggered(
        matchedPhrase: String,
        trailingCommand: String,
        simulated: Boolean
    ) {
        if (isDestroyed.get()) return
        cancelWakeResume()
        Log.i(
            TAG,
            "WAKE_WORD triggered (phrase='$matchedPhrase', trailing='$trailingCommand', simulated=$simulated)"
        )
        clearVoiceBanner()

        val wakeCue = if (trailingCommand.isNotBlank()) {
            "✨ 已唤醒 · $trailingCommand"
        } else {
            "✨ 已唤醒 · 我在听…"
        }
        SkydiveRuntime.updateStatus(wakeCue)
        SkydiveRuntime.setWakeWordStatus(wakeCue)
        runCatching {
            SkydiveRuntime.overlayFeedback?.showCaption(wakeCue)
            SkydiveRuntime.overlayFeedback?.showStatus("已唤醒", 1L)
        }

        if (trailingCommand.isNotBlank()) {
            SkydiveRuntime.setPartialTranscript(trailingCommand)
            SkydiveRuntime.commandExecutor?.submitCommand(trailingCommand, "voice_wake_oneshot")
        } else {
            SkydiveRuntime.appendLog(
                command = matchedPhrase,
                routeSource = "WAKE_WORD",
                latencyMs = 1L,
                actionsSummary = "WakeTriggered -> StartListening",
                success = true,
                detail = "语音唤醒成功，已开始聆听指令"
            )
            scope.launch {
                startActiveListeningWithMutex()
            }
        }
    }

    private fun observeWakeStandbyLifecycle() {
        scope.launch {
            combine(
                SkydiveRuntime.wakeWordEnabled,
                SkydiveRuntime.continuousListenEnabled,
                SkydiveRuntime.isListening,
                SkydiveRuntime.isExecuting,
                ttsManager.isSpeaking
            ) { wakeEnabled, continuous, listening, executing, speaking ->
                wakeEnabled && !continuous && !listening && !executing && !speaking
            }.combine(speechRecognizer.sherpaEngine.loadState) { canStandby, loadState ->
                canStandby && loadState is OfflineSherpaAsrEngine.LoadState.Ready
            }.collect { shouldStandby ->
                if (shouldStandby && speechRecognizer.hasRecordAudioPermission()) {
                    if (!wakeWordEngine.isRunning) {
                        scheduleWakeStandbyResume(delayMs = WAKE_STANDBY_RESUME_DELAY_MS)
                    }
                } else {
                    cancelWakeResume()
                    if (wakeWordEngine.isRunning) {
                        wakeWordEngine.stop()
                    }
                }
            }
        }
    }

    private fun scheduleWakeStandbyResume(delayMs: Long) {
        cancelWakeResume()
        if (isDestroyed.get() || !SkydiveRuntime.wakeWordEnabled.value) return
        wakeResumeJob = scope.launch {
            delay(delayMs)
            if (isDestroyed.get()) return@launch
            if (!SkydiveRuntime.wakeWordEnabled.value || SkydiveRuntime.continuousListenEnabled.value) {
                return@launch
            }
            if (SkydiveRuntime.isListening.value || SkydiveRuntime.isExecuting.value) {
                return@launch
            }
            if (ttsManager.isSpeaking.value || audioFocusAecHelper.isMicBlockedByTts()) {
                delay(420L)
            }
            if (SkydiveRuntime.wakeWordEnabled.value &&
                !SkydiveRuntime.continuousListenEnabled.value &&
                !SkydiveRuntime.isListening.value &&
                !SkydiveRuntime.isExecuting.value &&
                !audioFocusAecHelper.isMicBlockedByTts() &&
                speechRecognizer.hasRecordAudioPermission() &&
                !wakeWordEngine.isRunning
            ) {
                wakeWordEngine.start()
            }
        }
    }

    private fun cancelWakeResume() {
        wakeResumeJob?.cancel()
        wakeResumeJob = null
    }

    private fun handleMissingMicPermissionFromAnySurface() {
        val msg = "需要麦克风权限，正在打开 Landsoar 授权…"
        Log.w(TAG, "Voice toggle triggered without RECORD_AUDIO; launching MainActivity(request_mic=true)")
        _lastVoiceBanner.value = VoiceBannerState(message = msg, isError = true)
        SkydiveRuntime.updateStatus(msg)
        runCatching {
            SkydiveRuntime.overlayFeedback?.showCaption(msg)
            SkydiveRuntime.overlayFeedback?.showStatus("请授予麦克风权限", null)
        }
        SkydiveRuntime.appendLog(
            command = "(语音触发)",
            routeSource = "VOICE_ASR",
            latencyMs = 1L,
            actionsSummary = "Missing RECORD_AUDIO",
            success = false,
            detail = msg
        )
        runCatching {
            val intent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("request_mic", true)
            }
            appContext.startActivity(intent)
        }.onFailure { e ->
            Log.e(TAG, "Failed launching MainActivity for mic permission", e)
        }
    }

    private fun onContinuousModeUpdated(enabled: Boolean) {
        cancelScheduledRestart()
        continuousConsecutiveErrors = 0
        if (enabled) {
            cancelWakeResume()
            wakeWordEngine.stop()
            val msg = "已开启连续免提聆听"
            SkydiveRuntime.updateStatus(msg)
            runCatching { SkydiveRuntime.overlayFeedback?.showCaption(msg) }
            scheduleContinuousRestart(delayMs = 220L)
        } else {
            if (SkydiveRuntime.isListening.value && !_isPushToTalkActive.value) {
                speechRecognizer.stopListening(commitAudio = false)
            }
            SkydiveRuntime.updateStatus("已关闭连续免提")
            if (SkydiveRuntime.wakeWordEnabled.value) {
                scheduleWakeStandbyResume(delayMs = WAKE_STANDBY_RESUME_DELAY_MS)
            }
        }
    }

    private fun onVoiceModeUpdated(mode: VoiceMode) {
        val label = when (mode) {
            VoiceMode.AUTO_BILINGUAL -> "中/英"
            VoiceMode.CHINESE -> "中文"
            VoiceMode.ENGLISH -> "EN"
        }
        Log.i(TAG, "Voice mode updated: $label")
        if (SkydiveRuntime.isListening.value &&
            speechRecognizer.currentEngine == BilingualSpeechRecognizer.ActiveEngine.SYSTEM_ASR
        ) {
            speechRecognizer.stopListening(commitAudio = false)
            scope.launch {
                delay(180L)
                if (!isDestroyed.get()) {
                    speechRecognizer.startListening()
                }
            }
        }
    }

    private fun handleTtsSpeakingStateChanged(speaking: Boolean) {
        if (speaking) {
            cancelScheduledRestart()
            cancelWakeResume()
            if (wakeWordEngine.isRunning) {
                wakeWordEngine.stop()
            }
            if (SkydiveRuntime.isListening.value) {
                Log.d(TAG, "Pausing mic while TTS is speaking")
                speechRecognizer.stopListening(commitAudio = false)
            }
        } else {
            if (SkydiveRuntime.continuousListenEnabled.value &&
                !SkydiveRuntime.isExecuting.value &&
                !SkydiveRuntime.isListening.value
            ) {
                scheduleContinuousRestart(delayMs = CONTINUOUS_RESTART_DELAY_MS)
            } else if (SkydiveRuntime.wakeWordEnabled.value &&
                !SkydiveRuntime.isExecuting.value &&
                !SkydiveRuntime.isListening.value
            ) {
                scheduleWakeStandbyResume(delayMs = WAKE_STANDBY_RESUME_DELAY_MS)
            }
        }
    }

    private fun observeContinuousResumeConditions() {
        scope.launch {
            combine(
                SkydiveRuntime.continuousListenEnabled,
                SkydiveRuntime.isExecuting,
                ttsManager.isSpeaking,
                SkydiveRuntime.isListening
            ) { continuous, executing, speaking, listening ->
                continuous && !executing && !speaking && !listening
            }.collect { shouldResume ->
                if (shouldResume && continuousConsecutiveErrors < 3) {
                    scheduleContinuousRestart(delayMs = CONTINUOUS_RESTART_DELAY_MS)
                } else if (!SkydiveRuntime.continuousListenEnabled.value) {
                    cancelScheduledRestart()
                }
            }
        }
    }

    private fun observeBrainProfileUpdates() {
        scope.launch {
            var lastActiveType = SkydiveRuntime.activeBrain.value.type
            combine(
                SkydiveRuntime.activeBrain,
                SkydiveRuntime.allBrains
            ) { active, all ->
                Triple(
                    active.type,
                    active.apiKey,
                    all.count { !it.isLocalOnly && it.apiKey.isNotBlank() }
                )
            }.collect { (activeType, _, _) ->
                if (activeType != lastActiveType) {
                    lastActiveType = activeType
                    clearVoiceBanner()
                }
                if (!SkydiveRuntime.isListening.value) {
                    refreshEngineStatus()
                }
            }
        }
    }

    private fun scheduleContinuousRestart(delayMs: Long) {
        cancelScheduledRestart()
        if (isDestroyed.get() || !SkydiveRuntime.continuousListenEnabled.value) return
        continuousRestartJob = scope.launch {
            delay(delayMs)
            if (isDestroyed.get()) return@launch
            if (!SkydiveRuntime.continuousListenEnabled.value) return@launch
            if (SkydiveRuntime.isListening.value || SkydiveRuntime.isExecuting.value) return@launch
            if (ttsManager.isSpeaking.value || audioFocusAecHelper.isMicBlockedByTts()) {
                delay(380L)
            }
            if (SkydiveRuntime.continuousListenEnabled.value &&
                !SkydiveRuntime.isListening.value &&
                !SkydiveRuntime.isExecuting.value &&
                !audioFocusAecHelper.isMicBlockedByTts()
            ) {
                startActiveListeningWithMutex()
            }
        }
    }

    private fun cancelScheduledRestart() {
        continuousRestartJob?.cancel()
        continuousRestartJob = null
    }

    private fun dispatchRecognizedCommand(text: String, isSpeculative: Boolean) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        continuousConsecutiveErrors = 0

        val normalized = cleaned.lowercase().replace(Regex("[\\p{Punct}\\u3000-\\u303F]+"), "").trim()
        if (normalized in EMERGENCY_CANCEL_PHRASES) {
            Log.i(TAG, "Emergency voice cancel triggered: '$cleaned'")
            cancelAllVoiceAndContinuous()
            SkydiveRuntime.commandExecutor?.cancelCurrentTask()
            val msg = "已紧急停止"
            _lastVoiceBanner.value = VoiceBannerState(message = msg, isError = false)
            SkydiveRuntime.updateStatus(msg)
            SkydiveRuntime.overlayFeedback?.showStatus("已停止", 1L)
            SkydiveRuntime.overlayFeedback?.showCaption(msg)
            return
        }

        // Strip wake prefix cleanly if user repeated "你好 Landsoar ..." inside an active capture
        val wakeCheck = WakeWordMatcher.match(cleaned)
        val effectiveCommand = if (wakeCheck != null && wakeCheck.trailingCommand.isNotBlank()) {
            wakeCheck.trailingCommand
        } else {
            cleaned
        }

        val source = if (isSpeculative) "voice_speculative" else "voice"
        Log.i(TAG, "Dispatching recognized voice command ($source): '$effectiveCommand'")
        val bannerText = if (isSpeculative) "⚡ 毫秒执行: $effectiveCommand" else effectiveCommand
        _lastVoiceBanner.value = VoiceBannerState(message = bannerText, isError = false)
        SkydiveRuntime.updateStatus(bannerText)
        runCatching { SkydiveRuntime.overlayFeedback?.showCaption(bannerText) }
        SkydiveRuntime.commandExecutor?.submitCommand(effectiveCommand, source)
    }

    private fun createRecognizerListener(): BilingualSpeechRecognizer.Listener =
        object : BilingualSpeechRecognizer.Listener {
            override fun onEngineChanged(
                engine: BilingualSpeechRecognizer.ActiveEngine,
                detail: String
            ) {
                _activeEngine.value = engine
                SkydiveRuntime.setVoiceEngineStatus(detail)
            }

            override fun onListeningChanged(isListening: Boolean) {
                SkydiveRuntime.setListening(isListening)
                if (isListening) {
                    val cue = "正在聆听…"
                    _lastVoiceBanner.value = VoiceBannerState(message = cue, isError = false)
                    runCatching {
                        SkydiveRuntime.overlayFeedback?.showCaption("🎤 Landsoar 聆听中，请说话…")
                        SkydiveRuntime.overlayFeedback?.showStatus("聆听中", null)
                    }
                } else {
                    _isPushToTalkActive.value = false
                    val currentPartial = SkydiveRuntime.partialTranscript.value
                    if (currentPartial.contains("正在收音")) {
                        SkydiveRuntime.setPartialTranscript("")
                    }
                }
            }

            override fun onAudioLevel(normalizedLevel: Float) {
                _audioLevel.value = normalizedLevel
            }

            override fun onPartialTranscript(text: String) {
                SkydiveRuntime.setPartialTranscript(text)
                if (text.isNotBlank()) {
                    _lastVoiceBanner.value = VoiceBannerState(message = text, isError = false)
                    runCatching { SkydiveRuntime.overlayFeedback?.showCaption(text) }
                }
            }

            override fun onSpeculativeCommand(command: String) {
                dispatchRecognizedCommand(command, isSpeculative = true)
            }

            override fun onFinalTranscript(text: String) {
                dispatchRecognizedCommand(text, isSpeculative = false)
            }

            override fun onStatusMessage(message: String) {
                _lastVoiceBanner.value = VoiceBannerState(message = message, isError = false)
                SkydiveRuntime.updateStatus(message)
                runCatching { SkydiveRuntime.overlayFeedback?.showCaption(message) }
            }

            override fun onError(message: String, recoverable: Boolean, detail: String) {
                val elapsed = if (sessionStartElapsedMs > 0L) {
                    (System.currentTimeMillis() - sessionStartElapsedMs).coerceAtLeast(1L)
                } else {
                    1L
                }
                Log.w(TAG, "Voice error (recoverable=$recoverable, ${elapsed}ms): $message [$detail]")
                _lastVoiceBanner.value = VoiceBannerState(message = message, isError = true)
                SkydiveRuntime.updateStatus(message)
                runCatching {
                    SkydiveRuntime.overlayFeedback?.showCaption("⚠️ $message")
                    SkydiveRuntime.overlayFeedback?.showStatus("语音未执行", null)
                }
                SkydiveRuntime.appendLog(
                    command = "(语音输入)",
                    routeSource = "VOICE_ASR",
                    latencyMs = elapsed,
                    actionsSummary = if (recoverable) "VoiceRetryable" else "VoiceConfigOrError",
                    success = false,
                    detail = if (detail.isNotBlank() && detail != message) "$message ($detail)" else message
                )

                if (!recoverable) {
                    if (SkydiveRuntime.continuousListenEnabled.value) {
                        SkydiveRuntime.updateContinuousListen(false)
                    }
                    continuousConsecutiveErrors = 99
                } else if (SkydiveRuntime.continuousListenEnabled.value) {
                    continuousConsecutiveErrors++
                    if (continuousConsecutiveErrors < 3) {
                        scheduleContinuousRestart(delayMs = 900L)
                    } else {
                        SkydiveRuntime.updateContinuousListen(false)
                        val pauseMsg = "连续静默已暂停，轻点麦克风恢复"
                        _lastVoiceBanner.value = VoiceBannerState(message = pauseMsg, isError = false)
                        SkydiveRuntime.updateStatus(pauseMsg)
                    }
                }
            }
        }
}
