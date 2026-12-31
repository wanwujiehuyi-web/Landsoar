package com.skydive.mobile.voice

import java.util.Locale

/**
 * Fast, zero-dependency bilingual wake-word matcher for **"你好 Landsoar"** / **"Hey Landsoar"**.
 *
 * Handles:
 * - Exact Chinese + English wake phrases (`你好 Landsoar`, `Hey Landsoar`, `Hi Landsoar`, `Hello Landsoar`, `OK Landsoar`)
 * - Realistic `sherpa-onnx` bilingual Zipformer phonetic transcriptions (Latin & Chinese homophones)
 * - Short Levenshtein fuzzy matching on post-greeting Latin tokens (`landsoar` / `land soar`)
 * - One-shot command chaining (`"你好 Landsoar 打开淘宝帮我选支红笔"` -> `trailingCommand = "打开淘宝帮我选支红笔"`)
 * - Strict anti-false-positive protection (never fires on bare `"你好"`, `"你好吗"`, `"hello world"`, etc.)
 */
object WakeWordMatcher {

    data class WakeMatch(
        val matchedPhrase: String,
        val trailingCommand: String
    )

    private val GREETING_REGEX = Regex(
        """(?:^|[\s,，.。!！?？、:：;；])(你好|您好|嗨|嘿|哈喽|哈咯|hey|hi|hello|okay|ok)(?=$|[\s,，.。!！?？、:：;；\u4E00-\u9FFF]|[a-zA-Z])""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Exact normalized Latin & Chinese phonetic variants that `sherpa-onnx` bilingual Zipformer
     * commonly emits for "Landsoar" after a greeting prefix. Ordered longest-first at match time.
     */
    private val BRAND_PHONETIC_VARIANTS: List<String> = listOf(
        // Multi-word Latin variants
        "land soar", "land sore", "land saw", "land sort", "land sour",
        "land source", "land sure", "land shore", "land store", "land sir",
        "land so", "land sa", "land or", "land all",
        "lan soar", "lan sore", "lan saw", "lan so",
        "len soar", "len sore",
        // Single-word Latin variants
        "landsoar", "landsore", "landsaw", "landsor", "landser", "landsol",
        "landso", "lansoar", "lansor", "lanso", "lancer", "lance", "lensore", "lenser",
        // Chinese phonetic transcriptions (longest first)
        "兰德索尔", "蓝德索尔", "兰德索", "蓝德索", "兰德斯", "蓝德斯",
        "兰索尔", "蓝索尔",
        "兰索", "蓝索", "兰搜", "蓝搜", "兰瑟", "蓝瑟",
        "兰斯", "蓝斯", "兰思", "蓝思", "朗索", "朗斯", "朗瑟",
        "拉索", "来索", "兰森", "蓝森", "兰梭", "蓝梭",
        "岚索", "览索", "烂索", "懒索", "兰萨", "蓝萨",
        "兰说", "蓝说", "兰色", "兰首", "连索", "恋索", "链索"
    ).sortedByDescending { it.length }

    private val LEADING_SEP_REGEX = Regex("""^[\s,，.。!！?？、:：;；\-~]+""")
    private val LATIN_WORD_REGEX = Regex("""^([a-zA-Z]+)(?:[\s\-]+([a-zA-Z]+))?""")

    private const val CANONICAL_BRAND = "landsoar"
    private const val ALT_BRAND = "lansoar"

    /**
     * Attempts to match a wake phrase in [transcript] and extract any trailing one-shot command.
     * Returns `null` if no valid wake phrase is present.
     */
    fun match(transcript: String): WakeMatch? {
        val raw = transcript.trim()
        if (raw.length < 4) return null

        val greetings = GREETING_REGEX.findAll(raw)
        for (gMatch in greetings) {
            val greetingText = gMatch.groupValues[1]
            // Reject greetings buried deep in a long unrelated sentence
            val prefixBeforeGreeting = raw.substring(0, gMatch.range.first).trim()
            if (prefixBeforeGreeting.length > 6) continue

            val afterGreetingStart = gMatch.range.last + 1
            if (afterGreetingStart >= raw.length) continue

            // Skip separators/spaces between greeting and brand
            val remainder = raw.substring(afterGreetingStart)
            val sepLen = LEADING_SEP_REGEX.find(remainder)?.value?.length ?: 0
            val brandStart = afterGreetingStart + sepLen
            if (brandStart >= raw.length) continue

            val afterSep = raw.substring(brandStart)
            val afterSepLower = afterSep.lowercase(Locale.ROOT)

            // 1. Exact phonetic variant match (longest-first)
            val exactEnd = matchExactBrandVariant(afterSep, afterSepLower)
            if (exactEnd != null) {
                val matchedEnd = brandStart + exactEnd
                val matchedPhrase = raw.substring(gMatch.groups[1]!!.range.first, matchedEnd).trim()
                val trailing = cleanTrailingCommand(raw.substring(matchedEnd))
                return WakeMatch(matchedPhrase = matchedPhrase, trailingCommand = trailing)
            }

            // 2. Fuzzy Levenshtein match on 1 or 2 immediate Latin tokens (e.g. "land soer", "landsoer", "landsor")
            val fuzzyEnd = matchFuzzyLatinBrand(afterSep)
            if (fuzzyEnd != null) {
                val matchedEnd = brandStart + fuzzyEnd
                val matchedPhrase = raw.substring(gMatch.groups[1]!!.range.first, matchedEnd).trim()
                val trailing = cleanTrailingCommand(raw.substring(matchedEnd))
                return WakeMatch(matchedPhrase = matchedPhrase, trailingCommand = trailing)
            }

            // Prevent unused warning on greetingText while keeping debugging clarity
            if (greetingText.isEmpty()) continue
        }

        return null
    }

    private fun matchExactBrandVariant(afterSep: String, afterSepLower: String): Int? {
        for (variant in BRAND_PHONETIC_VARIANTS) {
            if (!afterSepLower.startsWith(variant)) continue
            val endIdx = variant.length
            // For ASCII/Latin variants, ensure we didn't cut in the middle of a longer English word
            // (e.g. prevent "lance" matching "lancelot" unless separated or followed by CJK/space/punct)
            val lastChar = variant.last()
            if (lastChar in 'a'..'z' && endIdx < afterSep.length) {
                val nextChar = afterSep[endIdx]
                if (nextChar in 'a'..'z' || nextChar in 'A'..'Z') {
                    continue
                }
            }
            return endIdx
        }
        return null
    }

    private fun matchFuzzyLatinBrand(afterSep: String): Int? {
        val m = LATIN_WORD_REGEX.find(afterSep) ?: return null
        val word1 = m.groupValues[1]
        val word2 = m.groupValues.getOrNull(2).orEmpty()

        // Try 2-word combination first (e.g. "land" + "soer" -> "landsoer"), only if word2 isn't a common command verb
        if (word2.isNotEmpty()) {
            val w2Lower = word2.lowercase(Locale.ROOT)
            val isCommandVerb = w2Lower in COMMON_EN_COMMAND_VERBS
            if (!isCommandVerb) {
                val combined = (word1 + word2).lowercase(Locale.ROOT)
                if (isFuzzyBrandMatch(combined)) {
                    return m.range.last + 1
                }
            }
        }

        // Try 1-word token (e.g. "landsoer", "landsor", "lansoer")
        val single = word1.lowercase(Locale.ROOT)
        if (isFuzzyBrandMatch(single)) {
            return m.groups[1]!!.range.last + 1
        }

        return null
    }

    private fun isFuzzyBrandMatch(token: String): Boolean {
        if (token.length !in 5..11) return false
        if (!token.startsWith("l")) return false
        val distCanonical = levenshtein(token, CANONICAL_BRAND)
        if (distCanonical <= 2) return true
        val distAlt = levenshtein(token, ALT_BRAND)
        return distAlt <= 1
    }

    private fun cleanTrailingCommand(rawTrailing: String): String {
        return rawTrailing.replace(LEADING_SEP_REGEX, "").trim()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private val COMMON_EN_COMMAND_VERBS = setOf(
        "open", "go", "back", "home", "scroll", "swipe", "tap", "click",
        "search", "find", "play", "stop", "cancel", "switch", "send", "close", "turn"
    )
}
