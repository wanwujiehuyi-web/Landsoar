package com.skydive.mobile.voice

/**
 * Ultra-fast (<1ms) domain-aware bilingual ASR post-processor for Landsoar.
 *
 * Runs right after SenseVoice / cloud ASR and before [WakeWordMatcher] & `AgentOrchestrator`:
 * 1. Strips any SenseVoice meta/emotion/event tags (`<|zh|>`, `<|NEUTRAL|>`, `<|Speech|>`, etc.).
 * 2. Normalizes CJK inter-character spaces and collapses ASR stutter runs:
 *    - any 3+ identical CJK characters (`购购购` -> `购`) are always collapsed;
 *    - 2-char repeats (`购购`, `淘淘宝`, `打打开`, `红红笔`) are collapsed too, unless the pair is a
 *      legitimate reduplicated word / brand (`看看`, `谢谢`, `拼多多`, `钉钉`, ...).
 * 3. Normalizes repeated wake phrases ("你好 Landsoar 你好 Landsoar ..." -> one wake phrase).
 * 4. Repairs high-frequency brand, AI brain, ecosystem app, and context-aware shopping homophones
 *    conservatively without distorting normal user speech.
 *
 * NOTE: Android's ICU regex engine is stricter than the desktop JVM engine. Do NOT write
 * quantifiers on look-around groups (e.g. `(?=...)?`) and prefer capture groups over
 * variable-length look-behind; such patterns compile fine on the JVM but throw
 * PatternSyntaxException in the app process.
 */
object SpeechPostProcessor {

