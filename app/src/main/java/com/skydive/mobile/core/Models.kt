package com.skydive.mobile.core

enum class BrainProviderType {
    LOCAL_FAST,
    GEMINI,
    OPENAI,
    ANTHROPIC,
    DEEPSEEK,
    QWEN,
    ZHIPU_GLM,
    DOUBAO_UITARS,
    OPENROUTER,
    CUSTOM_OPENAI
}

data class BrainProfile(
    val type: BrainProviderType,
    val displayName: String,
    val displayNameZh: String,
    val baseUrl: String,
    val modelId: String,
    val apiKey: String = "",
    val supportsVision: Boolean = true,
    val isLocalOnly: Boolean = false
)

data class RectBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class UiNode(
    val index: Int,
    val text: String,
    val contentDesc: String,
    val viewId: String,
    val className: String,
    val bounds: RectBounds,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val packageName: String
)

data class ScreenSnapshot(
    val packageName: String,
    val activityName: String,
    val width: Int,
    val height: Int,
    val nodes: List<UiNode>,
    val screenHash: String,
    val timestampMs: Long,
    val isSecureScreen: Boolean = false,
    val screenshotBase64: String? = null
)

enum class GlobalActionType {
    BACK,
    HOME,
    RECENTS,
    NOTIFICATIONS,
    QUICK_SETTINGS,
    LOCK_SCREEN
}

sealed class AgentAction {
    data class Tap(
        val x: Int,
        val y: Int,
        val label: String = ""
    ) : AgentAction()

    data class LongPress(
        val x: Int,
        val y: Int,
        val durationMs: Long = 600L,
        val label: String = ""
    ) : AgentAction()

    data class Swipe(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
        val durationMs: Long = 320L,
        val label: String = ""
    ) : AgentAction()

    data class InputText(
        val text: String,
        val submit: Boolean = false,
        val targetNodeIndex: Int? = null
    ) : AgentAction()

    data class LaunchApp(
        val packageName: String,
        val appName: String
    ) : AgentAction()

    data class OpenDeepLink(
        val uri: String,
        val label: String,
        val fallbackPackage: String? = null
    ) : AgentAction()

    data class GlobalAction(
        val type: GlobalActionType
    ) : AgentAction()

    data class Wait(
        val durationMs: Long = 600L
    ) : AgentAction()

    data class Speak(
        val text: String
    ) : AgentAction()

    data class SwitchBrain(
        val targetType: BrainProviderType,
        val modelId: String? = null
    ) : AgentAction()

    data class Done(
        val summary: String
    ) : AgentAction()

    data class NeedConfirmation(
        val reason: String,
        val pendingAction: AgentAction
    ) : AgentAction()
}

data class PlanResult(
    val actions: List<AgentAction>,
    val thought: String,
    val spokenReply: String,
    val routeSource: String,
    val latencyMs: Long,
    val isComplete: Boolean = true
)

data class ExecutionLogEntry(
    val id: Long,
    val timestampMs: Long,
    val command: String,
    val routeSource: String,
    val latencyMs: Long,
    val actionsSummary: String,
    val success: Boolean,
    val detail: String
)

data class SafetyDecision(
    val allowed: Boolean,
    val requiresConfirmation: Boolean,
    val reason: String
)

enum class VoiceMode {
    AUTO_BILINGUAL,
    CHINESE,
    ENGLISH
}

data class EcosystemAppInfo(
    val id: String,
    val packageName: String,
    val nameZh: String,
    val nameEn: String,
    val category: String,
    val aliases: List<String>,
    val deepLinks: Map<String, String>,
    val uiHints: String,
    val isFinancialSensitive: Boolean = false
)

data class PendingConfirmationState(
    val reason: String,
    val action: AgentAction,
    val onApprove: () -> Unit,
    val onReject: () -> Unit
)

interface DeviceController {
    fun isConnected(): Boolean
    suspend fun captureSnapshot(includeScreenshot: Boolean = false): ScreenSnapshot
    suspend fun execute(action: AgentAction, expectedScreenHash: String? = null): Result<String>
    fun getInstalledApps(): List<Pair<String, String>>
}

interface OverlayFeedback {
    fun showStatus(text: String, latencyMs: Long? = null)
    fun showTap(x: Int, y: Int, label: String = "")
    fun showSwipe(x1: Int, y1: Int, x2: Int, y2: Int, label: String = "")
    fun showCaption(text: String)
    fun showConfirmation(reason: String, onApprove: () -> Unit, onReject: () -> Unit)
    fun clearAnnotations()
}

interface VoiceFeedback {
    fun speak(text: String)
    fun stopSpeaking()
}

interface CommandExecutor {
    fun submitCommand(command: String, source: String = "voice")
    fun cancelCurrentTask()
    fun switchBrain(type: BrainProviderType, modelId: String? = null)
    fun triggerVoiceToggle()
}
