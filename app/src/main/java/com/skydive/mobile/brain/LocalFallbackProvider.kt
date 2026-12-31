package com.skydive.mobile.brain

import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.GlobalActionType
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.UiNode
import com.skydive.mobile.ecosystem.EcosystemRegistry

/**
 * Zero-network local fallback brain for [com.skydive.mobile.core.BrainProviderType.LOCAL_FAST].
 * Attempts expanded bilingual fuzzy UI node matching and ecosystem app launch before politely
 * guiding the user to configure or hot-switch to an LLM Brain for complex multi-step goals.
 */
class LocalFallbackProvider(
    override val profile: BrainProfile,
    private val ecosystemRegistry: EcosystemRegistry? = null
) : BrainProvider {

    override suspend fun planNextStep(
        userCommand: String,
        snapshot: ScreenSnapshot,
        history: List<String>,
        ecosystemHints: String
    ): Result<PlanResult> {
        val startNs = System.nanoTime()
        val isZh = PromptBuilder.isMostlyChinese(userCommand)
        val cleaned = normalizeCommand(userCommand)

        // 1. Check simple global intents missed by strict regex
        val globalAction = matchGlobalShortcut(cleaned)
        if (globalAction != null) {
            val ms = elapsedMs(startNs)
            val reply = if (isZh) "已执行系统操作" else "Done"
            return Result.success(
                PlanResult(
                    actions = listOf(AgentAction.GlobalAction(globalAction)),
                    thought = "Local fallback matched global action $globalAction",
                    spokenReply = reply,
                    routeSource = ROUTE_SOURCE,
                    latencyMs = ms,
                    isComplete = true
                )
            )
        }

        // 2. Expanded fuzzy match against live UI tree nodes (for single-goal commands only)
        if (!looksMultiStep(cleaned) && snapshot.nodes.isNotEmpty()) {
            val bestNode = findBestFuzzyNode(cleaned, snapshot.nodes)
            if (bestNode != null) {
                val label = bestNode.text.ifBlank { bestNode.contentDesc }.ifBlank { cleaned }
                val ms = elapsedMs(startNs)
                val reply = if (isZh) "点击 $label" else "Tapping $label"
                return Result.success(
                    PlanResult(
                        actions = listOf(
                            AgentAction.Tap(
                                x = bestNode.bounds.centerX,
                                y = bestNode.bounds.centerY,
                                label = label
                            )
                        ),
                        thought = "Local fallback fuzzy-matched node #${bestNode.index} ($label)",
                        spokenReply = reply,
                        routeSource = ROUTE_SOURCE,
                        latencyMs = ms,
                        isComplete = true
                    )
                )
            }
        }

        // 3. Direct app launch via EcosystemRegistry if single-intent app name
        if (!looksMultiStep(cleaned) && ecosystemRegistry != null) {
            val strippedTarget = stripActionPrefix(cleaned)
            if (strippedTarget.isNotBlank()) {
                val app = ecosystemRegistry.findApp(strippedTarget)
                if (app != null) {
                    val name = if (isZh) app.nameZh else app.nameEn
                    val ms = elapsedMs(startNs)
                    val reply = if (isZh) "正在打开$name" else "Opening $name"
                    return Result.success(
                        PlanResult(
                            actions = listOf(AgentAction.LaunchApp(app.packageName, name)),
                            thought = "Local fallback matched ecosystem app ${app.packageName}",
                            spokenReply = reply,
                            routeSource = ROUTE_SOURCE,
                            latencyMs = ms,
                            isComplete = true
                        )
                    )
                }
            }
        }

        // 4. Complex / semantic instruction -> politely instruct user to switch or configure an LLM Brain
        val ms = elapsedMs(startNs)
        val guidance = if (isZh) {
            "Landsoar 当前为本地毫秒级引擎，该复杂任务需要云端或局域网大模型。请在首页或「大脑」页配置 API Key，或直接说「切换大脑到 DeepSeek / Gemini / Qwen」。"
        } else {
            "Landsoar Local Instant mode handles quick commands only. For multi-step reasoning, paste an API key on Home or in the Brains tab, or say 'switch brain to Gemini / DeepSeek / OpenAI'."
        }

        return Result.success(
            PlanResult(
                actions = emptyList(),
                thought = "Command requires multi-step or semantic LLM planning beyond local L1 heuristics",
                spokenReply = guidance,
                routeSource = ROUTE_SOURCE,
                latencyMs = ms,
                isComplete = true
            )
        )
    }

    override suspend fun testConnection(): Result<Long> = Result.success(1L)

    private fun matchGlobalShortcut(cleaned: String): GlobalActionType? = when {
        cleaned == "锁屏" || cleaned == "锁定屏幕" || cleaned == "lock screen" -> GlobalActionType.LOCK_SCREEN
        cleaned == "控制中心" || cleaned == "快捷开关" || cleaned == "quick settings" -> GlobalActionType.QUICK_SETTINGS
        cleaned == "通知中心" || cleaned == "打开通知" || cleaned == "notifications" -> GlobalActionType.NOTIFICATIONS
        cleaned == "返回桌面" || cleaned == "回到桌面" || cleaned == "home" -> GlobalActionType.HOME
        cleaned == "上一页" || cleaned == "退回" || cleaned == "back" -> GlobalActionType.BACK
        else -> null
    }

    private fun findBestFuzzyNode(cleanedCommand: String, nodes: List<UiNode>): UiNode? {
        val target = stripActionPrefix(cleanedCommand)
        if (target.length < 2) return null

        var bestNode: UiNode? = null
        var bestScore = 0

        for (node in nodes) {
            val candidates = listOf(node.text.trim(), node.contentDesc.trim()).filter { it.isNotEmpty() }
            if (candidates.isEmpty()) continue

            for (rawText in candidates) {
                val lowerText = rawText.lowercase()
                var score = when {
                    lowerText == target -> 100
                    lowerText.contains(target) && target.length >= 2 -> 75
                    target.contains(lowerText) && lowerText.length >= 2 -> 60
                    else -> 0
                }
                if (score > 0) {
                    if (node.clickable) score += 20
                    if (node.editable) score += 5
                    if (score > bestScore) {
                        bestScore = score
                        bestNode = node
                    }
                }
            }
        }

        return if (bestScore >= 75) bestNode else null
    }

    private fun normalizeCommand(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(Regex("[，。！？、,.!?\"'“”‘’]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun stripActionPrefix(cleaned: String): String {
        val prefixes = listOf(
            "请帮我点击", "帮我点击", "请点击", "点一下", "点击", "按下", "选择",
            "请帮我打开", "帮我打开", "请打开", "打开", "进入", "启动",
            "please tap ", "please click ", "tap on ", "click on ", "tap ", "click ", "press ",
            "please open ", "open ", "launch ", "start "
        )
        var result = cleaned
        for (p in prefixes) {
            if (result.startsWith(p)) {
                result = result.removePrefix(p).trim()
                break
            }
        }
        return result.removeSuffix("按钮").removeSuffix("一下").trim()
    }

    private fun looksMultiStep(cleaned: String): Boolean {
        val markers = listOf("然后", "并且", "再", "并", "帮我买", "点一杯", "发消息给", " and then ", " then ", " and ")
        return markers.any { cleaned.contains(it) }
    }

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

    companion object {
        private const val ROUTE_SOURCE = "LOCAL_FALLBACK"
    }
}
