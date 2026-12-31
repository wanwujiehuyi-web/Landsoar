package com.skydive.mobile.fastpath

import com.skydive.mobile.core.RectBounds
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.UiNode
import com.skydive.mobile.ecosystem.EcosystemKnowledge
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class UiMatchResult(
    val node: UiNode,
    val score: Float,
    val matchedLabel: String
)

/**
 * Fast bilingual fuzzy & exact matcher resolving spoken/typed UI targets against live
 * [ScreenSnapshot.nodes], preferring clickable ancestors and filtering invisible/zero-area nodes.
 */
class UiTargetMatcher {

    fun findBestMatch(rawQuery: String, snapshot: ScreenSnapshot?): UiMatchResult? {
        if (snapshot == null || snapshot.nodes.isEmpty()) return null
        val cleanedQuery = stripUiFillers(rawQuery)
        val queryNorm = normalize(cleanedQuery)
        if (queryNorm.isEmpty()) return null

        val expandedQueries = expandBilingualSynonyms(queryNorm)
        val visibleNodes = snapshot.nodes.filter { isValidBounds(it.bounds) }
        if (visibleNodes.isEmpty()) return null

        var bestNode: UiNode? = null
        var bestScore = 0f
        var bestLabel = ""

        for (node in visibleNodes) {
            val labels = buildList {
                if (node.text.isNotBlank()) add(node.text.trim())
                if (node.contentDesc.isNotBlank() && node.contentDesc.trim() != node.text.trim()) {
                    add(node.contentDesc.trim())
                }
            }
            if (labels.isEmpty()) continue

            var nodeBest = 0f
            var nodeBestLabel = labels.first()
            for (label in labels) {
                val labelNorm = normalize(label)
                if (labelNorm.isEmpty()) continue
                for ((idx, q) in expandedQueries.withIndex()) {
                    val rawScore = scorePair(q, labelNorm)
                    // Slight discount for synonym expansion vs direct match
                    val adjusted = if (idx == 0) rawScore else rawScore * 0.94f
                    if (adjusted > nodeBest) {
                        nodeBest = adjusted
                        nodeBestLabel = label
                    }
                }
            }

            if (nodeBest <= 0f) continue

            // Prefer clickable nodes when text scores tie or are very close
            val clickableBoost = if (node.clickable) 0.08f else 0f
            val totalScore = (nodeBest + clickableBoost).coerceAtMost(1.08f)
            if (totalScore > bestScore) {
                bestScore = totalScore
                bestNode = node
                bestLabel = nodeBestLabel
            }
        }

        val matched = bestNode ?: return null
        val finalScore = min(1.0f, bestScore)
        if (finalScore < 0.62f) return null

        // If matched node is not directly clickable, try to find its tightest clickable ancestor
        val tapNode = if (matched.clickable) {
            matched
        } else {
            findSmallestClickableAncestor(matched, visibleNodes, snapshot.width, snapshot.height) ?: matched
        }

        return UiMatchResult(
            node = tapNode,
            score = finalScore,
            matchedLabel = bestLabel.ifBlank { tapNode.text.ifBlank { tapNode.contentDesc } }
        )
    }

