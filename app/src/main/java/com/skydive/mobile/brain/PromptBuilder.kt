package com.skydive.mobile.brain

import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.UiNode

/**
 * Builds concise, structured, token-efficient bilingual (Chinese / English / mixed ZH+EN) prompts
 * injecting screen dimensions, compact UI tree, step history, and Chinese/Global ecosystem hints.
 */
object PromptBuilder {

    private const val MAX_UI_NODES = 80
    private const val MAX_TEXT_LEN = 56
    private const val MAX_HISTORY_LINES = 8
    private const val MAX_ECOSYSTEM_HINTS_CHARS = 900

    fun buildSystemPrompt(supportsVision: Boolean): String = buildString {
        appendLine("You are Landsoar, a fast, accurate bilingual (Chinese / English / mixed ZH+EN) Android phone automation agent.")
        appendLine("You deeply understand both Chinese internet apps (微信, 支付宝, 淘宝, 京东, 拼多多, 美团, 饿了么, 高德地图, B站, 抖音, 小红书, 携程, 12306, 钉钉, 飞书, 网易云音乐) and Global apps (Chrome, YouTube, Gmail, Google Maps, WhatsApp, Telegram, X, Spotify, GitHub, ChatGPT).")
        appendLine()
        appendLine("STRICT OUTPUT FORMAT: Return ONLY a single valid JSON object (no markdown fences, no commentary outside JSON):")
        appendLine("""{"thought":"brief next-step reasoning","spoken_reply":"concise natural reply in the user's language","is_complete":false,"actions":[{"type":"tap|long_press|swipe|input_text|launch_app|global_action|wait|done","x":0,"y":0,"end_x":0,"end_y":0,"node_index":null,"text":"","submit":false,"package_name":"","app_name":"","global_type":"BACK|HOME|RECENTS|NOTIFICATIONS|QUICK_SETTINGS|LOCK_SCREEN","label":""}]}""")
        appendLine()
        appendLine("PURE HUMAN-HAND EXECUTION RULES (SKYFALL PHILOSOPHY):")
        appendLine("1. Language: Match the user's language in spoken_reply (Chinese for Chinese, English for English, natural bilingual for mixed ZH/EN). Keep spoken_reply under 25 words.")
        appendLine("2. Zero Deep Links: NEVER output `open_deep_link` or URI schemes (`taobao://`, `bilibili://`, `alipays://`, etc.) for third-party apps — they trigger OS cross-app jump security popups.")
        appendLine("3. Human App Launch: To open ANY app, output `launch_app` with `package_name` and `app_name` (our HumanHandLauncher presses Home and taps the real desktop icon like a human finger — zero popups!). NEVER re-launch an app that is ALREADY in foreground (`SCREEN: pkg=...`). If `launch_app` returns `HUMAN_HAND_ICON_NOT_FOUND`, you are already on the Home screen — inspect visible desktop folders/icons/search bar and tap or swipe by hand to find and open the app (do NOT call `launch_app` again).")
        appendLine("4. Human In-App Control: Operate 100% like a human finger using `node_index` (preferred) or exact pixel coordinates `x, y` inside `[0..width, 0..height]`:")
        appendLine("   - To search inside an app (e.g. Taobao/JD/Bilibili/Meituan): if the home screen search bar is NOT marked `(E)` editable, first emit a single `tap` on the search bar so the real search input page opens; on the next step when an `(E)` EditText is visible, emit `input_text` with `submit: true` (and if needed, tap the `搜索`/`Search` button on the following step).")
        appendLine("   - Scroll feeds/results naturally with `swipe`, and tap items/buttons directly.")
        if (supportsVision) {
            appendLine("5. Vision + UI Tree: Combine the attached screenshot with UI node indices for WebViews, banners, icons, and product thumbnails.")
        } else {
            appendLine("5. Text/UI-Tree Mode: Carefully read every `[index](flags) t=\"...\" d=\"...\" @(x,y)` node — prefer exact `node_index` on clickable `(C)` and editable `(E)` nodes, and execute one clear UI transition per step when navigating new pages.")
        }
        appendLine("6. Popups, Ads & System Prompts: Dismiss splash ads/modals by tapping `跳过`/`Skip`/`关闭`/`以后再说`/`我知道了`. If an OS prompt (`允许`/`始终允许`/`Allow`) appears on screen, tap `允许`/`Allow` cleanly — NEVER press BACK in a loop.")
        appendLine("7. Completion: As soon as the user's goal is achieved on the current screen (e.g. requested search results or target page is clearly displayed), set `is_complete: true` and emit `{\"type\":\"done\",\"label\":\"concise summary\"}`.")
        appendLine("8. Safety: Never fabricate success. For final payments, transfers, deletions, or order submissions, target the exact button cleanly — local SafetyGate will automatically ask user confirmation.")
        appendLine("9. Loop Avoidance: Check STEP_HISTORY; never repeat the exact same failed action or re-launch the foreground app. Tap a different node, wait briefly for loading, or scroll.")
        append("10. ASR-Aware Intent Recovery: User commands come from live speech recognition (ASR) and may occasionally contain minor Chinese/English homophone slips or colloquial fillers (e.g., `一支红笔记` means `红笔`, `淘报` means `淘宝`, `买/卖` confusion). Infer the user's real-world intent from context and type the clean corrected search query rather than literal ASR typos.")
    }

