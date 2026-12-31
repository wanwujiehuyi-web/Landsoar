package com.skydive.mobile.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe central runtime hub shared across accessibility, overlay, fastpath,
 * brain/orchestrator, voice, and Compose UI modules.
 */
object SkydiveRuntime {

    private val defaultLocalBrain = BrainProfile(
        type = BrainProviderType.LOCAL_FAST,
        displayName = "Local Instant L1",
        displayNameZh = "本地毫秒级引擎",
        baseUrl = "",
        modelId = "l1-bilingual-fastpath",
        apiKey = "",
        supportsVision = false,
        isLocalOnly = true
    )

    private val logIdGen = AtomicLong(1L)

    @Volatile
    private var appContextRef: Context? = null

    val appContext: Context?
        get() = appContextRef

    fun init(context: Context) {
        appContextRef = context.applicationContext
    }

    // ---- Core boundary services (both direct property & StateFlow access) ----

    private val _deviceController = MutableStateFlow<DeviceController?>(null)
    val deviceControllerFlow: StateFlow<DeviceController?> = _deviceController.asStateFlow()
    var deviceController: DeviceController?
        get() = _deviceController.value
        set(value) {
            _deviceController.value = value
            _accessibilityConnected.value = value?.isConnected() == true
        }

    private val _overlayFeedback = MutableStateFlow<OverlayFeedback?>(null)
    val overlayFeedbackFlow: StateFlow<OverlayFeedback?> = _overlayFeedback.asStateFlow()
    var overlayFeedback: OverlayFeedback?
        get() = _overlayFeedback.value
        set(value) {
            _overlayFeedback.value = value
            _overlayActive.value = value != null
        }

    private val _voiceFeedback = MutableStateFlow<VoiceFeedback?>(null)
    val voiceFeedbackFlow: StateFlow<VoiceFeedback?> = _voiceFeedback.asStateFlow()
    var voiceFeedback: VoiceFeedback?
        get() = _voiceFeedback.value
        set(value) {
            _voiceFeedback.value = value
        }

    private val _commandExecutor = MutableStateFlow<CommandExecutor?>(null)
    val commandExecutorFlow: StateFlow<CommandExecutor?> = _commandExecutor.asStateFlow()
    var commandExecutor: CommandExecutor?
        get() = _commandExecutor.value
        set(value) {
            _commandExecutor.value = value
        }

    // ---- Observable UI & runtime state flows ----

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _overlayActive = MutableStateFlow(false)
    val overlayActive: StateFlow<Boolean> = _overlayActive.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isExecuting = MutableStateFlow(false)
    val isExecuting: StateFlow<Boolean> = _isExecuting.asStateFlow()

    private val _continuousListenEnabled = MutableStateFlow(false)
    val continuousListenEnabled: StateFlow<Boolean> = _continuousListenEnabled.asStateFlow()
    val continuousListening: StateFlow<Boolean> = _continuousListenEnabled.asStateFlow()

    private val _voiceEngineStatus = MutableStateFlow("Ready · 双语语音就绪")
    val voiceEngineStatus: StateFlow<String> = _voiceEngineStatus.asStateFlow()

    private val _wakeWordEnabled = MutableStateFlow(false)
    val wakeWordEnabled: StateFlow<Boolean> = _wakeWordEnabled.asStateFlow()

    private val _wakeWordActive = MutableStateFlow(false)
    val wakeWordActive: StateFlow<Boolean> = _wakeWordActive.asStateFlow()

    private val _wakeWordStatus = MutableStateFlow("")
    val wakeWordStatus: StateFlow<String> = _wakeWordStatus.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _activeBrain = MutableStateFlow(defaultLocalBrain)
    val activeBrain: StateFlow<BrainProfile> = _activeBrain.asStateFlow()

    private val _allBrains = MutableStateFlow<List<BrainProfile>>(listOf(defaultLocalBrain))
    val allBrains: StateFlow<List<BrainProfile>> = _allBrains.asStateFlow()

    private val _voiceMode = MutableStateFlow(VoiceMode.AUTO_BILINGUAL)
    val voiceMode: StateFlow<VoiceMode> = _voiceMode.asStateFlow()

    private val _lastLatencyMs = MutableStateFlow<Long?>(null)
    val lastLatencyMs: StateFlow<Long?> = _lastLatencyMs.asStateFlow()

    private val _lastRouteSource = MutableStateFlow("L1_LOCAL_FAST")
    val lastRouteSource: StateFlow<String> = _lastRouteSource.asStateFlow()

    private val _statusText = MutableStateFlow("Landsoar 就绪 · Ready")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _logs = MutableStateFlow<List<ExecutionLogEntry>>(emptyList())
    val logs: StateFlow<List<ExecutionLogEntry>> = _logs.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingConfirmationState?>(null)
    val pendingConfirmation: StateFlow<PendingConfirmationState?> = _pendingConfirmation.asStateFlow()

    private val _ecosystemApps = MutableStateFlow<List<EcosystemAppInfo>>(emptyList())
    val ecosystemApps: StateFlow<List<EcosystemAppInfo>> = _ecosystemApps.asStateFlow()

    private val _installedPackageNames = MutableStateFlow<Set<String>>(emptySet())
    val installedPackageNames: StateFlow<Set<String>> = _installedPackageNames.asStateFlow()

    // ---- Decoupled UI / Voice / Brain / Overlay wiring hooks ----