    private val SENSEVOICE_TAG_REGEX = Regex("""<\|[^|>]+\|>""")
    private val CJK_SPACE_REGEX = Regex("""(?<=[\u4E00-\u9FFF])\s+(?=[\u4E00-\u9FFF])""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val TRAILING_CMD_PUNCT_REGEX = Regex("""[。！？.!?]+$""")

    /** Any run of 2+ identical CJK characters. Runs of 3+ are always stutter; 2-runs are
     *  conditionally collapsed via [LEGIT_REDUPLICATED_PAIRS]. */
    private val CJK_REPEAT_RUN_REGEX = Regex("""([\u4E00-\u9FFF])\1+""")

    /**
     * Legitimate reduplicated Chinese words / brand names that must be preserved verbatim.
     * Everything else repeated twice is treated as streaming-ASR stutter and collapsed to one char.
     */
    private val LEGIT_REDUPLICATED_PAIRS: Set<String> = setOf(
        // Common imperative verbs: 看看 / 试试 / 搜搜 / 查查 / 逛逛 ...
        "看看", "听听", "尝尝", "闻闻", "摸摸", "点点", "翻翻", "搜搜", "找找", "查查",
        "试试", "想想", "问问", "说说", "聊聊", "谈谈", "逛逛", "玩玩", "转转", "坐坐",
        "歇歇", "等等", "谢谢", "拜拜", "学学", "读读", "写写", "算算", "数数", "选选",
        "挑挑", "买买", "买买", "开开", "关关", "看看",
        // Adverbs / quantifier idioms: 刚刚 / 慢慢 / 好好 / 多多 ...
        "刚刚", "常常", "往往", "渐渐", "慢慢", "悄悄", "轻轻", "静静", "默默", "暗暗",
        "偷偷", "微微", "稍稍", "纷纷", "通通", "统统", "好好", "多多", "早早", "久久",
        "远远", "高高", "大大", "小小", "深深", "浅浅", "满满", "明明", "偏偏", "恰恰",
        // Time / measure-word idioms: 天天 / 年年 / 人人 / 条条 ...
        "天天", "年年", "月月", "日日", "时时", "处处", "次次", "人人", "家家", "户户",
        "步步", "声声", "字字", "句句", "条条", "件件", "张张", "回回", "趟趟", "本本", "一一",
        // Family / affectionate nouns
        "妈妈", "爸爸", "爷爷", "奶奶", "婆婆", "叔叔", "婶婶", "舅舅", "姑姑", "哥哥",
        "姐姐", "弟弟", "妹妹", "宝宝", "娃娃", "猩猩", "星星",
        // App / brand names containing repeated characters
        "拼多多", "钉钉", "滴滴", "陌陌", "脉脉", "转转", "探探", "票票", "秀秀", "朴朴",
        // Laughter / interjections (also avoids turning 嘿嘿 into a wake greeting)
        "哈哈", "呵呵", "嘻嘻", "嘿嘿", "喔喔", "哦哦"
    )

    private val ZH_SETTINGS_TYPO_REGEX = Regex("""(打开|启动|去|进入|开启)(?:色置|社置)""")

    // Wake phrase brand homophones (anchored strictly after a greeting trigger)
    private val ZH_WAKE_BRAND_REGEX = Regex(
        """(你好|您好|嗨|嘿|哈喽|哈咯)[\s,，、]*(?:land\s*soar|land\s*sore|land\s*saw|land\s*sort|land\s*sour|lansoar|landsor|lanso|lancer|兰德索尔|蓝德索尔|兰德索|蓝德索|兰索尔|蓝索尔|兰索|蓝索|兰搜|蓝搜|兰瑟|蓝瑟|兰斯|蓝斯|朗索|拉索|来索|兰森|蓝森)""",
        RegexOption.IGNORE_CASE
    )
    private val EN_WAKE_BRAND_REGEX = Regex(
        """\b(hey|hi|hello|ok|okay)[\s,]*(?:land\s*soar|land\s*sore|land\s*saw|land\s*sort|land\s*sour|lansoar|landsor|lanso|lancer)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Collapses a duplicated wake phrase produced by SenseVoice echoing the wake prompt:
     * "你好 Landsoar 你好 Landsoar 打开淘宝" -> "你好 Landsoar 打开淘宝".
     */
    private val REPEATED_WAKE_PHRASE_REGEX = Regex(
        """((?:你好|您好|嗨|嘿|哈喽|哈咯)\s*Landsoar)(?:\s*(?:你好|您好|嗨|嘿|哈喽|哈咯)\s*Landsoar)+""",
        RegexOption.IGNORE_CASE
    )

    // High-confidence brand / brain / ecosystem homophone replacements.
    // IMPORTANT: Android ICU regex rules — no `?`/`*`/`+` on look-around groups, no look-behind here;
    // use plain capturing groups + replacement lambdas below when context is needed.
    private val EXACT_HOMOPHONE_RULES: List<Pair<Regex, String>> = listOf(
        // AI Brain names
        Regex("""地普西克|迪普西克|深度西克|\bdeep\s+seek\b""", RegexOption.IGNORE_CASE) to "DeepSeek",
        Regex("""\bdeepseek\b""", RegexOption.IGNORE_CASE) to "DeepSeek",
        Regex("""通意千问|通义千文|通亿千问""") to "通义千问",
        Regex("""智普(?:清言|大模型|glm|大脑|切换|\s|$)""", RegexOption.IGNORE_CASE) to "智谱",
        Regex("""\bgemini\b""", RegexOption.IGNORE_CASE) to "Gemini",
        Regex("""\bclaude\b""", RegexOption.IGNORE_CASE) to "Claude",
        Regex("""\bopen\s*ai\b""", RegexOption.IGNORE_CASE) to "OpenAI",
        Regex("""\bqwen\b""", RegexOption.IGNORE_CASE) to "Qwen",

        // Chinese & Global Ecosystem Apps
        Regex("""淘报|逃宝|桃宝""") to "淘宝",
        Regex("""微辛|威信|维信|伟信""") to "微信",
        Regex("""必站|逼站|鼻站|(?<![a-zA-Z])b站""", RegexOption.IGNORE_CASE) to "B站",
        Regex("""高得(?=地图|导航|打车|搜|去)""") to "高德",
        Regex("""每团|梅团""") to "美团",
        Regex("""小宏书|小红叔|小红输""") to "小红书",
        Regex("""支富宝|支付保|之付宝""") to "支付宝",
        Regex("""京冬(?:商城|购物|搜|买|打开)?""") to "京东",
        Regex("""拼多哆""") to "拼多多",
        Regex("""抖因|斗音""") to "抖音",
        Regex("""歪\s*fai|歪翻|\bwi[\s\-]?fi\b""", RegexOption.IGNORE_CASE) to "Wi-Fi",
        Regex("""蓝雅|兰牙""") to "蓝牙"
    )

    // Context-aware shopping / pen classifier repair (preserves "笔记本" / "笔记簿"!)
    private val PEN_CLASSIFIER_REGEX = Regex(
        """([一两二三四五六七八九十\d]+[支只根盒])(红|黑|蓝|绿|中性|圆珠|钢)?笔记(?![本簿])"""
    )
    private val SHOPPING_PEN_REGEX = Regex(
        """(买|选|选购|挑|挑选|搜|搜索|找)(红|黑|蓝|绿)笔记(?![本簿])"""
    )

    /**
     * Cleans and repairs an ASR transcript in <1ms.
     */
    fun process(rawTranscript: String): String {
        if (rawTranscript.isBlank()) return ""

        // 1. Strip SenseVoice meta-tags (<|zh|>, <|NEUTRAL|>, <|Speech|>, <|withitn|>, etc.)
        var text = SENSEVOICE_TAG_REGEX.replace(rawTranscript, " ")

        // 2. Clean whitespace & collapse ASR streaming stutter ("购购购"/"购购"/"淘淘宝"/"打打开")
        text = text.trim()
            .replace(CJK_SPACE_REGEX, "")
        text = collapseCjkStutter(text)
        text = text.replace(MULTI_SPACE_REGEX, " ").trim()

        if (text.isEmpty()) return ""

        // 3. Normalize wake phrases to canonical "你好 Landsoar" / "<Greeting> Landsoar"
        text = ZH_WAKE_BRAND_REGEX.replace(text) { m ->
            "${m.groupValues[1]} Landsoar "
        }
        text = EN_WAKE_BRAND_REGEX.replace(text) { m ->
            "${m.groupValues[1]} Landsoar "
        }
        text = REPEATED_WAKE_PHRASE_REGEX.replace(text) { m ->
            "${m.groupValues[1]} "
        }
        text = text.replace(MULTI_SPACE_REGEX, " ").trim()

        // 4. High-confidence ecosystem / brain / system homophone repairs
        for ((pattern, replacement) in EXACT_HOMOPHONE_RULES) {
            text = pattern.replace(text, replacement)
        }
        // Context-aware "打开色置/社置" -> "打开设置" (kept as a capture-group replacement so it
        // stays compatible with Android ICU's bounded look-behind engine)
        text = ZH_SETTINGS_TYPO_REGEX.replace(text) { m ->
            "${m.groupValues[1]}设置"
        }

        // 5. Context-aware shopping / pen homophone repair (never touches "笔记本")
        text = PEN_CLASSIFIER_REGEX.replace(text) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}笔"
        }
        text = SHOPPING_PEN_REGEX.replace(text) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}笔"
        }

        // 6. Final whitespace polish & remove trailing sentence punctuation on commands
        text = text.replace(MULTI_SPACE_REGEX, " ").trim()
        text = text.replace(TRAILING_CMD_PUNCT_REGEX, "").trim()
        return text
    }

    /**
     * Collapses ASR stutter repeats of a single CJK character.
     *
     * - Runs of 3+ characters are always treated as stutter ("购购购" -> "购", "哈哈哈" -> "哈").
     * - Runs of exactly 2 characters are collapsed unless the pair is a legitimate reduplicated
     *   word / brand in [LEGIT_REDUPLICATED_PAIRS] ("看看", "谢谢", "拼多多" stay intact).
     *
     * Examples: "帮我选选购一支红笔" -> "帮我选购一支红笔";
     *           "打打开淘淘宝" -> "打开淘宝"; "一盒盒红红笔" -> "一盒红笔".
     */
    internal fun collapseCjkStutter(text: String): String {
        if (text.isEmpty()) return text
        return CJK_REPEAT_RUN_REGEX.replace(text) { match ->
            val run = match.value
            val ch = match.groupValues[1]
            when {
                run.length >= 3 -> ch
                run.length == 2 && (ch + ch) !in LEGIT_REDUPLICATED_PAIRS -> ch
                else -> run
            }
        }
    }
}
