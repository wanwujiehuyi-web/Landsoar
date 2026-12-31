package com.skydive.mobile.fastpath

import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.GlobalActionType
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.ecosystem.DeepLinkRouter
import com.skydive.mobile.ecosystem.EcosystemKnowledge
import com.skydive.mobile.ecosystem.EcosystemRegistry

/**
 * L1 Local Millisecond-Level Instant Control Engine (<15ms target, zero network / zero LLM).
 *
 * Resolves single-intent Chinese, English, and ZH/EN code-switched commands completely on-device.
 * Returns `null` for multi-step, compound, or ambiguous semantic goals so `AgentOrchestrator`
 * escalates cleanly to the active LLM Brain without truncating user intent.
 */
class FastPathEngine(
    private val ecosystemRegistry: EcosystemRegistry = EcosystemRegistry.instance,
    private val deepLinkRouter: DeepLinkRouter = DeepLinkRouter(ecosystemRegistry),
    private val grammar: BilingualGrammar = BilingualGrammar(),
    private val uiTargetMatcher: UiTargetMatcher = UiTargetMatcher()
) {

    fun tryResolve(command: String, snapshot: ScreenSnapshot?): PlanResult? {
        val startNs = System.nanoTime()
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return null

        // 0. Never intercept compound / multi-step instructions in L1
        if (BilingualGrammar.isCompoundCommand(trimmed)) {
            return null
        }

        // 1. Hot-switch LLM Brain meta-command
        grammar.parseBrainSwitch(trimmed)?.let { intent ->
            val reply = if (intent.isZh) {
                "已切换大脑到 ${intent.displayNameZh}"
            } else {
                "Switched brain to ${intent.displayNameEn}"
            }
            return buildResult(
                actions = listOf(AgentAction.SwitchBrain(intent.providerType, intent.modelId)),
                thought = "L1 brain switch to ${intent.providerType}",
                spokenReply = reply,
                startNs = startNs
            )
        }

        // 2. System global navigation (Back, Home, Recents, Notifications, Quick Settings, Lock)
        grammar.parseGlobalNav(trimmed)?.let { intent ->
            val reply = globalNavReply(intent.type, intent.isZh)
            return buildResult(
                actions = listOf(AgentAction.GlobalAction(intent.type)),
                thought = "L1 global action ${intent.type}",
                spokenReply = reply,
                startNs = startNs
            )
        }

        // 3. Directional scrolling / swiping
        grammar.parseScroll(trimmed)?.let { intent ->
            val width = (snapshot?.width ?: DEFAULT_WIDTH).coerceAtLeast(100)
            val height = (snapshot?.height ?: DEFAULT_HEIGHT).coerceAtLeast(100)
            val (action, reply) = buildScrollAction(intent.direction, width, height, intent.isZh)
            return buildResult(
                actions = listOf(action),
                thought = "L1 directional scroll ${intent.direction}",
                spokenReply = reply,
                startNs = startNs
            )
        }

        // Never run UI-node matching against Landsoar's own foreground UI/transcript views
        val externalSnapshot = snapshot?.takeUnless { it.packageName in SELF_PACKAGES }

        // 4. Popup / splash-ad dismiss (requires live target on external screen)
        grammar.parseDismissPopup(trimmed)?.let { intent ->
            val match = uiTargetMatcher.findPopupDismissTarget(externalSnapshot) ?: return null
            val reply = if (intent.isZh) "已关闭${match.matchedLabel}" else "Dismissed ${match.matchedLabel}"
            return buildResult(
                actions = listOf(
                    AgentAction.Tap(
                        x = match.node.bounds.centerX,
                        y = match.node.bounds.centerY,
                        label = match.matchedLabel
                    )
                ),
                thought = "L1 popup dismiss '${match.matchedLabel}' (score=${"%.2f".format(match.score)})",
                spokenReply = reply,
                startNs = startNs
            )
        }

        // 5. System settings shortcuts only (third-party deep links are disabled by default so
        //    cross-app search/navigation escalates to the Brain for pure human-hand interaction)
        deepLinkRouter.resolve(trimmed)?.let { resolved ->
            return buildResult(
                actions = listOf(resolved.action),
                thought = resolved.thought,
                spokenReply = resolved.spokenReply,
                startNs = startNs
            )
        }

        // 6. Direct single-app launch: ALWAYS emit AgentAction.LaunchApp so HumanHandLauncher
        //    physically presses Home and taps the desktop icon like a human finger (zero OS popups)
        grammar.parseLaunchApp(trimmed)?.let { intent ->
            val app = ecosystemRegistry.findApp(intent.appQuery)
            if (app != null) {
                val displayName = if (intent.isZh) app.nameZh else app.nameEn
                val reply = if (intent.isZh) "正在打开$displayName" else "Opening $displayName"
                return buildResult(
                    actions = listOf(AgentAction.LaunchApp(app.packageName, displayName)),
                    thought = "L1 human-hand launch app ${app.id} (${app.packageName})",
                    spokenReply = reply,
                    startNs = startNs
                )
            }
            // Escalate immediately when the query looks like an app + extra goal words or a long phrase
            if (intent.appQuery.length > MAX_INLINE_UI_OPEN_QUERY_LEN ||
                ecosystemRegistry.containsKnownAppMention(intent.appQuery)
            ) {
                return null
            }
            // Only allow on-screen UI toggle fallback for short labels outside Landsoar itself
            val uiMatch = uiTargetMatcher.findBestMatch(intent.appQuery, externalSnapshot)
            if (uiMatch != null && uiMatch.score >= 0.85f) {
                val reply = if (intent.isZh) "已打开${uiMatch.matchedLabel}" else "Opened ${uiMatch.matchedLabel}"
                return buildResult(
                    actions = listOf(
                        AgentAction.Tap(
                            x = uiMatch.node.bounds.centerX,
                            y = uiMatch.node.bounds.centerY,
                            label = uiMatch.matchedLabel
                        )
                    ),
                    thought = "L1 open on-screen UI target '${uiMatch.matchedLabel}' (score=${"%.2f".format(uiMatch.score)})",
                    spokenReply = reply,
                    startNs = startNs
                )
            }
            return null
        }

        // 7. Ordinal tap ("点第一个", "tap first")
        grammar.parseOrdinalTap(trimmed)?.let { intent ->
            val match = uiTargetMatcher.findOrdinalTarget(intent.ordinalOneBased, intent.itemHint, externalSnapshot)
                ?: return null
            val reply = if (intent.isZh) {
                "已点击第${intent.ordinalOneBased}项"
            } else {
                "Tapped item #${intent.ordinalOneBased}"
            }
            return buildResult(
                actions = listOf(
                    AgentAction.Tap(
                        x = match.node.bounds.centerX,
                        y = match.node.bounds.centerY,
                        label = match.matchedLabel
                    )
                ),
                thought = "L1 ordinal tap #${intent.ordinalOneBased} -> '${match.matchedLabel}'",
                spokenReply = reply,
                startNs = startNs
            )
        }

        // 8. Direct named UI tap ("点击发送", "tap Settings")
        grammar.parseTapTarget(trimmed)?.let { intent ->
            val match = uiTargetMatcher.findBestMatch(intent.targetQuery, externalSnapshot) ?: return null
            val reply = if (intent.isZh) "已点击${match.matchedLabel}" else "Tapped ${match.matchedLabel}"
            return buildResult(
                actions = listOf(
                    AgentAction.Tap(
                        x = match.node.bounds.centerX,
                        y = match.node.bounds.centerY,
                        label = match.matchedLabel
                    )
                ),
                thought = "L1 direct tap '${match.matchedLabel}' (score=${"%.2f".format(match.score)})",
                spokenReply = reply,
                startNs = startNs
            )
        }

        // 9. Direct text input / in-place search (only when an editable field is visibly present on an external screen)
        grammar.parseInputText(trimmed)?.let { intent ->
            val editNode = uiTargetMatcher.findEditableTarget(externalSnapshot, preferSearch = intent.submit)
                ?: return null
            val reply = when {
                intent.submit && intent.isZh -> "正在搜索 ${intent.text}"
                intent.submit -> "Searching ${intent.text}"
                intent.isZh -> "已输入 ${intent.text}"
                else -> "Typed ${intent.text}"
            }
            return buildResult(
                actions = listOf(
                    AgentAction.InputText(
                        text = intent.text,
                        submit = intent.submit,
                        targetNodeIndex = editNode.index
                    )
                ),
                thought = "L1 direct text input (submit=${intent.submit}) into node #${editNode.index}",
                spokenReply = reply,
                startNs = startNs
            )
        }

        return null
    }

    private fun buildScrollAction(
        direction: ScrollDirection,
        width: Int,
        height: Int,
        isZh: Boolean
    ): Pair<AgentAction.Swipe, String> {
        val midX = width / 2
        val midY = height / 2
        return when (direction) {
            ScrollDirection.DOWN -> AgentAction.Swipe(
                startX = midX,
                startY = (height * 0.76f).toInt(),
                endX = midX,
                endY = (height * 0.26f).toInt(),
                durationMs = 300L,
                label = if (isZh) "往下滑" else "Scroll down"
            ) to (if (isZh) "已往下滑" else "Scrolled down")

            ScrollDirection.UP -> AgentAction.Swipe(
                startX = midX,
                startY = (height * 0.26f).toInt(),
                endX = midX,
                endY = (height * 0.76f).toInt(),
                durationMs = 300L,
                label = if (isZh) "往上滑" else "Scroll up"
            ) to (if (isZh) "已往上滑" else "Scrolled up")

            ScrollDirection.LEFT -> AgentAction.Swipe(
                startX = (width * 0.82f).toInt(),
                startY = midY,
                endX = (width * 0.18f).toInt(),
                endY = midY,
                durationMs = 280L,
                label = if (isZh) "左滑" else "Swipe left"
            ) to (if (isZh) "已向左滑" else "Swiped left")

            ScrollDirection.RIGHT -> AgentAction.Swipe(
                startX = (width * 0.18f).toInt(),
                startY = midY,
                endX = (width * 0.82f).toInt(),
                endY = midY,
                durationMs = 280L,
                label = if (isZh) "右滑" else "Swipe right"
            ) to (if (isZh) "已向右滑" else "Swiped right")
        }
    }

    private fun globalNavReply(type: GlobalActionType, isZh: Boolean): String = when (type) {
        GlobalActionType.BACK -> if (isZh) "已返回" else "Went back"
        GlobalActionType.HOME -> if (isZh) "已回到桌面" else "Returned home"
        GlobalActionType.RECENTS -> if (isZh) "已打开最近任务" else "Opened recent apps"
        GlobalActionType.NOTIFICATIONS -> if (isZh) "已展开通知栏" else "Opened notifications"
        GlobalActionType.QUICK_SETTINGS -> if (isZh) "已展开快捷设置" else "Opened quick settings"
        GlobalActionType.LOCK_SCREEN -> if (isZh) "已锁屏" else "Locked screen"
    }

    private fun buildResult(
        actions: List<AgentAction>,
        thought: String,
        spokenReply: String,
        startNs: Long
    ): PlanResult {
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        return PlanResult(
            actions = actions,
            thought = thought,
            spokenReply = spokenReply,
            routeSource = ROUTE_L1_LOCAL_FAST,
            latencyMs = elapsedMs,
            isComplete = true
        )
    }

    companion object {
        const val ROUTE_L1_LOCAL_FAST = "L1_LOCAL_FAST"
        private const val DEFAULT_WIDTH = 1280
        private const val DEFAULT_HEIGHT = 2788
        private const val MAX_INLINE_UI_OPEN_QUERY_LEN = 6
        private val SELF_PACKAGES = setOf("com.landsoar.mobile", "com.skydive.mobile")
    }
}
