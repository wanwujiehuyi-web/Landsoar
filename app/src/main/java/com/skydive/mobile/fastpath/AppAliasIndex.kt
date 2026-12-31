package com.skydive.mobile.fastpath

import com.skydive.mobile.core.EcosystemAppInfo
import java.util.Locale

/**
 * Lock-free O(1) in-memory alias index mapping normalized Chinese, English, slang,
 * and installed app labels to [EcosystemAppInfo].
 */
class AppAliasIndex {

    private data class IndexState(
        val exactCompact: Map<String, List<EcosystemAppInfo>>,
        val exactSpaced: Map<String, List<EcosystemAppInfo>>,
        val byPackage: Map<String, EcosystemAppInfo>,
        val allEntries: List<EcosystemAppInfo>,
        val curatedIds: Set<String>
    )

    @Volatile
    private var state: IndexState = IndexState(
        exactCompact = emptyMap(),
        exactSpaced = emptyMap(),
        byPackage = emptyMap(),
        allEntries = emptyList(),
        curatedIds = emptySet()
    )

    fun rebuild(
        curatedApps: List<EcosystemAppInfo>,
        installedDynamicApps: List<EcosystemAppInfo> = emptyList()
    ) {
        val compactMap = HashMap<String, MutableList<EcosystemAppInfo>>(512)
        val spacedMap = HashMap<String, MutableList<EcosystemAppInfo>>(512)
        val packageMap = HashMap<String, EcosystemAppInfo>(curatedApps.size + installedDynamicApps.size)
        val curatedIds = HashSet<String>(curatedApps.size * 2)

        fun addKey(map: MutableMap<String, MutableList<EcosystemAppInfo>>, key: String, app: EcosystemAppInfo) {
            if (key.isEmpty()) return
            val list = map.getOrPut(key) { ArrayList(2) }
            if (list.none { it.packageName == app.packageName && it.id == app.id }) {
                list.add(app)
            }
        }

        fun indexApp(app: EcosystemAppInfo, isCurated: Boolean) {
            if (isCurated) curatedIds.add(app.id)
            // Curated metadata takes precedence in packageMap
            if (isCurated || !packageMap.containsKey(app.packageName)) {
                packageMap[app.packageName] = app
            }

            val keys = buildList {
                add(app.id)
                add(app.nameZh)
                add(app.nameEn)
                addAll(app.aliases)
            }
            for (raw in keys) {
                addKey(compactMap, normalizeCompact(raw), app)
                addKey(spacedMap, normalizeSpaced(raw), app)
            }
        }

        for (app in curatedApps) indexApp(app, isCurated = true)
        for (app in installedDynamicApps) indexApp(app, isCurated = false)

        state = IndexState(
            exactCompact = compactMap,
            exactSpaced = spacedMap,
            byPackage = packageMap,
            allEntries = curatedApps + installedDynamicApps,
            curatedIds = curatedIds
        )
    }

    fun findByPackage(packageName: String): EcosystemAppInfo? = state.byPackage[packageName]

    /**
     * Resolves a spoken or typed app query in O(1) for exact/alias matches,
     * with controlled fuzzy matching fallback for partial labels.
     */
    fun lookup(query: String, installedPackages: Set<String> = emptySet()): EcosystemAppInfo? {
        val current = state
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        // 1. Direct package match
        current.byPackage[trimmed]?.let { return it }

        // 2. O(1) exact spaced / compact match
        val spaced = normalizeSpaced(trimmed)
        val compact = normalizeCompact(trimmed)
        selectBestCandidate(current.exactSpaced[spaced], installedPackages, current.curatedIds)?.let { return it }
        selectBestCandidate(current.exactCompact[compact], installedPackages, current.curatedIds)?.let { return it }

        // 3. Strip filler words ("app", "应用", "软件", "客户端", "the") and re-check O(1)
        val stripped = stripAppFillers(spaced)
        if (stripped.isNotEmpty() && stripped != spaced) {
            selectBestCandidate(current.exactSpaced[stripped], installedPackages, current.curatedIds)?.let { return it }
            val strippedCompact = normalizeCompact(stripped)
            selectBestCandidate(current.exactCompact[strippedCompact], installedPackages, current.curatedIds)?.let { return it }
        }

        // 4. Controlled fuzzy match (only for queries >= 2 normalized chars to prevent false hits)
        val target = normalizeCompact(stripped.ifEmpty { trimmed })
        if (target.length < 2) return null

        var bestApp: EcosystemAppInfo? = null
        var bestScore = 0
        for (app in current.allEntries) {
            val score = scoreFuzzy(app, target, installedPackages, current.curatedIds)
            if (score > bestScore) {
                bestScore = score
                bestApp = app
            }
        }
        return if (bestScore >= 60) bestApp else null
    }

