package com.skydive.mobile.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.skydive.mobile.brain.BrainRegistry
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.VoiceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Local ADB automation & debug broadcast receiver listening on [ACTION_COMMAND]
 * (and [LEGACY_ACTION_COMMAND] for backward compatibility).
 *
 * Supported extras:
 * - `--es command "打开设置"` — executes full L1 / LLM Brain pipeline and logs `SKYDIVE_TELEMETRY`
 * - `--es switch_brain "DEEPSEEK"` — hot-switches active brain (optional `--es model`, `--es api_key`, `--es base_url`, `--ez vision`)
 * - `--ez start_overlay true|false` — starts or stops floating Landsoar overlay service
 * - `--ez cancel true` — immediately cancels the active task
 * - `--es voice_mode "AUTO_BILINGUAL|CHINESE|ENGLISH"` — switches voice recognition mode
 * - `--ez wake_word true|false` — enables or disables always-on `"你好 Landsoar"` wake word standby
 * - `--es simulate_wake "你好 landsoar 打开设置"` — simulates a wake-word utterance for deterministic E2E testing
 * - `--ez test_brain true` — runs connectivity/latency probe on the active brain
 */
class AdbDebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || (intent.action != ACTION_COMMAND && intent.action != LEGACY_ACTION_COMMAND)) return

        Log.i(TAG, "Received ADB command broadcast: extras=${intent.extras?.keySet()?.joinToString()}")

        // 1. Cancel current task
        if (intent.getBooleanExtra(EXTRA_CANCEL, false)) {
            SkydiveRuntime.commandExecutor?.cancelCurrentTask()
            emitAdbTelemetry("cancel", true, "Cancelled active task")
        }

        // 2. Voice mode update
        intent.getStringExtra(EXTRA_VOICE_MODE)?.takeIf { it.isNotBlank() }?.let { rawMode ->
            val parsedMode = parseVoiceMode(rawMode)
            if (parsedMode != null) {
                val registry = BrainRegistry.instance
                if (registry != null) {
                    registry.setVoiceMode(parsedMode)
                } else {
                    SkydiveRuntime.updateVoiceMode(parsedMode)
                }
                emitAdbTelemetry("voice_mode", true, "Set voice_mode=${parsedMode.name}")
            } else {
                emitAdbTelemetry("voice_mode", false, "Unknown voice_mode: $rawMode")
            }
        }

        // 3. Start / stop floating overlay
        if (intent.hasExtra(EXTRA_START_OVERLAY)) {
            val enable = intent.getBooleanExtra(EXTRA_START_OVERLAY, false)
            if (enable) {
                SkydiveRuntime.requestStartOverlay(context.applicationContext)
                emitAdbTelemetry("start_overlay", true, "Requested start OverlayManagerService")
            } else {
                SkydiveRuntime.requestStopOverlay(context.applicationContext)
                emitAdbTelemetry("start_overlay", true, "Requested stop OverlayManagerService")
            }
        }

        // 3b. Toggle always-on wake word standby
        if (intent.hasExtra(EXTRA_WAKE_WORD)) {
            val enabled = intent.getBooleanExtra(EXTRA_WAKE_WORD, false)
            SkydiveRuntime.setWakeWordEnabled(enabled)
            emitAdbTelemetry("wake_word", true, "Set wake_word=$enabled")
        }

        // 3c. Simulate spoken wake word (+ optional one-shot trailing command)
        intent.getStringExtra(EXTRA_SIMULATE_WAKE)?.takeIf { it.isNotBlank() }?.let { rawUtterance ->
            val trimmed = rawUtterance.trim()
            val hook = SkydiveRuntime.onSimulateWakeWord
            if (hook != null) {
                hook.invoke(trimmed)
                emitAdbTelemetry("simulate_wake", true, "Dispatched simulate_wake='$trimmed'")
            } else {
                emitAdbTelemetry("simulate_wake", false, "onSimulateWakeWord hook not initialized for '$trimmed'")
            }
        }

        // 4. Hot-switch brain & optional live credential/model update
        intent.getStringExtra(EXTRA_SWITCH_BRAIN)?.takeIf { it.isNotBlank() }?.let { rawBrain ->
            val targetType = BrainRegistry.resolveProviderType(rawBrain)
            val registry = BrainRegistry.instance
            if (targetType == null) {
                emitAdbTelemetry("switch_brain", false, "Unknown brain provider: $rawBrain")
            } else if (registry == null) {
                emitAdbTelemetry("switch_brain", false, "BrainRegistry not initialized yet")
            } else {
                val model = intent.getStringExtra(EXTRA_MODEL)?.takeIf { it.isNotBlank() }
                val apiKey = intent.getStringExtra(EXTRA_API_KEY)
                val baseUrl = intent.getStringExtra(EXTRA_BASE_URL)?.takeIf { it.isNotBlank() }
                val supportsVision = if (intent.hasExtra(EXTRA_VISION)) {
                    intent.getBooleanExtra(EXTRA_VISION, true)
                } else {
                    null
                }

                if (apiKey != null || baseUrl != null || model != null || supportsVision != null) {
                    registry.updateProfileFields(
                        type = targetType,
                        apiKey = apiKey,
                        baseUrl = baseUrl,
                        modelId = model,
                        supportsVision = supportsVision
                    )
                }

                val executor = SkydiveRuntime.commandExecutor
                if (executor != null) {
                    executor.switchBrain(targetType, model)
                } else {
                    registry.switchBrain(targetType, model)
                }

                val active = registry.activeProfile()
                emitAdbTelemetry(
                    event = "switch_brain",
                    success = true,
                    detail = "Active brain=${active.type.name} model=${active.modelId} vision=${active.supportsVision}"
                )
            }
        }

        // 5. Optional active brain connectivity probe
        if (intent.getBooleanExtra(EXTRA_TEST_BRAIN, false)) {
            val registry = BrainRegistry.instance
            if (registry != null) {
                val pendingResult = goAsync()
                scope.launch {
                    try {
                        val active = registry.activeProfile()
                        val res = registry.testActiveBrain()
                        res.onSuccess { latencyMs ->
                            emitAdbTelemetry(
                                event = "test_brain",
                                success = true,
                                detail = "brain=${active.type.name} model=${active.modelId} rtt_ms=$latencyMs",
                                latencyMs = latencyMs
                            )
                        }.onFailure { err ->
                            emitAdbTelemetry(
                                event = "test_brain",
                                success = false,
                                detail = "brain=${active.type.name} error=${err.message}"
                            )
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            } else {
                emitAdbTelemetry("test_brain", false, "BrainRegistry not initialized")
            }
        }

        // 6. Execute user command through full AgentOrchestrator pipeline
        intent.getStringExtra(EXTRA_COMMAND)?.takeIf { it.isNotBlank() }?.let { command ->
            val executor = SkydiveRuntime.commandExecutor ?: AgentOrchestrator.instance
            if (executor != null) {
                executor.submitCommand(command.trim(), "adb")
            } else {
                Log.e(TAG, "No CommandExecutor bound to handle ADB command: $command")
                emitAdbTelemetry("command", false, "CommandExecutor not initialized for: $command")
            }
        }
    }

    private fun parseVoiceMode(raw: String): VoiceMode? {
        val norm = raw.trim().uppercase().replace("-", "_")
        return when (norm) {
            "AUTO", "AUTO_BILINGUAL", "BILINGUAL", "BOTH" -> VoiceMode.AUTO_BILINGUAL
            "ZH", "CN", "ZH_CN", "CHINESE", "中文" -> VoiceMode.CHINESE
            "EN", "US", "EN_US", "ENGLISH", "英文" -> VoiceMode.ENGLISH
            else -> runCatching { VoiceMode.valueOf(norm) }.getOrNull()
        }
    }

    private fun emitAdbTelemetry(
        event: String,
        success: Boolean,
        detail: String,
        latencyMs: Long = 1L
    ) {
        val payload = JSONObject().apply {
            put("event", event)
            put("source", "adb")
            put("brain", SkydiveRuntime.activeBrain.value.type.name)
            put("model", SkydiveRuntime.activeBrain.value.modelId)
            put("latency_ms", latencyMs)
            put("success", success)
            put("detail", detail)
        }
        Log.i(TELEMETRY_TAG, "SKYDIVE_TELEMETRY: $payload")
    }

    companion object {
        const val ACTION_COMMAND = "com.landsoar.mobile.ACTION_COMMAND"
        const val LEGACY_ACTION_COMMAND = "com.skydive.mobile.ACTION_COMMAND"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_SWITCH_BRAIN = "switch_brain"
        const val EXTRA_MODEL = "model"
        const val EXTRA_API_KEY = "api_key"
        const val EXTRA_BASE_URL = "base_url"
        const val EXTRA_VISION = "vision"
        const val EXTRA_START_OVERLAY = "start_overlay"
        const val EXTRA_CANCEL = "cancel"
        const val EXTRA_VOICE_MODE = "voice_mode"
        const val EXTRA_WAKE_WORD = "wake_word"
        const val EXTRA_SIMULATE_WAKE = "simulate_wake"
        const val EXTRA_TEST_BRAIN = "test_brain"

        private const val TAG = "AdbDebugReceiver"
        private const val TELEMETRY_TAG = "SkydiveTelemetry"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