    fun buildUserPrompt(
        userCommand: String,
        snapshot: ScreenSnapshot,
        history: List<String>,
        ecosystemHints: String,
        screenshotAttached: Boolean = false
    ): String = buildString {
        appendLine("USER_COMMAND: $userCommand")
        appendLine(
            "SCREEN: pkg=${snapshot.packageName.ifBlank { "unknown" }} " +
                "activity=${shortClassName(snapshot.activityName)} " +
                "size=${snapshot.width}x${snapshot.height} " +
                "secure=${snapshot.isSecureScreen} " +
                "screenshot=$screenshotAttached"
        )

        val cleanedHints = sanitizeEcosystemHintsForHumanHand(ecosystemHints)
        if (cleanedHints.isNotEmpty()) {
            appendLine()
            appendLine("ECOSYSTEM_HINTS:")
            appendLine(cleanedHints.take(MAX_ECOSYSTEM_HINTS_CHARS))
        }

        if (history.isNotEmpty()) {
            appendLine()
            appendLine("STEP_HISTORY:")
            history.takeLast(MAX_HISTORY_LINES).forEach { line ->
                appendLine("- $line")
            }
        }

        appendLine()
        appendLine("UI_TREE (${snapshot.nodes.size} total, showing up to $MAX_UI_NODES):")
        val treeText = serializeUiTree(snapshot.nodes, MAX_UI_NODES)
        if (treeText.isBlank()) {
            append("(empty UI tree - use launch_app, wait, global_action, or screenshot coordinates)")
        } else {
            append(treeText)
        }
    }

    /**
     * Strips third-party deep-link URI templates from ecosystem hints so text-only and vision
     * brains never emit cross-app deep links and always use human-hand `launch_app` + UI taps.
     */
    internal fun sanitizeEcosystemHintsForHumanHand(rawHints: String): String {
        if (rawHints.isBlank()) return ""
        return rawHints.lineSequence()
            .filterNot { it.trimStart().startsWith("Deep Links:", ignoreCase = true) }
            .map { line ->
                line.replace(Regex("\\s+deepLinks=[^|\\n]*", RegexOption.IGNORE_CASE), "")
            }
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
    }

    fun serializeUiTree(nodes: List<UiNode>, maxNodes: Int = MAX_UI_NODES): String {
        if (nodes.isEmpty()) return ""

        val selected = if (nodes.size <= maxNodes) {
            nodes
        } else {
            // Prioritize editable & clickable nodes with text/desc, then restore natural index order
            nodes.sortedByDescending { nodePriorityScore(it) }
                .take(maxNodes)
                .sortedBy { it.index }
        }

        return buildString {
            for (node in selected) {
                val flags = buildString {
                    if (node.clickable) append('C')
                    if (node.editable) append('E')
                    if (node.scrollable) append('S')
                }
                val text = sanitizeField(node.text)
                val desc = sanitizeField(node.contentDesc)
                val shortId = shortViewId(node.viewId)
                val shortCls = shortClassName(node.className)

                append('[')
                append(node.index)
                append(']')
                if (flags.isNotEmpty()) {
                    append('(')
                    append(flags)
                    append(')')
                }
                if (text.isNotEmpty()) {
                    append(" t=\"")
                    append(text)
                    append('"')
                }
                if (desc.isNotEmpty() && desc != text) {
                    append(" d=\"")
                    append(desc)
                    append('"')
                }
                if (shortId.isNotEmpty()) {
                    append(" id=")
                    append(shortId)
                }
                if (node.editable && shortCls.isNotEmpty()) {
                    append(" cls=")
                    append(shortCls)
                }
                append(" @(")
                append(node.bounds.centerX)
                append(',')
                append(node.bounds.centerY)
                append(")\n")
            }
        }.trimEnd()
    }

    /**
     * Heuristic detecting whether text is primarily Chinese (or contains meaningful Chinese intent)
     * so system replies & fallbacks match the user's language naturally.
     */
    fun isMostlyChinese(text: String): Boolean {
        if (text.isBlank()) return true
        var cjkCount = 0
        var latinCount = 0
        for (ch in text) {
            when {
                ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' -> cjkCount++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latinCount++
            }
        }
        return when {
            cjkCount == 0 && latinCount == 0 -> true
            cjkCount == 0 -> false
            latinCount == 0 -> true
            else -> cjkCount * 2 >= latinCount
        }
    }

    private fun nodePriorityScore(node: UiNode): Int {
        var score = 0
        if (node.editable) score += 50
        if (node.clickable) score += 30
        if (node.text.isNotBlank()) score += 20
        if (node.contentDesc.isNotBlank()) score += 15
        if (node.scrollable) score += 10
        if (node.viewId.isNotBlank()) score += 5
        return score
    }

    private fun sanitizeField(raw: String): String {
        if (raw.isBlank()) return ""
        val cleaned = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .replace('"', '\'')
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length > MAX_TEXT_LEN) {
            cleaned.take(MAX_TEXT_LEN - 1) + "…"
        } else {
            cleaned
        }
    }

    private fun shortViewId(viewId: String): String {
        if (viewId.isBlank()) return ""
        val idx = viewId.lastIndexOf(":id/")
        return if (idx >= 0) viewId.substring(idx + 4) else viewId.substringAfterLast('/')
    }

    private fun shortClassName(className: String): String {
        if (className.isBlank()) return "unknown"
        return className.substringAfterLast('.')
    }
}