    @Volatile
    var onUpdateBrainProfile: ((BrainProfile) -> Unit)? = null

    @Volatile
    var onTestBrain: (suspend (BrainProviderType) -> Result<Long>)? = null

    @Volatile
    var onVoiceModeChanged: ((VoiceMode) -> Unit)? = null

    @Volatile
    var onContinuousListenChanged: ((Boolean) -> Unit)? = null

    @Volatile
    var onWakeWordChanged: ((Boolean) -> Unit)? = null

    @Volatile
    var onSimulateWakeWord: ((String) -> Unit)? = null

    @Volatile
    var onVoiceToggle: (() -> Unit)? = null

    @Volatile
    var onVoiceStopRequested: (() -> Unit)? = null

    @Volatile
    var onStartOverlayRequested: ((Context) -> Unit)? = null

    @Volatile
    var onStopOverlayRequested: ((Context) -> Unit)? = null

    @Volatile
    var onRefreshEcosystemApps: (() -> Unit)? = null

    @Volatile
    var ecosystemAppsProvider: (() -> List<EcosystemAppInfo>)? = null

    @Volatile
    var installedPackagesProvider: (() -> Set<String>)? = null

    // ---- State update helpers ----

    fun updateAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
    }

    fun updateOverlayActive(active: Boolean) {
        _overlayActive.value = active
    }

    fun updateListening(listening: Boolean) {
        _isListening.value = listening
    }

    fun setListening(listening: Boolean) = updateListening(listening)

    fun updateExecuting(executing: Boolean) {
        _isExecuting.value = executing
    }

    fun updateContinuousListen(enabled: Boolean) {
        _continuousListenEnabled.value = enabled
    }

    fun setContinuousListening(enabled: Boolean) = setContinuousListen(enabled)

    fun updateVoiceEngineStatus(status: String) {
        _voiceEngineStatus.value = status
    }

    fun setVoiceEngineStatus(status: String) = updateVoiceEngineStatus(status)

    fun setWakeWordEnabled(enabled: Boolean) {
        _wakeWordEnabled.value = enabled
        onWakeWordChanged?.invoke(enabled)
    }

    fun updateWakeWordEnabled(enabled: Boolean) {
        _wakeWordEnabled.value = enabled
    }

    fun setWakeWordActive(active: Boolean) {
        _wakeWordActive.value = active
    }

    fun setWakeWordStatus(status: String) {
        _wakeWordStatus.value = status
    }

    fun updatePartialTranscript(transcript: String) {
        _partialTranscript.value = transcript
    }

    fun setPartialTranscript(transcript: String) = updatePartialTranscript(transcript)

    fun updateActiveBrain(profile: BrainProfile) {
        _activeBrain.value = profile
    }

    fun updateAllBrains(profiles: List<BrainProfile>) {
        if (profiles.isNotEmpty()) {
            _allBrains.value = profiles
        }
    }

    fun updateVoiceMode(mode: VoiceMode) {
        _voiceMode.value = mode
        onVoiceModeChanged?.invoke(mode)
    }

    fun setVoiceMode(mode: VoiceMode) = updateVoiceMode(mode)

    fun updateStatus(text: String, latencyMs: Long? = null, routeSource: String? = null) {
        _statusText.value = text
        if (latencyMs != null) {
            _lastLatencyMs.value = latencyMs
        }
        if (routeSource != null) {
            _lastRouteSource.value = routeSource
        }
    }

    fun updateTelemetry(latencyMs: Long?, routeSource: String) {
        _lastLatencyMs.value = latencyMs
        _lastRouteSource.value = routeSource
    }

    fun appendLog(entry: ExecutionLogEntry) {
        _logs.update { current ->
            (listOf(entry) + current).take(200)
        }
    }

    fun appendLog(
        command: String,
        routeSource: String,
        latencyMs: Long,
        actionsSummary: String,
        success: Boolean,
        detail: String
    ): ExecutionLogEntry {
        val entry = ExecutionLogEntry(
            id = logIdGen.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            command = command,
            routeSource = routeSource,
            latencyMs = latencyMs,
            actionsSummary = actionsSummary,
            success = success,
            detail = detail
        )
        appendLog(entry)
        return entry
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun setPendingConfirmation(state: PendingConfirmationState?) {
        _pendingConfirmation.value = state
    }

    fun updateEcosystemApps(
        allApps: List<EcosystemAppInfo>,
        installedPackages: Set<String>
    ) {
        _ecosystemApps.value = allApps
        _installedPackageNames.value = installedPackages
    }

    fun updateBrainProfile(profile: BrainProfile) {
        onUpdateBrainProfile?.invoke(profile)
    }

    suspend fun testBrain(type: BrainProviderType): Result<Long> {
        val tester = onTestBrain
            ?: return Result.failure(IllegalStateException("Brain tester not initialized"))
        return tester.invoke(type)
    }

    fun setContinuousListen(enabled: Boolean) {
        _continuousListenEnabled.value = enabled
        onContinuousListenChanged?.invoke(enabled)
    }

    fun requestVoiceToggle() {
        onVoiceToggle?.invoke() ?: commandExecutor?.triggerVoiceToggle()
    }

    fun requestStartOverlay(context: Context) {
        onStartOverlayRequested?.invoke(context)
    }

    fun requestStopOverlay(context: Context) {
        onStopOverlayRequested?.invoke(context)
    }
}