    /**
     * Finds all apps whose names or aliases appear inside a longer natural-language command.
     * Used to feed accurate ecosystem context hints into the LLM Brain prompt.
     */
    fun findMentionedApps(
        command: String,
        installedPackages: Set<String> = emptySet(),
        limit: Int = 3
    ): List<EcosystemAppInfo> {
        val current = state
        val lowerSpaced = normalizeSpaced(command)
        val lowerCompact = normalizeCompact(command)
        if (lowerCompact.isEmpty()) return emptyList()

        val scored = ArrayList<Pair<EcosystemAppInfo, Int>>()
        val seenPkgs = HashSet<String>()

        for (app in current.allEntries) {
            if (app.id !in current.curatedIds) continue
            var appBest = 0
            val candidates = listOf(app.nameZh, app.nameEn) + app.aliases
            for (alias in candidates) {
                val aliasSpaced = normalizeSpaced(alias)
                val aliasCompact = normalizeCompact(alias)
                if (aliasCompact.isEmpty()) continue
                val isAsciiOnly = aliasCompact.all { it.code < 128 }
                val matched = if (isAsciiOnly) {
                    // Require word boundaries for short ASCII aliases (e.g. "x", "jd", "tb", "dd", "yt")
                    if (aliasSpaced.length <= 3) {
                        containsWord(lowerSpaced, aliasSpaced)
                    } else {
                        lowerSpaced.contains(aliasSpaced) || lowerCompact.contains(aliasCompact)
                    }
                } else {
                    // Non-ASCII (Chinese) aliases of length >= 2 match directly cleanly
                    aliasCompact.length >= 2 && lowerCompact.contains(aliasCompact)
                }
                if (matched) {
                    val weight = aliasCompact.length * 10 + if (app.packageName in installedPackages) 5 else 0
                    if (weight > appBest) appBest = weight
                }
            }
            if (appBest > 0 && seenPkgs.add(app.packageName)) {
                scored.add(app to appBest)
            }
        }

        return scored
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    private fun selectBestCandidate(
        candidates: List<EcosystemAppInfo>?,
        installedPackages: Set<String>,
        curatedIds: Set<String>
    ): EcosystemAppInfo? {
        if (candidates.isNullOrEmpty()) return null
        if (candidates.size == 1) return candidates[0]
        return candidates.maxByOrNull { app ->
            (if (app.packageName in installedPackages) 100 else 0) +
                (if (app.id in curatedIds) 20 else 0)
        }
    }

    private fun scoreFuzzy(
        app: EcosystemAppInfo,
        targetCompact: String,
        installedPackages: Set<String>,
        curatedIds: Set<String>
    ): Int {
        var best = 0
        val names = listOf(app.nameZh, app.nameEn) + app.aliases
        for (raw in names) {
            val norm = normalizeCompact(raw)
            if (norm.length < 2) continue
            val base = when {
                norm == targetCompact -> 100
                norm.startsWith(targetCompact) && targetCompact.length * 2 >= norm.length -> 82
                targetCompact.startsWith(norm) && norm.length >= 2 && targetCompact.length <= norm.length + 2 -> 75
                norm.contains(targetCompact) && targetCompact.length >= 2 && targetCompact.length * 2 >= norm.length -> 64
                else -> 0
            }
            if (base > best) best = base
        }
        if (best == 0) return 0
        val bonus = (if (app.packageName in installedPackages) 12 else 0) +
            (if (app.id in curatedIds) 5 else 0)
        return best + bonus
    }

    companion object {
        private val PUNCT_REGEX = Regex("[\\p{Punct}\\p{IsPunctuation}\\s·・—–]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val FILLER_PREFIX_REGEX = Regex("^(?:the\\s+|my\\s+|一下\\s*)")
        private val FILLER_SUFFIX_REGEX = Regex("(?:\\s*app|\\s*application|应用|软件|客户端|程序)$")

        fun normalizeCompact(input: String): String {
            return input
                .trim()
                .lowercase(Locale.ROOT)
                .replace(PUNCT_REGEX, "")
        }

        fun normalizeSpaced(input: String): String {
            return input
                .trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[\\p{Punct}\\p{IsPunctuation}·・—–]+"), " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }

        private fun stripAppFillers(spaced: String): String {
            return spaced
                .replace(FILLER_PREFIX_REGEX, "")
                .replace(FILLER_SUFFIX_REGEX, "")
                .trim()
        }

        private fun containsWord(haystack: String, needle: String): Boolean {
            if (needle.isEmpty()) return false
            var idx = haystack.indexOf(needle)
            while (idx >= 0) {
                val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
                val afterIdx = idx + needle.length
                val afterOk = afterIdx == haystack.length || !haystack[afterIdx].isLetterOrDigit()
                if (beforeOk && afterOk) return true
                idx = haystack.indexOf(needle, idx + 1)
            }
            return false
        }
    }
}