    /**
     * Locates splash-ad "跳过 / Skip Ad" or modal dismiss ("我知道了 / 以后再说 / Close") controls.
     */
    fun findPopupDismissTarget(snapshot: ScreenSnapshot?): UiMatchResult? {
        if (snapshot == null || snapshot.nodes.isEmpty()) return null
        val visibleNodes = snapshot.nodes.filter { isValidBounds(it.bounds) }
        if (visibleNodes.isEmpty()) return null

        // 1. Primary splash-ad skip texts (including countdowns like "跳过 3s", "3s 跳过", "Skip 5")
        var bestNode: UiNode? = null
        var bestScore = 0f
        var bestLabel = ""

        for (node in visibleNodes) {
            val candidates = listOf(node.text.trim(), node.contentDesc.trim()).filter { it.isNotEmpty() }
            for (label in candidates) {
                val lower = label.lowercase(Locale.ROOT)
                val score = when {
                    SPLASH_SKIP_COUNTDOWN_REGEX.matches(lower) -> 1.0f
                    EcosystemKnowledge.splashAdSkipTexts.any { label.equals(it, ignoreCase = true) } -> 0.98f
                    EcosystemKnowledge.splashAdSkipTexts.any { label.contains(it, ignoreCase = true) && label.length <= 10 } -> 0.92f
                    EcosystemKnowledge.modalDismissTexts.any { label.equals(it, ignoreCase = true) } -> 0.85f
                    else -> 0f
                }
                val weighted = score + if (node.clickable) 0.05f else 0f
                if (weighted > bestScore) {
                    bestScore = weighted
                    bestNode = node
                    bestLabel = label
                }
            }
        }

        val matched = bestNode ?: return null
        if (bestScore < 0.80f) return null
        val tapNode = if (matched.clickable) {
            matched
        } else {
            findSmallestClickableAncestor(matched, visibleNodes, snapshot.width, snapshot.height) ?: matched
        }
        return UiMatchResult(tapNode, min(1.0f, bestScore), bestLabel)
    }

    /**
     * Resolves ordinal commands such as "点第一个" / "tap first" / "点第二个视频".
     */
    fun findOrdinalTarget(
        ordinalOneBased: Int,
        itemHint: String,
        snapshot: ScreenSnapshot?
    ): UiMatchResult? {
        if (snapshot == null || snapshot.nodes.isEmpty() || ordinalOneBased < 1) return null
        val screenW = snapshot.width.coerceAtLeast(1)
        val screenH = snapshot.height.coerceAtLeast(1)
        val topMargin = (screenH * 0.09f).toInt()
        val bottomMargin = (screenH * 0.90f).toInt()
        val hintNorm = normalize(stripUiFillers(itemHint))

        val candidates = snapshot.nodes.filter { node ->
            if (!isValidBounds(node.bounds)) return@filter false
            val cy = node.bounds.centerY
            val hasLabel = node.text.isNotBlank() || node.contentDesc.isNotBlank()
            val notHugeRoot = node.bounds.height < (screenH * 0.72f)
            val reasonableSize = node.bounds.width >= 40 && node.bounds.height >= 36
            val inMainContent = cy in topMargin..bottomMargin
            val matchesHint = hintNorm.isEmpty() ||
                normalize(node.text).contains(hintNorm) ||
                normalize(node.contentDesc).contains(hintNorm) ||
                isGenericItemWord(hintNorm)

            inMainContent && notHugeRoot && reasonableSize && (node.clickable || hasLabel) && matchesHint
        }

        // Prefer clickable items if enough exist; otherwise use labeled items
        val clickableOnly = candidates.filter { it.clickable }
        val pool = if (clickableOnly.size >= ordinalOneBased) clickableOnly else candidates
        if (pool.size < ordinalOneBased) return null

        // Sort top-to-bottom (row quantized by 48px), then left-to-right, and deduplicate overlapping boxes
        val sorted = pool.sortedWith(compareBy<UiNode>({ it.bounds.top / 48 }, { it.bounds.left }))
        val deduped = ArrayList<UiNode>(sorted.size)
        for (node in sorted) {
            val overlapsExisting = deduped.any { existing ->
                val dx = kotlin.math.abs(existing.bounds.centerX - node.bounds.centerX)
                val dy = kotlin.math.abs(existing.bounds.centerY - node.bounds.centerY)
                dx < 40 && dy < 40
            }
            if (!overlapsExisting) deduped.add(node)
        }

        val chosen = deduped.getOrNull(ordinalOneBased - 1) ?: return null
        val label = chosen.text.ifBlank { chosen.contentDesc }.ifBlank { "#$ordinalOneBased" }
        return UiMatchResult(chosen, 0.85f, label)
    }

