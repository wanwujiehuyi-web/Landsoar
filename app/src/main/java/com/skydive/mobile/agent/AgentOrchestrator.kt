package com.skydive.mobile.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.WindowManager
import com.skydive.mobile.brain.BrainRegistry
import com.skydive.mobile.brain.PromptBuilder
import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.CommandExecutor
import com.skydive.mobile.core.DeviceController
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.SafetyDecision
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.ecosystem.EcosystemRegistry
import com.skydive.mobile.fastpath.FastPathEngine
import com.skydive.mobile.safety.SafetyGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/**
 * Autonomous Observe-Plan-Act-Reflect Agent Orchestrator implementing [CommandExecutor].
 *
 * Execution hierarchy:
 * 1. Immediate cancellation & emergency-stop handling.
 * 2. Millisecond-first L1 [FastPathEngine] resolution (<15ms local, zero network).
 * 3. Mandatory bilingual [SafetyGate] enforcement before every action (with live overlay + app
 *    confirmation card for high-risk actions).
 * 4. Multi-step autonomous LLM Brain loop (up to [MAX_STEPS] steps, cancellable at any ms,
 *    on-demand vision screenshot capture, stale-screen recovery, and loop detection).
 */
class AgentOrchestrator(
    private val context: Context,
    private val brainRegistry: BrainRegistry,
    private val fastPathEngine: FastPathEngine,
    private val ecosystemRegistry: EcosystemRegistry,
    private val safetyGate: SafetyGate
) : CommandExecutor {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var currentJob: Job? = null

    @Volatile
    private var pendingConfirmDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var installedAppsWarmed: Boolean = false

    init {
        instance = this
        SkydiveRuntime.commandExecutor = this
        bindEcosystemHooks()
        // Pre-warm installed apps index asynchronously so the very first L1 command has ~0ms overhead
        scope.launch(Dispatchers.IO) {
            refreshInstalledApps(force = false)
        }
    }

    override fun submitCommand(command: String, source: String) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return

        if (isEmergencyStopCommand(trimmed)) {
            cancelCurrentTask()
            val isZh = PromptBuilder.isMostlyChinese(trimmed)
            val msg = if (isZh) "已停止当前任务" else "Stopped current task"
            speakAndCaption(msg)
            SkydiveRuntime.appendLog(
                command = trimmed,
                routeSource = "SYSTEM_STOP",
                latencyMs = 1L,
                actionsSummary = "Cancel",
                success = true,
                detail = msg
            )
            emitTelemetry(
                command = trimmed,
                source = source,
                route = "SYSTEM_STOP",
                latencyMs = 1L,
                steps = 0,
                actionsSummary = "Cancel",
                success = true,
                safetyBlocked = false,
                detail = msg
            )
            return
        }

        // Preempt any currently running task so the newest instruction takes over immediately
        cancelInFlightJobOnly()

        currentJob = scope.launch {
            try {
                executePipeline(trimmed, source)
            } catch (_: CancellationException) {
                Log.i(TAG, "Task cancelled: $trimmed")
            } catch (t: Throwable) {
                Log.e(TAG, "Unhandled error in AgentOrchestrator: ${t.message}", t)
                val isZh = PromptBuilder.isMostlyChinese(trimmed)
                val errText = if (isZh) "执行出错: ${t.message}" else "Execution error: ${t.message}"
                SkydiveRuntime.updateStatus(errText)
                SkydiveRuntime.overlayFeedback?.showStatus(errText, null)
                SkydiveRuntime.appendLog(
                    command = trimmed,
                    routeSource = brainRegistry.activeProfile().type.name,
                    latencyMs = 0L,
                    actionsSummary = "Error",
                    success = false,
                    detail = errText
                )
                emitTelemetry(
                    command = trimmed,
                    source = source,
                    route = brainRegistry.activeProfile().type.name,
                    latencyMs = 0L,
                    steps = 0,
                    actionsSummary = "Error",
                    success = false,
                    safetyBlocked = false,
                    detail = errText
                )
            } finally {
                SkydiveRuntime.updateExecuting(false)
                SkydiveRuntime.setPendingConfirmation(null)
            }
        }
    }

    override fun cancelCurrentTask() {
        cancelInFlightJobOnly()
        SkydiveRuntime.voiceFeedback?.stopSpeaking()
        SkydiveRuntime.overlayFeedback?.clearAnnotations()
        SkydiveRuntime.updateExecuting(false)
        SkydiveRuntime.updateStatus("已停止 · Stopped")
    }

    override fun switchBrain(type: BrainProviderType, modelId: String?) {
        val startNs = System.nanoTime()
        val profile = brainRegistry.switchBrain(type, modelId)
        val ms = elapsedMs(startNs)
        val statusMsg = "大脑已切换: ${profile.displayNameZh} (${profile.modelId})"
        // Clear any stale error/confirmation/caption state left over from the previous brain
        SkydiveRuntime.setPendingConfirmation(null)
        SkydiveRuntime.setPartialTranscript("")
        SkydiveRuntime.overlayFeedback?.clearAnnotations()
        SkydiveRuntime.updateStatus(statusMsg, ms, "BRAIN_SWITCH")
        SkydiveRuntime.overlayFeedback?.showStatus("大脑 · ${profile.displayNameZh}", ms)
        SkydiveRuntime.appendLog(
            command = "switch_brain:${type.name}",
            routeSource = "BRAIN_SWITCH",
            latencyMs = ms,
            actionsSummary = "SwitchBrain(${profile.type.name}/${profile.modelId})",
            success = true,
            detail = statusMsg
        )
        emitTelemetry(
            command = "switch_brain:${type.name}",
            source = "runtime",
            route = "BRAIN_SWITCH",
            latencyMs = ms,
            steps = 1,
            actionsSummary = "SwitchBrain(${profile.type.name})",
            success = true,
            safetyBlocked = false,
            detail = statusMsg
        )
    }

    override fun triggerVoiceToggle() {
        SkydiveRuntime.onVoiceToggle?.invoke()
    }

    private fun cancelInFlightJobOnly() {
        pendingConfirmDeferred?.complete(false)
        pendingConfirmDeferred = null
        SkydiveRuntime.setPendingConfirmation(null)
        currentJob?.cancel()
        currentJob = null
    }

    private suspend fun executePipeline(command: String, source: String) {
        val startNs = System.nanoTime()
        val isZh = PromptBuilder.isMostlyChinese(command)
        SkydiveRuntime.updateExecuting(true)
        SkydiveRuntime.updateStatus(if (isZh) "执行中: $command" else "Running: $command")
        SkydiveRuntime.overlayFeedback?.showCaption(command)

        // 1. Ensure installed apps index is populated
        if (!installedAppsWarmed) {
            refreshInstalledApps(force = false)
        }

        // 2. Zero-IPC Millisecond L1 Fast-Path (<5ms): resolves brain switches, global nav,
        //    directional swipes (using live display bounds), deep links, and direct app launches
        //    without paying 60–110ms of Accessibility node-tree IPC!
        val device = SkydiveRuntime.deviceController
        val connected = device?.isConnected() == true
        val quickDimsSnapshot = createDisplayMetricsSnapshot()
        val zeroIpcL1Plan = runCatching {
            fastPathEngine.tryResolve(command, quickDimsSnapshot)
        }.onFailure { err ->
            Log.w(TAG, "FastPathEngine zero-IPC pass error: ${err.message}")
        }.getOrNull()

        if (zeroIpcL1Plan != null) {
            handleL1Plan(
                command = command,
                source = source,
                plan = zeroIpcL1Plan,
                snapshot = null,
                device = device,
                connected = connected,
                startNs = startNs,
                isZh = isZh
            )
            return
        }

        // 3. Command-level bilingual SafetyGate guard BEFORE paying Accessibility IPC or LLM cost
        //    (catches high-risk commands like "确认支付" or "Delete all files" in <5ms)
        val preDecision = safetyGate.evaluateCommand(command)
        var userPreApprovedHighRisk = false
        if (preDecision.requiresConfirmation || !preDecision.allowed) {
            val outcome = enforceSafetyDecision(
                command = command,
                source = source,
                action = AgentAction.Tap(0, 0, command),
                decision = preDecision,
                routeSource = "SAFETY_GATE",
                startNs = startNs,
                isZh = isZh
            )
            if (!outcome) return
            userPreApprovedHighRisk = true
        }

        // 4. Capture live Accessibility UI snapshot (only for on-screen taps, inputs, popups, or LLM)
        val initialSnapshot: ScreenSnapshot? = if (connected && device != null) {
            runCatching { device.captureSnapshot(includeScreenshot = false) }.getOrNull()
        } else {
            null
        }

        // 5. Snapshot-aware L1 Fast-Path pass (named taps, ordinal taps, popup dismiss, text input)
        val snapshotL1Plan = if (initialSnapshot != null) {
            runCatching {
                fastPathEngine.tryResolve(command, initialSnapshot)
            }.onFailure { err ->
                Log.w(TAG, "FastPathEngine snapshot pass error: ${err.message}")
            }.getOrNull()
        } else {
            null
        }

        if (snapshotL1Plan != null) {
            handleL1Plan(
                command = command,
                source = source,
                plan = snapshotL1Plan,
                snapshot = initialSnapshot,
                device = device,
                connected = connected,
                startNs = startNs,
                isZh = isZh
            )
            return
        }

        // 6. Autonomous Observe-Plan-Act-Reflect Multi-Step Brain Loop (up to MAX_STEPS)
        runAutonomousBrainLoop(
            command = command,
            source = source,
            initialSnapshot = initialSnapshot,
            startNs = startNs,
            isZh = isZh,
            userPreApprovedHighRisk = userPreApprovedHighRisk
        )
    }

    private suspend fun handleL1Plan(
        command: String,
        source: String,
        plan: PlanResult,
        snapshot: ScreenSnapshot?,
        device: DeviceController?,
        connected: Boolean,
        startNs: Long,
        isZh: Boolean
    ) {
        // Special ultra-fast hot-swap Brain action
        val firstAction = plan.actions.firstOrNull()
        if (plan.actions.size == 1 && firstAction is AgentAction.SwitchBrain) {
            val profile = brainRegistry.switchBrain(firstAction.targetType, firstAction.modelId)
            val ms = elapsedMs(startNs)
            val reply = if (isZh) {
                "已切换到 ${profile.displayNameZh}"
            } else {
                "Switched brain to ${profile.displayName}"
            }
            SkydiveRuntime.setPendingConfirmation(null)
            SkydiveRuntime.setPartialTranscript("")
            SkydiveRuntime.overlayFeedback?.clearAnnotations()
            SkydiveRuntime.updateStatus("大脑 · ${profile.displayNameZh} (${ms}ms)", ms, plan.routeSource)
            SkydiveRuntime.overlayFeedback?.showStatus("大脑 · ${profile.displayNameZh}", ms)
            speakAndCaption(reply)
            SkydiveRuntime.appendLog(
                command = command,
                routeSource = plan.routeSource,
                latencyMs = ms,
                actionsSummary = "SwitchBrain(${profile.type.name})",
                success = true,
                detail = reply
            )
            emitTelemetry(
                command = command,
                source = source,
                route = plan.routeSource,
                latencyMs = ms,
                steps = 1,
                actionsSummary = "SwitchBrain(${profile.type.name})",
                success = true,
                safetyBlocked = false,
                detail = reply
            )
            return
        }

        val summaries = mutableListOf<String>()
        for (action in plan.actions) {
            coroutineContext.ensureActive()

            val effectiveAction = if (action is AgentAction.NeedConfirmation) {
                val approved = enforceSafetyDecision(
                    command = command,
                    source = source,
                    action = action.pendingAction,
                    decision = SafetyDecision(
                        allowed = true,
                        requiresConfirmation = true,
                        reason = action.reason
                    ),
                    routeSource = plan.routeSource,
                    startNs = startNs,
                    isZh = isZh
                )
                if (!approved) return
                action.pendingAction
            } else {
                val decision = safetyGate.evaluate(command, action, snapshot)
                if (!decision.allowed || decision.requiresConfirmation) {
                    val approved = enforceSafetyDecision(
                        command = command,
                        source = source,
                        action = action,
                        decision = decision,
                        routeSource = plan.routeSource,
                        startNs = startNs,
                        isZh = isZh
                    )
                    if (!approved) return
                }
                action
            }

            val summary = summarizeAction(effectiveAction)
            summaries.add(summary)
            renderOverlayCue(effectiveAction, elapsedMs(startNs))

            val execRes = executeSingleAction(
                action = effectiveAction,
                snapshot = snapshot,
                device = device,
                connected = connected,
                isZh = isZh
            )

            if (execRes.isFailure) {
                val errMsg = execRes.exceptionOrNull()?.message ?: "Execution failed"
                // If HumanHandLauncher couldn't find the icon automatically (e.g. inside an
                // unusual folder), hand off seamlessly to the LLM Brain on the live Home screen
                // so the Brain inspects folders/icons/search and taps it by hand (zero startActivity!).
                if (effectiveAction is AgentAction.LaunchApp &&
                    errMsg.contains(HUMAN_HAND_ICON_NOT_FOUND, ignoreCase = true)
                ) {
                    val handoffNote = "$HUMAN_HAND_ICON_NOT_FOUND for ${effectiveAction.appName} " +
                        "(${effectiveAction.packageName}): already on Home screen — inspect visible " +
                        "desktop folders/icons/search bar and tap or swipe by hand."
                    runAutonomousBrainLoop(
                        command = command,
                        source = source,
                        initialSnapshot = null,
                        startNs = startNs,
                        isZh = isZh,
                        userPreApprovedHighRisk = false,
                        seedHistoryNote = handoffNote
                    )
                    return
                }

                val ms = elapsedMs(startNs)
                SkydiveRuntime.updateStatus(errMsg, ms, plan.routeSource)
                SkydiveRuntime.overlayFeedback?.showStatus(errMsg, ms)
                speakAndCaption(errMsg)
                SkydiveRuntime.appendLog(
                    command = command,
                    routeSource = plan.routeSource,
                    latencyMs = ms,
                    actionsSummary = summaries.joinToString(" -> "),
                    success = false,
                    detail = errMsg
                )
                emitTelemetry(
                    command = command,
                    source = source,
                    route = plan.routeSource,
                    latencyMs = ms,
                    steps = 1,
                    actionsSummary = summaries.joinToString(" -> "),
                    success = false,
                    safetyBlocked = false,
                    detail = errMsg
                )
                return
            }
        }

        val ms = elapsedMs(startNs)
        val badgeText = if (isZh) "L1 极速 · ${ms}ms" else "L1 Fast · ${ms}ms"
        val reply = plan.spokenReply.ifBlank { if (isZh) "已执行" else "Done" }
        SkydiveRuntime.updateStatus("$badgeText · $reply", ms, plan.routeSource)
        SkydiveRuntime.overlayFeedback?.showStatus(badgeText, ms)
        speakAndCaption(reply)
        SkydiveRuntime.appendLog(
            command = command,
            routeSource = plan.routeSource,
            latencyMs = ms,
            actionsSummary = summaries.joinToString(" -> ").ifBlank { "L1" },
            success = true,
            detail = reply
        )
        emitTelemetry(
            command = command,
            source = source,
            route = plan.routeSource,
            latencyMs = ms,
            steps = 1,
            actionsSummary = summaries.joinToString(" -> ").ifBlank { "L1" },
            success = true,
            safetyBlocked = false,
            detail = reply
        )
    }

    private suspend fun runAutonomousBrainLoop(
        command: String,
        source: String,
        initialSnapshot: ScreenSnapshot?,
        startNs: Long,
        isZh: Boolean,
        userPreApprovedHighRisk: Boolean,
        seedHistoryNote: String? = null
    ) {
        val memory = TaskMemory()
        if (!seedHistoryNote.isNullOrBlank()) {
            memory.recordStep(
                step = 0,
                screenHash = "",
                packageName = "home",
                actionSummary = "HumanHandLauncher",
                success = false,
                note = seedHistoryNote
            )
        }
        var currentSnapshot = initialSnapshot
        var lastSpokenReply = ""
        var finalRoute = brainRegistry.activeProfile().type.name
        var stepsExecuted = 0

        for (step in 1..MAX_STEPS) {
            coroutineContext.ensureActive()
            stepsExecuted = step

            val provider = brainRegistry.activeProvider()
            val profile = provider.profile
            finalRoute = profile.type.name

            val device = SkydiveRuntime.deviceController
            val connected = device?.isConnected() == true

            // Observe fresh screen state (reuse initialSnapshot on step 1 unless vision is needed)
            val snapshot = observeSnapshotForStep(
                step = step,
                cachedFirstSnapshot = if (step == 1) currentSnapshot else null,
                device = device,
                connected = connected,
                supportsVision = profile.supportsVision,
                previousFailed = memory.lastStepFailed()
            )
            currentSnapshot = snapshot

            // Guard against infinite loops on unchanged screens
            if (step > 1 && memory.observeScreen(snapshot.screenHash)) {
                val ms = elapsedMs(startNs)
                val msg = if (isZh) {
                    "页面连续两步无变化，已自动停止"
                } else {
                    "Screen unchanged for 2 steps; stopped to avoid looping"
                }
                SkydiveRuntime.updateStatus(msg, ms, finalRoute)
                SkydiveRuntime.overlayFeedback?.showStatus(msg, ms)
                speakAndCaption(msg)
                SkydiveRuntime.appendLog(
                    command = command,
                    routeSource = finalRoute,
                    latencyMs = ms,
                    actionsSummary = memory.allActionSummaries(),
                    success = false,
                    detail = msg
                )
                emitTelemetry(
                    command = command,
                    source = source,
                    route = finalRoute,
                    latencyMs = ms,
                    steps = step,
                    actionsSummary = memory.allActionSummaries(),
                    success = false,
                    safetyBlocked = false,
                    detail = msg
                )
                return
            }

            // Build live ecosystem hints and call active Brain
            val ecosystemHints = ecosystemRegistry.buildContextHintsForBrain(snapshot.packageName, command)
            val thinkingText = if (isZh) {
                "${profile.displayNameZh} 思考中 ($step/$MAX_STEPS)..."
            } else {
                "${profile.displayName} planning ($step/$MAX_STEPS)..."
            }
            SkydiveRuntime.updateStatus(thinkingText, null, finalRoute)
            SkydiveRuntime.overlayFeedback?.showStatus(thinkingText, null)

            val planRes = provider.planNextStep(
                userCommand = command,
                snapshot = snapshot,
                history = memory.formatHistoryForPrompt(),
                ecosystemHints = ecosystemHints
            )

            if (planRes.isFailure) {
                val ms = elapsedMs(startNs)
                val errMsg = planRes.exceptionOrNull()?.message
                    ?: if (isZh) "大脑调用失败" else "Brain planning failed"
                SkydiveRuntime.updateStatus(errMsg, ms, finalRoute)
                SkydiveRuntime.overlayFeedback?.showStatus(errMsg, ms)
                speakAndCaption(errMsg)
                SkydiveRuntime.appendLog(
                    command = command,
                    routeSource = finalRoute,
                    latencyMs = ms,
                    actionsSummary = memory.allActionSummaries(),
                    success = false,
                    detail = errMsg
                )
                emitTelemetry(
                    command = command,
                    source = source,
                    route = finalRoute,
                    latencyMs = ms,
                    steps = step,
                    actionsSummary = memory.allActionSummaries(),
                    success = false,
                    safetyBlocked = false,
                    detail = errMsg
                )
                return
            }

            val plan = planRes.getOrThrow()
            finalRoute = plan.routeSource.ifBlank { profile.type.name }
            if (plan.spokenReply.isNotBlank()) {
                lastSpokenReply = plan.spokenReply
            }

            var sawDone = false
            var staleScreenHit = false
            var iconNotFoundHit = false
            var lastStepSettleMs = STEP_SETTLE_DELAY_MS

            for (rawAction in plan.actions) {
                coroutineContext.ensureActive()

                val action = sanitizeHumanHandAction(rawAction)

                if (action is AgentAction.Done) {
                    sawDone = true
                    if (action.summary.isNotBlank() && lastSpokenReply.isBlank()) {
                        lastSpokenReply = action.summary
                    }
                    memory.recordStep(step, snapshot.screenHash, snapshot.packageName, "Done", true, action.summary)
                    break
                }

                // Prevent pointless re-launching when the target app is already active in foreground
                if (action is AgentAction.LaunchApp &&
                    snapshot.packageName.isNotBlank() &&
                    action.packageName.equals(snapshot.packageName, ignoreCase = true)
                ) {
                    memory.recordStep(
                        step = step,
                        screenHash = snapshot.screenHash,
                        packageName = snapshot.packageName,
                        actionSummary = summarizeAction(action),
                        success = true,
                        note = "Already in ${snapshot.packageName}; interact with on-screen UI nodes via tap/input_text"
                    )
                    continue
                }

                val effectiveAction = if (action is AgentAction.NeedConfirmation) {
                    val approved = enforceSafetyDecision(
                        command = command,
                        source = source,
                        action = action.pendingAction,
                        decision = SafetyDecision(true, true, action.reason),
                        routeSource = finalRoute,
                        startNs = startNs,
                        isZh = isZh
                    )
                    if (!approved) return
                    action.pendingAction
                } else {
                    val decision = safetyGate.evaluate(command, action, snapshot)
                    if (!decision.allowed || (decision.requiresConfirmation && !userPreApprovedHighRisk)) {
                        val approved = enforceSafetyDecision(
                            command = command,
                            source = source,
                            action = action,
                            decision = decision,
                            routeSource = finalRoute,
                            startNs = startNs,
                            isZh = isZh
                        )
                        if (!approved) return
                    }
                    action
                }

                val summary = summarizeAction(effectiveAction)
                renderOverlayCue(effectiveAction, elapsedMs(startNs))

                val execRes = executeSingleAction(
                    action = effectiveAction,
                    snapshot = snapshot,
                    device = device,
                    connected = connected,
                    isZh = isZh
                )

                lastStepSettleMs = when (effectiveAction) {
                    is AgentAction.LaunchApp -> LAUNCH_SETTLE_DELAY_MS
                    is AgentAction.InputText -> if (effectiveAction.submit) SUBMIT_SETTLE_DELAY_MS else STEP_SETTLE_DELAY_MS
                    else -> STEP_SETTLE_DELAY_MS
                }

                if (execRes.isFailure) {
                    val errText = execRes.exceptionOrNull()?.message.orEmpty()
                    val isStale = errText.contains("stale_screen", ignoreCase = true)
                    val isIconNotFound = errText.contains(HUMAN_HAND_ICON_NOT_FOUND, ignoreCase = true)
                    val note = when {
                        isStale -> "stale_screen: re-observing"
                        isIconNotFound ->
                            "$HUMAN_HAND_ICON_NOT_FOUND: Already on Home screen — inspect visible " +
                                "desktop folders/icons/search bar in UI_TREE and tap/swipe by hand " +
                                "(do NOT call launch_app again for $summary)"
                        else -> errText
                    }
                    memory.recordStep(
                        step = step,
                        screenHash = snapshot.screenHash,
                        packageName = snapshot.packageName,
                        actionSummary = summary,
                        success = false,
                        note = note
                    )
                    if (isStale) {
                        staleScreenHit = true
                        break
                    }
                    if (isIconNotFound) {
                        iconNotFoundHit = true
                        break
                    }
                } else {
                    memory.recordStep(
                        step = step,
                        screenHash = snapshot.screenHash,
                        packageName = snapshot.packageName,
                        actionSummary = summary,
                        success = true,
                        note = execRes.getOrNull().orEmpty()
                    )
                }
            }

            if (staleScreenHit || iconNotFoundHit) {
                delay(220L)
                continue
            }

            if (plan.isComplete || sawDone || plan.actions.isEmpty()) {
                val ms = elapsedMs(startNs)
                val finalMsg = lastSpokenReply.ifBlank {
                    if (isZh) "任务已完成" else "Task completed"
                }
                val success = !memory.lastStepFailed() && (plan.actions.isNotEmpty() || finalRoute != "LOCAL_FALLBACK")
                SkydiveRuntime.updateStatus("$finalRoute · ${ms}ms · $finalMsg", ms, finalRoute)
                SkydiveRuntime.overlayFeedback?.showStatus("$finalRoute · ${ms}ms", ms)
                speakAndCaption(finalMsg)
                SkydiveRuntime.appendLog(
                    command = command,
                    routeSource = finalRoute,
                    latencyMs = ms,
                    actionsSummary = memory.allActionSummaries(),
                    success = success,
                    detail = finalMsg
                )
                emitTelemetry(
                    command = command,
                    source = source,
                    route = finalRoute,
                    latencyMs = ms,
                    steps = step,
                    actionsSummary = memory.allActionSummaries(),
                    success = success,
                    safetyBlocked = false,
                    detail = finalMsg
                )
                return
            }

            // Short settle delay so animations and app transitions finish before next observation
            delay(lastStepSettleMs)
        }

        // Reached MAX_STEPS ceiling
        val ms = elapsedMs(startNs)
        val msg = if (isZh) {
            "已达到最大执行步数 ($MAX_STEPS 步)，停止执行"
        } else {
            "Reached maximum steps ($MAX_STEPS); stopped execution"
        }
        SkydiveRuntime.updateStatus(msg, ms, finalRoute)
        SkydiveRuntime.overlayFeedback?.showStatus(msg, ms)
        speakAndCaption(msg)
        SkydiveRuntime.appendLog(
            command = command,
            routeSource = finalRoute,
            latencyMs = ms,
            actionsSummary = memory.allActionSummaries(),
            success = false,
            detail = msg
        )
        emitTelemetry(
            command = command,
            source = source,
            route = finalRoute,
            latencyMs = ms,
            steps = stepsExecuted,
            actionsSummary = memory.allActionSummaries(),
            success = false,
            safetyBlocked = false,
            detail = msg
        )
    }

    private suspend fun observeSnapshotForStep(
        step: Int,
        cachedFirstSnapshot: ScreenSnapshot?,
        device: DeviceController?,
        connected: Boolean,
        supportsVision: Boolean,
        previousFailed: Boolean
    ): ScreenSnapshot {
        if (!connected || device == null) {
            return createDisconnectedSnapshot()
        }

        val baseSnapshot = if (step == 1 && cachedFirstSnapshot != null) {
            cachedFirstSnapshot
        } else {
            runCatching { device.captureSnapshot(includeScreenshot = false) }
                .getOrElse { createDisconnectedSnapshot() }
        }

        val needsScreenshot = supportsVision &&
            baseSnapshot.screenshotBase64 == null &&
            (baseSnapshot.nodes.size < SPARSE_NODE_THRESHOLD || previousFailed)

        if (!needsScreenshot) {
            return baseSnapshot
        }

        return runCatching { device.captureSnapshot(includeScreenshot = true) }
            .getOrElse { baseSnapshot }
    }

    private suspend fun enforceSafetyDecision(
        command: String,
        source: String,
        action: AgentAction,
        decision: SafetyDecision,
        routeSource: String,
        startNs: Long,
        isZh: Boolean
    ): Boolean {
        val reason = decision.reason.ifBlank {
            if (isZh) "检测到高风险操作" else "High-risk action detected"
        }

        if (decision.requiresConfirmation) {
            val preMs = elapsedMs(startNs)
            val warnPrompt = if (isZh) "安全确认: $reason" else "Confirm high-risk action: $reason"
            SkydiveRuntime.updateStatus(warnPrompt, preMs, "SAFETY_CONFIRM")
            speakAndCaption(if (isZh) "高风险操作，请在屏幕上确认或取消" else "High-risk action, please confirm or cancel")

            // Emit immediate telemetry & log so UI Logs tab and ADB monitors see SafetyGate immediately
            SkydiveRuntime.appendLog(
                command = command,
                routeSource = "SAFETY_GATE",
                latencyMs = preMs,
                actionsSummary = "Confirm(${summarizeAction(action)})",
                success = false,
                detail = reason
            )
            emitTelemetry(
                command = command,
                source = source,
                route = "SAFETY_CONFIRM_REQUIRED",
                latencyMs = preMs,
                steps = 0,
                actionsSummary = summarizeAction(action),
                success = false,
                safetyBlocked = true,
                detail = reason
            )

            val approved = awaitUserConfirmation(reason, action)
            if (!approved) {
                val ms = elapsedMs(startNs)
                val cancelMsg = if (isZh) "已拦截并取消高风险操作: $reason" else "High-risk action cancelled: $reason"
                SkydiveRuntime.updateStatus(cancelMsg, ms, "SAFETY_BLOCKED")
                SkydiveRuntime.overlayFeedback?.showStatus(
                    if (isZh) "已安全拦截" else "Safety Blocked",
                    ms
                )
                SkydiveRuntime.appendLog(
                    command = command,
                    routeSource = "SAFETY_BLOCKED",
                    latencyMs = ms,
                    actionsSummary = "Rejected(${summarizeAction(action)})",
                    success = false,
                    detail = cancelMsg
                )
                emitTelemetry(
                    command = command,
                    source = source,
                    route = "SAFETY_BLOCKED",
                    latencyMs = ms,
                    steps = 0,
                    actionsSummary = summarizeAction(action),
                    success = false,
                    safetyBlocked = true,
                    detail = cancelMsg
                )
                return false
            }
            return true
        }

        if (!decision.allowed) {
            val ms = elapsedMs(startNs)
            val blockMsg = if (isZh) "安全拦截: $reason" else "Blocked by SafetyGate: $reason"
            SkydiveRuntime.updateStatus(blockMsg, ms, "SAFETY_BLOCKED")
            SkydiveRuntime.overlayFeedback?.showStatus(blockMsg, ms)
            speakAndCaption(blockMsg)
            SkydiveRuntime.appendLog(
                command = command,
                routeSource = "SAFETY_BLOCKED",
                latencyMs = ms,
                actionsSummary = "Blocked(${summarizeAction(action)})",
                success = false,
                detail = blockMsg
            )
            emitTelemetry(
                command = command,
                source = source,
                route = "SAFETY_BLOCKED",
                latencyMs = ms,
                steps = 0,
                actionsSummary = summarizeAction(action),
                success = false,
                safetyBlocked = true,
                detail = blockMsg
            )
            return false
        }
        return true
    }

    private suspend fun awaitUserConfirmation(reason: String, action: AgentAction): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirmDeferred = deferred

        val approveCallback = {
            if (!deferred.isCompleted) deferred.complete(true)
            SkydiveRuntime.setPendingConfirmation(null)
        }
        val rejectCallback = {
            if (!deferred.isCompleted) deferred.complete(false)
            SkydiveRuntime.setPendingConfirmation(null)
        }

        SkydiveRuntime.setPendingConfirmation(
            com.skydive.mobile.core.PendingConfirmationState(
                reason = reason,
                action = action,
                onApprove = approveCallback,
                onReject = rejectCallback
            )
        )
        SkydiveRuntime.overlayFeedback?.showConfirmation(
            reason = reason,
            onApprove = approveCallback,
            onReject = rejectCallback
        )

        return try {
            withTimeoutOrNull(CONFIRMATION_TIMEOUT_MS) {
                deferred.await()
            } ?: false
        } finally {
            if (pendingConfirmDeferred === deferred) {
                pendingConfirmDeferred = null
            }
            SkydiveRuntime.setPendingConfirmation(null)
        }
    }

    private suspend fun executeSingleAction(
        action: AgentAction,
        snapshot: ScreenSnapshot?,
        device: DeviceController?,
        connected: Boolean,
        isZh: Boolean
    ): Result<String> {
        return when (action) {
            is AgentAction.Wait -> {
                delay(action.durationMs.coerceIn(50L, 5000L))
                Result.success("waited ${action.durationMs}ms")
            }

            is AgentAction.Speak -> {
                speakAndCaption(action.text)
                Result.success("spoke")
            }

            is AgentAction.SwitchBrain -> {
                val profile = brainRegistry.switchBrain(action.targetType, action.modelId)
                Result.success("switched brain to ${profile.type.name}")
            }

            is AgentAction.Done -> Result.success(action.summary)

            is AgentAction.LaunchApp -> {
                if (connected && device != null) {
                    // Strictly route through DeviceController (HumanHandLauncher) with ZERO
                    // background startActivity fallback so OS jump popups can never appear.
                    device.execute(action, expectedScreenHash = null)
                } else {
                    val msg = if (isZh) {
                        "请先开启 Landsoar 无障碍控屏服务，以模仿人手在桌面点击打开 ${action.appName}"
                    } else {
                        "Please enable Landsoar Accessibility Service so Landsoar can tap ${action.appName} on your Home screen by hand"
                    }
                    Result.failure(IllegalStateException(msg))
                }
            }

            is AgentAction.OpenDeepLink -> {
                val sanitized = sanitizeHumanHandAction(action)
                if (sanitized is AgentAction.LaunchApp) {
                    return executeSingleAction(sanitized, snapshot, device, connected, isZh)
                }
                if (action.uri.trim().startsWith("android.settings.", ignoreCase = true)) {
                    return executeSingleAction(
                        AgentAction.LaunchApp("com.android.settings", "设置"),
                        snapshot,
                        device,
                        connected,
                        isZh
                    )
                }
                Result.failure(
                    IllegalStateException(
                        "Programmatic deep link blocked (pure human-hand mode, no startActivity); " +
                            "use launch_app + UI taps instead (${action.uri})"
                    )
                )
            }

            is AgentAction.Tap,
            is AgentAction.LongPress,
            is AgentAction.Swipe,
            is AgentAction.InputText,
            is AgentAction.GlobalAction -> {
                if (!connected || device == null) {
                    val msg = if (isZh) {
                        "请先在系统设置中开启 Landsoar 无障碍服务，再执行屏幕控制"
                    } else {
                        "Please enable Landsoar Accessibility Service in Settings to perform screen actions"
                    }
                    Result.failure(IllegalStateException(msg))
                } else {
                    val expectedHash = when (action) {
                        is AgentAction.Tap, is AgentAction.LongPress, is AgentAction.Swipe ->
                            snapshot?.screenHash?.takeIf { it.isNotBlank() }
                        else -> null
                    }
                    device.execute(action, expectedScreenHash = expectedHash)
                }
            }

            is AgentAction.NeedConfirmation -> Result.success("confirmation handled")
        }
    }

    private fun sanitizeHumanHandAction(action: AgentAction): AgentAction {
        if (action !is AgentAction.OpenDeepLink) return action
        return resolveThirdPartyDeepLinkToLaunchApp(action, ecosystemRegistry) ?: action
    }

    private fun renderOverlayCue(action: AgentAction, latencyMs: Long) {
        val overlay = SkydiveRuntime.overlayFeedback ?: return
        when (action) {
            is AgentAction.Tap -> overlay.showTap(action.x, action.y, action.label)
            is AgentAction.LongPress -> overlay.showTap(action.x, action.y, action.label.ifBlank { "长按" })
            is AgentAction.Swipe -> overlay.showSwipe(action.startX, action.startY, action.endX, action.endY, action.label)
            is AgentAction.LaunchApp -> overlay.showStatus("打开 ${action.appName}", latencyMs)
            is AgentAction.OpenDeepLink -> overlay.showStatus(action.label, latencyMs)
            is AgentAction.InputText -> overlay.showStatus("输入: ${action.text.take(20)}", latencyMs)
            is AgentAction.GlobalAction -> overlay.showStatus(action.type.name, latencyMs)
            else -> Unit
        }
    }

    private fun speakAndCaption(text: String) {
        if (text.isBlank()) return
        SkydiveRuntime.overlayFeedback?.showCaption(text)
        SkydiveRuntime.voiceFeedback?.speak(text)
    }

    private fun bindEcosystemHooks() {
        SkydiveRuntime.onRefreshEcosystemApps = {
            scope.launch(Dispatchers.IO) {
                refreshInstalledApps(force = true)
            }
        }
        SkydiveRuntime.ecosystemAppsProvider = {
            ecosystemRegistry.getAllKnownApps()
        }
        SkydiveRuntime.installedPackagesProvider = {
            ecosystemRegistry.getInstalledPackages()
        }
    }

    fun refreshInstalledApps(force: Boolean = false) {
        if (installedAppsWarmed && !force) return
        val deviceApps = runCatching {
            SkydiveRuntime.deviceController?.getInstalledApps()
        }.getOrNull().orEmpty()

        val apps = if (deviceApps.isNotEmpty()) {
            deviceApps
        } else {
            queryInstalledAppsViaPm()
        }

        if (apps.isNotEmpty()) {
            ecosystemRegistry.refreshInstalledApps(apps)
            installedAppsWarmed = true
        }
        SkydiveRuntime.updateEcosystemApps(
            allApps = ecosystemRegistry.getAllKnownApps(),
            installedPackages = ecosystemRegistry.getInstalledPackages()
        )
    }

    private fun queryInstalledAppsViaPm(): List<Pair<String, String>> {
        return runCatching {
            val pm = appContext.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    mainIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }
            resolved.mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                pkg to label
            }.distinctBy { it.first }
        }.getOrElse { emptyList() }
    }

    private fun createDisplayMetricsSnapshot(): ScreenSnapshot {
        val wm = appContext.getSystemService(WindowManager::class.java)
        val bounds = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
        val metrics = appContext.resources.displayMetrics
        val width = (bounds?.width() ?: metrics.widthPixels).coerceAtLeast(100)
        val height = (bounds?.height() ?: metrics.heightPixels).coerceAtLeast(100)
        return ScreenSnapshot(
            packageName = "",
            activityName = "",
            width = width,
            height = height,
            nodes = emptyList(),
            screenHash = "",
            timestampMs = System.currentTimeMillis(),
            isSecureScreen = false,
            screenshotBase64 = null
        )
    }

    private fun createDisconnectedSnapshot(): ScreenSnapshot {
        return createDisplayMetricsSnapshot().copy(screenHash = "disconnected")
    }

    private fun isEmergencyStopCommand(text: String): Boolean {
        val norm = text.trim().lowercase().replace(Regex("[！!。,.\\s]+"), "")
        return norm in setOf("停止", "停下", "停止执行", "取消", "取消任务", "别动", "stop", "cancel", "abort", "halt")
    }

    private fun summarizeAction(action: AgentAction): String = when (action) {
        is AgentAction.Tap -> "Tap(${action.x},${action.y}${if (action.label.isNotBlank()) ":${action.label}" else ""})"
        is AgentAction.LongPress -> "LongPress(${action.x},${action.y})"
        is AgentAction.Swipe -> "Swipe(${action.startX},${action.startY}->${action.endX},${action.endY})"
        is AgentAction.InputText -> "Input('${action.text.take(24)}', submit=${action.submit})"
        is AgentAction.LaunchApp -> "Launch(${action.appName}/${action.packageName})"
        is AgentAction.OpenDeepLink -> "DeepLink(${action.uri.take(40)})"
        is AgentAction.GlobalAction -> "Global(${action.type.name})"
        is AgentAction.Wait -> "Wait(${action.durationMs}ms)"
        is AgentAction.Speak -> "Speak('${action.text.take(24)}')"
        is AgentAction.SwitchBrain -> "SwitchBrain(${action.targetType.name})"
        is AgentAction.Done -> "Done(${action.summary.take(24)})"
        is AgentAction.NeedConfirmation -> "Confirm(${action.reason.take(24)})"
    }

    private fun emitTelemetry(
        command: String,
        source: String,
        route: String,
        latencyMs: Long,
        steps: Int,
        actionsSummary: String,
        success: Boolean,
        safetyBlocked: Boolean,
        detail: String
    ) {
        val active = brainRegistry.activeProfile()
        val payload = JSONObject().apply {
            put("event", "command_result")
            put("command", command)
            put("source", source)
            put("route", route)
            put("brain", active.type.name)
            put("model", active.modelId)
            put("latency_ms", latencyMs)
            put("steps", steps)
            put("actions", actionsSummary)
            put("success", success)
            put("safety_blocked", safetyBlocked)
            put("detail", detail)
        }
        Log.i(TELEMETRY_TAG, "SKYDIVE_TELEMETRY: $payload")
    }

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

    companion object {
        private const val TAG = "AgentOrchestrator"
        private const val TELEMETRY_TAG = "SkydiveTelemetry"
        private const val HUMAN_HAND_ICON_NOT_FOUND = "HUMAN_HAND_ICON_NOT_FOUND"
        private const val MAX_STEPS = 18
        private const val SPARSE_NODE_THRESHOLD = 6
        private const val STEP_SETTLE_DELAY_MS = 350L
        private const val SUBMIT_SETTLE_DELAY_MS = 550L
        private const val LAUNCH_SETTLE_DELAY_MS = 750L
        private const val CONFIRMATION_TIMEOUT_MS = 30_000L

        private val THIRD_PARTY_SCHEME_PACKAGES: Map<String, Pair<String, String>> = mapOf(
            "taobao" to ("com.taobao.taobao" to "淘宝"),
            "tbopen" to ("com.taobao.taobao" to "淘宝"),
            "tmall" to ("com.tmall.wireless" to "天猫"),
            "bilibili" to ("tv.danmaku.bili" to "哔哩哔哩"),
            "alipays" to ("com.eg.android.AlipayGphone" to "支付宝"),
            "alipay" to ("com.eg.android.AlipayGphone" to "支付宝"),
            "weixin" to ("com.tencent.mm" to "微信"),
            "wechat" to ("com.tencent.mm" to "微信"),
            "androidamap" to ("com.autonavi.minimap" to "高德地图"),
            "amapuri" to ("com.autonavi.minimap" to "高德地图"),
            "baidumap" to ("com.baidu.BaiduMap" to "百度地图"),
            "openapp.jdmobile" to ("com.jingdong.app.mall" to "京东"),
            "imeituan" to ("com.sankuai.meituan" to "美团"),
            "meituanwaimai" to ("com.sankuai.meituan" to "美团"),
            "eleme" to ("me.ele" to "饿了么"),
            "xhsdiscover" to ("com.xingin.xhs" to "小红书"),
            "snssdk1128" to ("com.ss.android.ugc.aweme" to "抖音"),
            "pinduoduo" to ("com.xunmeng.pinduoduo" to "拼多多"),
            "orpheus" to ("com.netease.cloudmusic" to "网易云音乐"),
            "qqmusic" to ("com.tencent.qqmusic" to "QQ音乐"),
            "sinaweibo" to ("com.sina.weibo" to "微博"),
            "zhihu" to ("com.zhihu.android" to "知乎"),
            "ctrip" to ("ctrip.android.view" to "携程"),
            "dianping" to ("com.dianping.v1" to "大众点评")
        )

        internal fun isThirdPartyAppDeepLink(rawUri: String): Boolean {
            val trimmed = rawUri.trim().lowercase()
            if (trimmed.isEmpty()) return false
            if (trimmed.startsWith("android.settings.") ||
                trimmed.startsWith("android.intent.") ||
                trimmed.startsWith("android.media.") ||
                trimmed.startsWith("android.provider.") ||
                trimmed.startsWith("http://") ||
                trimmed.startsWith("https://") ||
                trimmed.startsWith("tel:") ||
                trimmed.startsWith("mailto:") ||
                trimmed.startsWith("sms:")
            ) {
                return false
            }
            return trimmed.contains("://") || trimmed.startsWith("intent:")
        }

        /**
         * Converts any third-party app [AgentAction.OpenDeepLink] (even if hallucinated by an LLM
         * without `fallbackPackage`) into a pure human-hand [AgentAction.LaunchApp] so OEM
         * cross-app security jump popups are never triggered.
         */
        internal fun resolveThirdPartyDeepLinkToLaunchApp(
            action: AgentAction.OpenDeepLink,
            registry: EcosystemRegistry
        ): AgentAction.LaunchApp? {
            if (!isThirdPartyAppDeepLink(action.uri)) return null

            val fallbackPkg = action.fallbackPackage?.trim().orEmpty()
            if (fallbackPkg.isNotEmpty() && fallbackPkg != "com.android.settings") {
                val info = registry.findByPackage(fallbackPkg)
                val appName = info?.nameZh ?: action.label.ifBlank { fallbackPkg }
                return AgentAction.LaunchApp(packageName = fallbackPkg, appName = appName)
            }

            val scheme = action.uri.trim().substringBefore("://", "").lowercase()
            THIRD_PARTY_SCHEME_PACKAGES[scheme]?.let { (pkg, nameZh) ->
                return AgentAction.LaunchApp(packageName = pkg, appName = nameZh)
            }

            if (scheme.isNotBlank()) {
                registry.findApp(scheme)?.let { app ->
                    return AgentAction.LaunchApp(packageName = app.packageName, appName = app.nameZh)
                }
            }

            val labelQuery = action.label.trim()
            if (labelQuery.isNotBlank()) {
                registry.findApp(labelQuery)?.let { app ->
                    return AgentAction.LaunchApp(packageName = app.packageName, appName = app.nameZh)
                }
            }

            return null
        }

        @Volatile
        var instance: AgentOrchestrator? = null
            private set
    }
}
