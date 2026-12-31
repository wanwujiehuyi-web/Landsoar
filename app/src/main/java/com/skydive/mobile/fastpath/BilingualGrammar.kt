package com.skydive.mobile.fastpath

import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.GlobalActionType
import java.util.Locale

enum class ScrollDirection {
    DOWN,
    UP,
    LEFT,
    RIGHT
}

sealed class ParsedIntent {
    data class SwitchBrain(
        val providerType: BrainProviderType,
        val modelId: String? = null,
        val displayNameZh: String,
        val displayNameEn: String,
        val isZh: Boolean
    ) : ParsedIntent()

    data class GlobalNav(
        val type: GlobalActionType,
        val isZh: Boolean
    ) : ParsedIntent()

    data class Scroll(
        val direction: ScrollDirection,
        val isZh: Boolean
    ) : ParsedIntent()

    data class DismissPopup(
        val isZh: Boolean
    ) : ParsedIntent()

    data class LaunchApp(
        val appQuery: String,
        val isZh: Boolean
    ) : ParsedIntent()

    data class TapOrdinal(
        val ordinalOneBased: Int,
        val itemHint: String,
        val isZh: Boolean
    ) : ParsedIntent()

    data class TapTarget(
        val targetQuery: String,
        val isZh: Boolean
    ) : ParsedIntent()

    data class InputText(
        val text: String,
        val submit: Boolean,
        val isZh: Boolean
    ) : ParsedIntent()
}

/**
 * High-speed compiled bilingual (Chinese, English, and ZH/EN code-switched) grammar rules
 * for L1 local millisecond command resolution.
 *
 * Strictly rejects compound / multi-step instructions via [isCompoundCommand] so complex goals
 * escalate cleanly to the LLM Brain without premature truncation.
 */
class BilingualGrammar {

    fun parseBrainSwitch(rawCommand: String): ParsedIntent.SwitchBrain? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val isZh = containsCjk(command)

        val candidate = ZH_BRAIN_SWITCH_1.matchEntire(command)?.groupValues?.get(1)?.trim()
            ?: ZH_BRAIN_SWITCH_2.matchEntire(command)?.groupValues?.get(1)?.trim()
            ?: EN_BRAIN_SWITCH_1.matchEntire(command)?.groupValues?.get(1)?.trim()
            ?: EN_BRAIN_SWITCH_2.matchEntire(command)?.groupValues?.get(1)?.trim()
            ?: return null