    /**
     * Finds the best editable input box currently visible on screen.
     */
    fun findEditableTarget(snapshot: ScreenSnapshot?, preferSearch: Boolean = false): UiNode? {
        if (snapshot == null || snapshot.nodes.isEmpty()) return null
        val editables = snapshot.nodes.filter { node ->
            isValidBounds(node.bounds) &&
                (node.editable || node.className.contains("EditText", ignoreCase = true))
        }
        if (editables.isEmpty()) return null
        if (!preferSearch || editables.size == 1) return editables.first()

        return editables.maxByOrNull { node ->
            val blob = "${node.text} ${node.contentDesc} ${node.viewId}".lowercase(Locale.ROOT)
            var score = 0
            if (blob.contains("search") || blob.contains("搜索") || blob.contains("query") || blob.contains("keyword")) {
                score += 100
            }
            // Top-of-screen search boxes are usually above the fold
            if (node.bounds.centerY < snapshot.height / 2) score += 20
            score
        }
    }

    /**
     * Returns all visible [UiNode]s whose bounding box contains (or closely neighbors) `(x, y)`.
     * Used by [com.skydive.mobile.safety.SafetyGate] to inspect the actual UI control under a coordinate tap.
     */
    fun findNodesAtPoint(x: Int, y: Int, snapshot: ScreenSnapshot?, tolerancePx: Int = 16): List<UiNode> {
        if (snapshot == null || snapshot.nodes.isEmpty()) return emptyList()
        val exactHits = ArrayList<UiNode>()
        val nearHits = ArrayList<UiNode>()

        for (node in snapshot.nodes) {
            val b = node.bounds
            if (!isValidBounds(b)) continue
            if (x in b.left..b.right && y in b.top..b.bottom) {
                exactHits.add(node)
            } else if (x in (b.left - tolerancePx)..(b.right + tolerancePx) &&
                y in (b.top - tolerancePx)..(b.bottom + tolerancePx)
            ) {
                nearHits.add(node)
            }
        }

        // Sort smallest-area first (innermost button/label first)
        val combined = if (exactHits.isNotEmpty()) exactHits else nearHits
        return combined.sortedBy { it.bounds.width.toLong() * it.bounds.height.toLong() }
    }

    private fun findSmallestClickableAncestor(
        child: UiNode,
        allNodes: List<UiNode>,
        screenW: Int,
        screenH: Int
    ): UiNode? {
        val screenArea = screenW.toLong() * screenH.toLong()
        val cb = child.bounds
        return allNodes
            .filter { candidate ->
                candidate.clickable &&
                    candidate.index != child.index &&
                    candidate.bounds.left <= cb.left + 8 &&
                    candidate.bounds.top <= cb.top + 8 &&
                    candidate.bounds.right >= cb.right - 8 &&
                    candidate.bounds.bottom >= cb.bottom - 8 &&
                    (candidate.bounds.width.toLong() * candidate.bounds.height.toLong()) < (screenArea * 0.55).toLong()
            }
            .minByOrNull { it.bounds.width.toLong() * it.bounds.height.toLong() }
    }

    private fun scorePair(queryNorm: String, candidateNorm: String): Float {
        if (queryNorm == candidateNorm) return 1.0f

        // Direct prefix or containment
        if (candidateNorm.startsWith(queryNorm)) {
            val ratio = queryNorm.length.toFloat() / candidateNorm.length.toFloat()
            return 0.80f + 0.16f * ratio
        }
        if (candidateNorm.contains(queryNorm)) {
            val ratio = queryNorm.length.toFloat() / candidateNorm.length.toFloat()
            // Guard against 1-char Latin accidental substring matches
            if (queryNorm.length == 1 && queryNorm[0].code < 128) return 0f
            return 0.68f + 0.22f * ratio
        }
        if (queryNorm.contains(candidateNorm) && candidateNorm.length >= 2) {
            val ratio = candidateNorm.length.toFloat() / queryNorm.length.toFloat()
            if (ratio >= 0.5f) return 0.65f + 0.20f * ratio
        }

        // Character overlap Dice similarity for fuzzy bilingual tolerance
        if (queryNorm.length >= 2 && candidateNorm.length >= 2) {
            val dice = bigramDice(queryNorm, candidateNorm)
            if (dice >= 0.65f) return dice * 0.85f
        }
        return 0f
    }