        if (candidate.isEmpty()) return null
        return resolveBrainCandidate(candidate, isZh)
    }

    fun parseGlobalNav(rawCommand: String): ParsedIntent.GlobalNav? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val lower = command.lowercase(Locale.ROOT)
        val isZh = containsCjk(command)

        return when {
            GLOBAL_BACK_REGEX.matches(lower) -> ParsedIntent.GlobalNav(GlobalActionType.BACK, isZh)
            GLOBAL_HOME_REGEX.matches(lower) -> ParsedIntent.GlobalNav(GlobalActionType.HOME, isZh)
            GLOBAL_RECENTS_REGEX.matches(lower) -> ParsedIntent.GlobalNav(GlobalActionType.RECENTS, isZh)
            GLOBAL_NOTIFICATIONS_REGEX.matches(lower) -> ParsedIntent.GlobalNav(GlobalActionType.NOTIFICATIONS, isZh)
            GLOBAL_QUICK_SETTINGS_REGEX.matches(lower) -> ParsedIntent.GlobalNav(GlobalActionType.QUICK_SETTINGS, isZh)
            GLOBAL_LOCK_REGEX.matches(lower) -> ParsedIntent.GlobalNav(GlobalActionType.LOCK_SCREEN, isZh)
            else -> null
        }
    }

    fun parseScroll(rawCommand: String): ParsedIntent.Scroll? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val lower = command.lowercase(Locale.ROOT)
        val isZh = containsCjk(command)

        return when {
            SCROLL_DOWN_REGEX.matches(lower) -> ParsedIntent.Scroll(ScrollDirection.DOWN, isZh)
            SCROLL_UP_REGEX.matches(lower) -> ParsedIntent.Scroll(ScrollDirection.UP, isZh)
            SWIPE_LEFT_REGEX.matches(lower) -> ParsedIntent.Scroll(ScrollDirection.LEFT, isZh)
            SWIPE_RIGHT_REGEX.matches(lower) -> ParsedIntent.Scroll(ScrollDirection.RIGHT, isZh)
            else -> null
        }
    }

    fun parseDismissPopup(rawCommand: String): ParsedIntent.DismissPopup? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val lower = command.lowercase(Locale.ROOT)
        if (!DISMISS_POPUP_REGEX.matches(lower)) return null
        return ParsedIntent.DismissPopup(isZh = containsCjk(command))
    }

    fun parseLaunchApp(rawCommand: String): ParsedIntent.LaunchApp? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val isZh = containsCjk(command)

        ZH_LAUNCH_REGEX.matchEntire(command)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target.isNotEmpty() && !looksLikeUrl(target)) {
                return ParsedIntent.LaunchApp(target, isZh = true)
            }
        }
        EN_LAUNCH_REGEX.matchEntire(command)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target.isNotEmpty() && !looksLikeUrl(target)) {
                return ParsedIntent.LaunchApp(target, isZh = isZh)
            }
        }
        return null
    }

    fun parseOrdinalTap(rawCommand: String): ParsedIntent.TapOrdinal? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val isZh = containsCjk(command)

        ZH_ORDINAL_TAP_REGEX.matchEntire(command)?.let { match ->
            val numToken = match.groupValues[1]
            val hint = match.groupValues[2].trim()
            val ordinal = parseChineseOrdinal(numToken) ?: return null
            return ParsedIntent.TapOrdinal(ordinal, hint, isZh = true)
        }

        EN_ORDINAL_TAP_REGEX.matchEntire(command)?.let { match ->
            val numToken = match.groupValues[1].lowercase(Locale.ROOT)
            val hint = match.groupValues[2].trim()
            val ordinal = parseEnglishOrdinal(numToken) ?: return null
            return ParsedIntent.TapOrdinal(ordinal, hint, isZh = isZh)
        }

        return null
    }

    fun parseTapTarget(rawCommand: String): ParsedIntent.TapTarget? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val isZh = containsCjk(command)

        ZH_TAP_REGEX.matchEntire(command)?.let { match ->
            val target = stripQuotes(match.groupValues[1].trim())
            if (target.isNotEmpty()) {
                return ParsedIntent.TapTarget(target, isZh = true)
            }
        }
        EN_TAP_REGEX.matchEntire(command)?.let { match ->
            val target = stripQuotes(match.groupValues[1].trim())
            if (target.isNotEmpty()) {
                return ParsedIntent.TapTarget(target, isZh = isZh)
            }
        }
        return null
    }

    fun parseInputText(rawCommand: String): ParsedIntent.InputText? {
        val command = cleanCommand(rawCommand)
        if (command.isEmpty()) return null
        val isZh = containsCjk(command)

        ZH_INPUT_REGEX.matchEntire(command)?.let { match ->
            val content = stripQuotes(match.groupValues[1].trim())
            if (content.isNotEmpty()) {
                return ParsedIntent.InputText(text = content, submit = false, isZh = true)
            }
        }
        EN_INPUT_REGEX.matchEntire(command)?.let { match ->
            val content = stripQuotes(match.groupValues[1].trim())
            if (content.isNotEmpty()) {
                return ParsedIntent.InputText(text = content, submit = false, isZh = isZh)
            }
        }
        ZH_SEARCH_IN_PLACE_REGEX.matchEntire(command)?.let { match ->
            val content = stripQuotes(match.groupValues[1].trim())
            if (content.isNotEmpty()) {
                return ParsedIntent.InputText(text = content, submit = true, isZh = true)
            }
        }
        EN_SEARCH_IN_PLACE_REGEX.matchEntire(command)?.let { match ->
            val content = stripQuotes(match.groupValues[1].trim())
            if (content.isNotEmpty()) {
                return ParsedIntent.InputText(text = content, submit = true, isZh = isZh)
            }
        }
        return null
    }

    private fun resolveBrainCandidate(candidate: String, isZh: Boolean): ParsedIntent.SwitchBrain? {
        val normalized = candidate.lowercase(Locale.ROOT).trim()
        // Optional trailing explicit model ID (e.g., "gemini gemini-2.5-pro" or "openai gpt-4o")
        val tokens = normalized.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val explicitModel = if (tokens.size >= 2 && looksLikeModelId(tokens.last())) tokens.last() else null

        for (rule in BRAIN_RULES) {
            if (rule.pattern.containsMatchIn(normalized)) {
                return ParsedIntent.SwitchBrain(
                    providerType = rule.type,
                    modelId = explicitModel,
                    displayNameZh = rule.nameZh,
                    displayNameEn = rule.nameEn,
                    isZh = isZh
                )
            }
        }
        return null
    }

    private fun looksLikeModelId(token: String): Boolean {
        if (token.length < 4) return false
        return (token.contains('-') || token.contains('.') || token.contains(':') || token.contains('/')) &&
            token.any { it.isDigit() }
    }

    private fun looksLikeUrl(target: String): Boolean {
        return target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true) ||
            Regex("^[a-zA-Z0-9-]+\\.[a-zA-Z]{2,}(?:/.*)?$").matches(target)
    }

    private fun parseChineseOrdinal(token: String): Int? = when (token) {
        "1", "一" -> 1
        "2", "二", "两" -> 2
        "3", "三" -> 3
        "4", "四" -> 4
        "5", "五" -> 5
        "6", "六" -> 6
        "7", "七" -> 7
        "8", "八" -> 8
        "9", "九" -> 9
        "10", "十" -> 10
        else -> token.toIntOrNull()
    }

    private fun parseEnglishOrdinal(token: String): Int? = when (token) {
        "first", "1st" -> 1
        "second", "2nd" -> 2
        "third", "3rd" -> 3
        "fourth", "4th" -> 4
        "fifth", "5th" -> 5
        "sixth", "6th" -> 6
        "seventh", "7th" -> 7
        "eighth", "8th" -> 8
        "ninth", "9th" -> 9
        "tenth", "10th" -> 10
        else -> null
    }

    private fun stripQuotes(text: String): String {
        return text.trim().trim('"', '\'', '“', '”', '‘', '’', '「', '」', '【', '】')
    }

    private data class BrainRule(
        val type: BrainProviderType,
        val pattern: Regex,
        val nameZh: String,
        val nameEn: String
    )

    companion object {
        fun cleanCommand(raw: String): String {
            return raw.trim()
                .replace(Regex("\\s+"), " ")
                .trimEnd('。', '！', '!', '?', '？', '.', ',', '，')
                .trim()
        }

        fun containsCjk(text: String): Boolean = text.any { it in '\u4E00'..'\u9FFF' }

        /**
         * Returns true when a command clearly specifies multiple sequential steps or a complex
         * goal that cannot be fully satisfied by a single L1 action.
         */
        fun isCompoundCommand(rawCommand: String): Boolean {
            val command = cleanCommand(rawCommand)
            if (command.isEmpty()) return false
            val lower = command.lowercase(Locale.ROOT)

            // 1. Explicit sequencing / chaining connectors (ZH & EN)
            if (ZH_SEQUENCE_CONNECTORS.containsMatchIn(command)) return true
            if (EN_SEQUENCE_CONNECTORS.containsMatchIn(lower)) return true

            // 2. Comma/semicolon separated multi-clause actions
            val clauses = command.split(Regex("[，,;；]")).map { it.trim() }.filter { it.isNotEmpty() }
            if (clauses.size >= 2) {
                val actionClauseCount = clauses.count { ACTION_CLAUSE_VERB.containsMatchIn(it.lowercase(Locale.ROOT)) }
                if (actionClauseCount >= 2) return true
            }

            // 3. Multi-step domain workflows (ordering food/coffee, sending chat messages, booking, buying)
            if (ZH_MULTI_STEP_WORKFLOW.containsMatchIn(command)) return true
            if (EN_MULTI_STEP_WORKFLOW.containsMatchIn(lower)) return true

            // 4. App launch + additional non-search verb (e.g. "打开微信查看未读消息", "open Gmail and read latest email")
            if (ZH_APP_PLUS_COMPLEX_VERB.containsMatchIn(command)) return true

            return false
        }

        private val ZH_SEQUENCE_CONNECTORS = Regex(
            "(?:然后|接着|之后|随后|并且|顺便|先.+再|再去|再点|再搜|再发|再看|再打开|再选|再输入|并(?:点击|点开|点|播放|打开|发送|发|买|下单|搜索|搜|选|选择|输入|查看|看|关闭|关|删除|删|收藏|点赞|关注|加入))"
        )

        private val EN_SEQUENCE_CONNECTORS = Regex(
            "(?:\\band\\s+then\\b|\\bthen\\b|\\bafter\\s+that\\b|\\band\\s+(?:play|click|tap|press|open|buy|order|send|select|type|input|scroll|watch|add|message|reply|call|check|read|delete|book|share|download|follow|like|subscribe)\\b)"
        )

        private val ACTION_CLAUSE_VERB = Regex(
            "(?:打开|点击|点|搜索|搜|输入|播放|发送|发|买|下单|返回|滑|翻|切换|查看|选择|删除|关闭|open|tap|click|search|type|play|send|buy|order|scroll|swipe|switch|delete|close|go\\s+back|go\\s+home)"
        )

        private val ZH_MULTI_STEP_WORKFLOW = Regex(
            "(?:.{2,}帮我|选购|挑选|点一杯|点一份|点个外卖|点外卖|买一|买个|买只|买支|买件|买本|挑一|挑个|选一|选个|找一|找个|查一|看一下|看一看|帮我买|帮我订|帮我选|帮我挑|帮我找|帮我查|帮我看|订一张|订一个|订酒店|订机票|订火车票|发微信给|发消息给|发短信给|发给|给.{1,12}发(?:消息|微信|短信|红包|语音|信息)|回复.{1,12}说|叫一辆|打车去|叫车去|加入购物车|点赞并|收藏并)"
        )

        private val EN_MULTI_STEP_WORKFLOW = Regex(
            "(?:\\border\\s+(?:a|an|some)\\b|\\bbuy\\s+(?:a|an|the|me)\\b|\\bshop\\s+for\\b|\\bpick\\s+(?:a|an|out)\\b|\\bbook\\s+(?:a|an)\\b|\\bsend\\s+(?:a\\s+)?(?:message|text|email|photo|money)\\s+to\\b|\\bmessage\\s+.+\\s+(?:on|in)\\b|\\breply\\s+to\\b|\\badd\\s+.+\\s+to\\s+cart\\b|\\bhelp\\s+me\\b)"
        )

        private val ZH_APP_PLUS_COMPLEX_VERB = Regex(
            "^(?:请|帮我)?(?:去|先)?(?:打开|去|进|用).{1,12}(?:选购|挑选|购买|帮我|发消息|发朋友圈|看视频|刷视频|播放|听歌|买东西|买|点餐|点单|下单|订票|打车|看评论|发微博|发笔记|回消息|查天气|查快递|看热搜|看账单|转钱|发红包|发送|发给|看一下|挑|选)"
        )

        private val ZH_BRAIN_SWITCH_1 = Regex(
            "^(?:请|帮我|麻烦)?(?:切换|切|换成|换到|改用|换用)(?:一下)?(?:大脑|模型|ai|引擎|助手)?(?:到|为|成)?\\s*(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val ZH_BRAIN_SWITCH_2 = Regex(
            "^(?:请|帮我)?(?:把)?(?:大脑|模型|ai|引擎)(?:切换|切|换|改)(?:到|为|成)\\s*(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val EN_BRAIN_SWITCH_1 = Regex(
            "^(?:please\\s+)?(?:switch|change|set|use)\\s+(?:the\\s+)?(?:brain|model|llm|provider|engine)\\s+(?:to\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val EN_BRAIN_SWITCH_2 = Regex(
            "^(?:please\\s+)?switch\\s+to\\s+((?:local(?:\\s+fast)?|offline|gemini|openai|gpt(?:-[a-z0-9.]+)?|claude|anthropic|deepseek|qwen|tongyi|zhipu|glm|autoglm|doubao|ui-?tars|openrouter|custom|ollama).*)$",
            RegexOption.IGNORE_CASE
        )

        private val BRAIN_RULES = listOf(
            BrainRule(BrainProviderType.LOCAL_FAST, Regex("(?:本地|离线|极速|local|offline|\\bl1\\b)"), "本地毫秒级引擎", "Local Instant L1"),
            BrainRule(BrainProviderType.GEMINI, Regex("(?:gemini|谷歌|google)"), "Google Gemini", "Google Gemini"),
            BrainRule(BrainProviderType.DEEPSEEK, Regex("(?:deepseek|深度求索|\\bds\\b)"), "深度求索 DeepSeek", "DeepSeek"),
            BrainRule(BrainProviderType.ANTHROPIC, Regex("(?:claude|anthropic|克劳德)"), "Anthropic Claude", "Anthropic Claude"),
            BrainRule(BrainProviderType.OPENAI, Regex("(?:openai|chatgpt|\\bgpt\\b|gpt-)"), "OpenAI GPT", "OpenAI GPT"),
            BrainRule(BrainProviderType.QWEN, Regex("(?:qwen|通义|千问|阿里|alibaba)"), "通义千问 Qwen", "Alibaba Qwen"),
            BrainRule(BrainProviderType.ZHIPU_GLM, Regex("(?:智谱|glm|zhipu|autoglm|清言)"), "智谱 GLM", "Zhipu GLM"),
            BrainRule(BrainProviderType.DOUBAO_UITARS, Regex("(?:豆包|doubao|ui-?tars|火山|字节)"), "豆包 / UI-TARS", "Doubao / UI-TARS"),
            BrainRule(BrainProviderType.OPENROUTER, Regex("(?:open\\s*router)"), "OpenRouter", "OpenRouter"),
            BrainRule(BrainProviderType.CUSTOM_OPENAI, Regex("(?:自定义|custom|ollama|局域网|自建)"), "自定义 / Ollama", "Custom / Ollama")
        )

        private val GLOBAL_BACK_REGEX = Regex(
            "^(?:请|帮我)?(?:返回|后退|退回|回退|退一步|上一页|返回上一页|回到上一页|go\\s+back|back|navigate\\s+back|previous\\s+page)$"
        )
        private val GLOBAL_HOME_REGEX = Regex(
            "^(?:请|帮我)?(?:回桌面|返回桌面|回到桌面|去桌面|桌面|回主页|返回主页|主页|回首页|返回首页|go\\s+home|go\\s+to\\s+home|back\\s+to\\s+home|home\\s+screen|home)$"
        )
        private val GLOBAL_RECENTS_REGEX = Regex(
            "^(?:请|帮我)?(?:打开|查看|进入)?(?:最近任务|多任务|任务管理|后台|最近应用|切换应用|recents|recent\\s+apps|app\\s+switcher|multitask|overview)$"
        )
        private val GLOBAL_NOTIFICATIONS_REGEX = Regex(
            "^(?:请|帮我)?(?:下拉|打开|查看|拉下|展开)?(?:通知栏|通知|消息通知|notifications|open\\s+notifications|show\\s+notifications|pull\\s+down\\s+notifications|notification\\s+shade)$"
        )
        private val GLOBAL_QUICK_SETTINGS_REGEX = Regex(
            "^(?:请|帮我)?(?:下拉|打开|展开)?(?:快捷设置|控制中心|快捷面板|quick\\s+settings|control\\s+center|open\\s+quick\\s+settings)$"
        )
        private val GLOBAL_LOCK_REGEX = Regex(
            "^(?:请|帮我)?(?:锁屏|锁定屏幕|熄屏|关屏|lock\\s+screen|lock\\s+phone|lock\\s+the\\s+screen)$"
        )

        private val SCROLL_DOWN_REGEX = Regex(
            "^(?:请|帮我)?(?:往下滑|向下滑|往下翻|向下翻|下滑|下翻|向下滚动|往下滚动|翻到下面|下一页|下翻一页|看下面|scroll\\s+down|page\\s+down|swipe\\s+up|next\\s+page)$"
        )
        private val SCROLL_UP_REGEX = Regex(
            "^(?:请|帮我)?(?:往上滑|向上滑|往上翻|向上翻|上滑|上翻|向上滚动|往上滚动|翻到上面|上一页内容|上翻一页|看上面|scroll\\s+up|page\\s+up|swipe\\s+down)$"
        )
        private val SWIPE_LEFT_REGEX = Regex(
            "^(?:请|帮我)?(?:左滑|向左滑|往左滑|向左翻|往左翻|swipe\\s+left|scroll\\s+right)$"
        )
        private val SWIPE_RIGHT_REGEX = Regex(
            "^(?:请|帮我)?(?:右滑|向右滑|往右滑|向右翻|往右翻|swipe\\s+right|scroll\\s+left)$"
        )

        private val DISMISS_POPUP_REGEX = Regex(
            "^(?:请|帮我)?(?:跳过广告|跳过开屏|跳过|关闭广告|关掉广告|关闭弹窗|关掉弹窗|取消弹窗|去掉广告|skip\\s+ad|skip\\s+ads|skip|dismiss\\s+ad|dismiss\\s+popup|close\\s+popup|close\\s+ad|dismiss)$"
        )

        private val ZH_LAUNCH_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:打开|启动|开启|进入|切到|切换到|去)(?:一下)?\\s*(.+)$"
        )
        private val EN_LAUNCH_REGEX = Regex(
            "^(?:please\\s+)?(?:open|launch|start|run)\\s+(?:the\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val ZH_ORDINAL_TAP_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:点击|点一下|点开|打开|播放|选择|选|点)?\\s*第([一二两三四五六七八九十1-9]|10)\\s*(?:个|条|项|行|张|首|篇|位)?\\s*(.*)$"
        )
        private val EN_ORDINAL_TAP_REGEX = Regex(
            "^(?:please\\s+)?(?:tap|click|press|open|select|play)\\s+(?:on\\s+)?(?:the\\s+)?(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|1st|2nd|3rd|4th|5th|6th|7th|8th|9th|10th)(?:\\s+(.*))?$",
            RegexOption.IGNORE_CASE
        )

        private val ZH_TAP_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:点击|点一下|点开|点选|按下|按一下|按|选择|点)\\s*(.+)$"
        )
        private val EN_TAP_REGEX = Regex(
            "^(?:please\\s+)?(?:tap|click|press|select|hit)\\s+(?:on\\s+)?(?:the\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        )

        private val ZH_INPUT_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:输入|打字|填入|填一下|写一下|键入)\\s*(.+)$"
        )
        private val EN_INPUT_REGEX = Regex(
            "^(?:please\\s+)?(?:type|input|enter|write)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )
        private val ZH_SEARCH_IN_PLACE_REGEX = Regex(
            "^(?:请|帮我|麻烦)?(?:搜索|搜一下|搜一搜|搜)\\s*(.+)$"
        )
        private val EN_SEARCH_IN_PLACE_REGEX = Regex(
            "^(?:please\\s+)?search\\s+(?:for\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        )
    }
}