    private fun bigramDice(a: String, b: String): Float {
        if (a.length < 2 || b.length < 2) return 0f
        val setA = HashSet<String>(a.length)
        for (i in 0 until a.length - 1) setA.add(a.substring(i, i + 2))
        val setB = HashSet<String>(b.length)
        for (i in 0 until b.length - 1) setB.add(b.substring(i, i + 2))
        var overlap = 0
        for (g in setA) if (g in setB) overlap++
        return (2f * overlap) / max(1, setA.size + setB.size)
    }

    private fun expandBilingualSynonyms(queryNorm: String): List<String> {
        val extras = BILINGUAL_SYNONYMS[queryNorm] ?: return listOf(queryNorm)
        return listOf(queryNorm) + extras
    }

    private fun isGenericItemWord(norm: String): Boolean {
        return norm in GENERIC_ORDINAL_WORDS
    }

    private fun isValidBounds(b: RectBounds): Boolean {
        return b.width > 0 && b.height > 0 && b.right > 0 && b.bottom > 0
    }

    private fun stripUiFillers(raw: String): String {
        return raw.trim()
            .replace(UI_FILLER_SUFFIX, "")
            .replace(UI_FILLER_PREFIX, "")
            .trim()
    }

    private fun normalize(text: String): String {
        return text.trim()
            .lowercase(Locale.ROOT)
            .replace(PUNCT_WHITESPACE_REGEX, "")
    }

    companion object {
        private val PUNCT_WHITESPACE_REGEX = Regex("[\\p{Punct}\\p{IsPunctuation}\\s·・—–]+")
        private val UI_FILLER_PREFIX = Regex("^(?:the\\s+|那个|这个)")
        private val UI_FILLER_SUFFIX = Regex("(?:按钮|按键|图标|选项|标签|入口|栏|\\s+button|\\s+icon|\\s+tab|\\s+option)$", RegexOption.IGNORE_CASE)
        private val SPLASH_SKIP_COUNTDOWN_REGEX = Regex("^(?:\\d+\\s*s?\\s*跳过|跳过\\s*(?:广告)?\\s*\\d*\\s*s?|skip(?:\\s+ad)?\\s*\\d*\\s*s?)$")

        private val GENERIC_ORDINAL_WORDS = setOf(
            "个", "条", "项", "行", "张", "首", "篇", "位",
            "视频", "结果", "内容", "文章", "笔记", "商品", "消息", "选项", "链接",
            "one", "item", "result", "video", "post", "option", "link", "song", "message"
        )

        private val BILINGUAL_SYNONYMS: Map<String, List<String>> = mapOf(
            "wifi" to listOf("wlan", "无线网络", "无线网"),
            "wlan" to listOf("wifi", "无线网络"),
            "蓝牙" to listOf("bluetooth"),
            "bluetooth" to listOf("蓝牙"),
            "设置" to listOf("settings"),
            "settings" to listOf("设置"),
            "搜索" to listOf("search"),
            "search" to listOf("搜索"),
            "确定" to listOf("确认", "ok", "confirm"),
            "确认" to listOf("确定", "ok", "confirm"),
            "confirm" to listOf("确认", "确定", "ok"),
            "取消" to listOf("cancel"),
            "cancel" to listOf("取消"),
            "发送" to listOf("send"),
            "send" to listOf("发送"),
            "返回" to listOf("back"),
            "back" to listOf("返回"),
            "关闭" to listOf("close", "dismiss"),
            "close" to listOf("关闭"),
            "跳过" to listOf("skip", "跳过广告", "skipad"),
            "skip" to listOf("跳过", "跳过广告"),
            "登录" to listOf("login", "signin"),
            "login" to listOf("登录"),
            "购物车" to listOf("cart"),
            "cart" to listOf("购物车")
        )
    }
}
