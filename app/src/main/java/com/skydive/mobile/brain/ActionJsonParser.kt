package com.skydive.mobile.brain

import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.GlobalActionType
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.UiNode
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Robust extractor and validator turning arbitrary LLM output (raw JSON, fenced markdown,
 * thinking tags, trailing prose, `node_index` references, pixel coordinates, or normalized
 * 0..1 / 0..1000 coordinates) into typed [PlanResult] + [AgentAction] lists.
 */
object ActionJsonParser {

    enum class CoordSpace {
        AUTO,
        PIXEL,
        NORMALIZED_1000
    }

    private val THINK_TAG_REGEX = Regex("(?is)<think>.*?</think>")
    private val FENCE_REGEX = Regex("(?is)```(?:json)?\\s*(.*?)\\s*```")

    fun parse(
        rawOutput: String,
        snapshot: ScreenSnapshot,
        routeSource: String,
        latencyMs: Long,
        coordSpace: CoordSpace = CoordSpace.AUTO
    ): Result<PlanResult> {
        val jsonText = extractJsonObject(rawOutput)
            ?: return Result.failure(
                IllegalArgumentException("No valid JSON object found in brain output: ${rawOutput.take(160)}")
            )

        return runCatching {
            val root = JSONObject(jsonText)
            val thought = firstNonBlank(root, "thought", "reasoning", "thinking")
            val spokenReply = firstNonBlank(root, "spoken_reply", "spokenReply", "reply", "message", "response")

            val effectiveCoordSpace = detectCoordSpace(root, coordSpace)
            val actionsArray = extractActionsArray(root)

            val parsedActions = mutableListOf<AgentAction>()
            var sawDoneAction = false
            for (i in 0 until actionsArray.length()) {
                val actionObj = actionsArray.optJSONObject(i) ?: continue
                val actionCoordSpace = detectCoordSpace(actionObj, effectiveCoordSpace)
                val parsed = parseAction(actionObj, snapshot, actionCoordSpace)
                if (parsed != null) {
                    if (parsed is AgentAction.Done) {
                        sawDoneAction = true
                    }
                    parsedActions.add(parsed)
                }
            }

            val explicitComplete = when {
                root.has("is_complete") -> root.optBoolean("is_complete", false)
                root.has("isComplete") -> root.optBoolean("isComplete", false)
                root.has("done") -> root.optBoolean("done", false)
                root.has("finished") -> root.optBoolean("finished", false)
                else -> sawDoneAction || parsedActions.isEmpty()
            }

            val isComplete = explicitComplete || sawDoneAction

            PlanResult(
                actions = parsedActions,
                thought = thought,
                spokenReply = spokenReply,
                routeSource = routeSource,
                latencyMs = latencyMs,
                isComplete = isComplete
            )
        }
    }

    /**
     * Extracts the first balanced top-level JSON object `{...}` from raw LLM text, stripping
     * `<think>...</think>` blocks and markdown code fences safely.
     */
    fun extractJsonObject(raw: String): String? {
        if (raw.isBlank()) return null

        val withoutThink = THINK_TAG_REGEX.replace(raw, "").trim().removePrefix("\uFEFF")

        // Prefer content inside markdown fences if it contains a valid JSON object
        for (match in FENCE_REGEX.findAll(withoutThink)) {
            val candidate = findBalancedJsonObject(match.groupValues[1])
            if (candidate != null) return candidate
        }

        return findBalancedJsonObject(withoutThink)
    }

    private fun findBalancedJsonObject(text: String): String? {
        var start = -1
        var depth = 0
        var inString = false
        var escaped = false

        for (i in text.indices) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            return text.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun extractActionsArray(root: JSONObject): JSONArray {
        val arr = root.optJSONArray("actions")
        if (arr != null) return arr

        val single = root.optJSONObject("action")
        if (single != null) return JSONArray().put(single)

        // Fallback if the root itself is an action object with "type"
        if (root.has("type")) {
            return JSONArray().put(root)
        }
        return JSONArray()
    }

    private fun parseAction(
        obj: JSONObject,
        snapshot: ScreenSnapshot,
        coordSpace: CoordSpace
    ): AgentAction? {
        val rawType = obj.optString("type").trim().lowercase()
        val label = firstNonBlank(obj, "label", "description", "target", "name")

        val screenW = if (snapshot.width > 0) snapshot.width else 1080
        val screenH = if (snapshot.height > 0) snapshot.height else 2400

        return when (rawType) {
            "tap", "click", "press" -> {
                val (pt, resolvedLabel) = resolvePoint(obj, snapshot, screenW, screenH, coordSpace, label)
                AgentAction.Tap(x = pt.first, y = pt.second, label = resolvedLabel)
            }

            "long_press", "longpress", "long_click" -> {
                val (pt, resolvedLabel) = resolvePoint(obj, snapshot, screenW, screenH, coordSpace, label)
                val duration = obj.optLong("duration_ms", obj.optLong("durationMs", 650L)).coerceIn(300L, 3000L)
                AgentAction.LongPress(x = pt.first, y = pt.second, durationMs = duration, label = resolvedLabel)
            }

            "swipe", "scroll", "drag" -> {
                val duration = obj.optLong("duration_ms", obj.optLong("durationMs", 320L)).coerceIn(100L, 2000L)
                val direction = obj.optString("direction").trim().lowercase()
                val hasExplicitCoords =
                    (obj.has("end_x") || obj.has("endX") || obj.has("end_y") || obj.has("endY")) &&
                        !(isZeroOrNull(obj, "x", "start_x", "startX") &&
                            isZeroOrNull(obj, "y", "start_y", "startY") &&
                            isZeroOrNull(obj, "end_x", "endX") &&
                            isZeroOrNull(obj, "end_y", "endY"))

                if (hasExplicitCoords) {
                    val sxRaw = optDoubleAny(obj, "start_x", "startX", "x") ?: (screenW / 2.0)
                    val syRaw = optDoubleAny(obj, "start_y", "startY", "y") ?: (screenH / 2.0)
                    val exRaw = optDoubleAny(obj, "end_x", "endX") ?: sxRaw
                    val eyRaw = optDoubleAny(obj, "end_y", "endY") ?: syRaw
                    val (sx, sy) = scaleCoordPair(sxRaw, syRaw, screenW, screenH, coordSpace)
                    val (ex, ey) = scaleCoordPair(exRaw, eyRaw, screenW, screenH, coordSpace)
                    AgentAction.Swipe(
                        startX = sx,
                        startY = sy,
                        endX = ex,
                        endY = ey,
                        durationMs = duration,
                        label = label.ifBlank { "swipe" }
                    )
                } else {
                    buildDirectionalSwipe(direction, screenW, screenH, duration, label)
                }
            }

            "input_text", "input", "type", "set_text", "type_text" -> {
                val text = obj.optString("text", obj.optString("content", ""))
                val submit = obj.optBoolean("submit", obj.optBoolean("enter", false))
                val nodeIdx = optNodeIndex(obj)
                AgentAction.InputText(text = text, submit = submit, targetNodeIndex = nodeIdx)
            }

            "launch_app", "open_app", "start_app" -> {
                val pkg = firstNonBlank(obj, "package_name", "packageName", "package")
                val appName = firstNonBlank(obj, "app_name", "appName", "label", "name").ifBlank { pkg }
                if (pkg.isBlank() && appName.isBlank()) null
                else AgentAction.LaunchApp(packageName = pkg, appName = appName)
            }

            "open_deep_link", "deep_link", "deeplink", "open_url", "open_uri" -> {
                val uri = firstNonBlank(obj, "uri", "url", "deep_link", "link")
                if (uri.isBlank()) null
                else AgentAction.OpenDeepLink(
                    uri = uri,
                    label = label.ifBlank { uri },
                    fallbackPackage = firstNonBlank(obj, "fallback_package", "fallbackPackage", "package_name").ifBlank { null }
                )
            }

            "global_action", "system_action", "global" -> {
                val rawGlobal = firstNonBlank(obj, "global_type", "globalType", "action", "key").uppercase()
                val type = parseGlobalActionType(rawGlobal) ?: return null
                AgentAction.GlobalAction(type)
            }

            "back" -> AgentAction.GlobalAction(GlobalActionType.BACK)
            "home" -> AgentAction.GlobalAction(GlobalActionType.HOME)
            "recents", "recent" -> AgentAction.GlobalAction(GlobalActionType.RECENTS)
            "notifications" -> AgentAction.GlobalAction(GlobalActionType.NOTIFICATIONS)
            "quick_settings" -> AgentAction.GlobalAction(GlobalActionType.QUICK_SETTINGS)
            "lock_screen" -> AgentAction.GlobalAction(GlobalActionType.LOCK_SCREEN)

            "wait", "sleep", "pause" -> {
                val ms = obj.optLong("duration_ms", obj.optLong("durationMs", obj.optLong("ms", 600L)))
                    .coerceIn(100L, 5000L)
                AgentAction.Wait(ms)
            }

            "speak", "say", "reply" -> {
                val text = firstNonBlank(obj, "text", "message", "label")
                if (text.isBlank()) null else AgentAction.Speak(text)
            }

            "switch_brain" -> {
                val targetName = firstNonBlank(obj, "brain", "provider", "target", "label")
                val targetType = BrainRegistry.resolveProviderType(targetName) ?: return null
                val modelId = firstNonBlank(obj, "model_id", "modelId", "model").ifBlank { null }
                AgentAction.SwitchBrain(targetType = targetType, modelId = modelId)
            }

            "done", "finish", "complete" -> {
                val summary = firstNonBlank(obj, "summary", "label", "text", "message")
                AgentAction.Done(summary)
            }

            else -> null
        }
    }

    private fun resolvePoint(
        obj: JSONObject,
        snapshot: ScreenSnapshot,
        screenW: Int,
        screenH: Int,
        coordSpace: CoordSpace,
        fallbackLabel: String
    ): Pair<Pair<Int, Int>, String> {
        val nodeIndex = optNodeIndex(obj)
        if (nodeIndex != null) {
            val node = findNodeByIndex(snapshot.nodes, nodeIndex)
            if (node != null) {
                val nodeLabel = fallbackLabel.ifBlank {
                    node.text.ifBlank { node.contentDesc }.ifBlank { "node#$nodeIndex" }
                }
                return Pair(
                    clampPoint(node.bounds.centerX, node.bounds.centerY, screenW, screenH),
                    nodeLabel
                )
            }
        }

        // Check normalized norm_x / norm_y explicit fields (0..1000)
        val normX = optDoubleAny(obj, "norm_x", "normX")
        val normY = optDoubleAny(obj, "norm_y", "normY")
        if (normX != null && normY != null) {
            return Pair(
                scaleCoordPair(normX, normY, screenW, screenH, CoordSpace.NORMALIZED_1000),
                fallbackLabel
            )
        }

        // Check point / coordinate 2-element array: [x, y]
        val pointArr = obj.optJSONArray("point") ?: obj.optJSONArray("coordinate")
        if (pointArr != null && pointArr.length() >= 2) {
            val px = pointArr.optDouble(0, Double.NaN)
            val py = pointArr.optDouble(1, Double.NaN)
            if (!px.isNaN() && !py.isNaN()) {
                return Pair(scaleCoordPair(px, py, screenW, screenH, coordSpace), fallbackLabel)
            }
        }

        // Check box_2d / bbox 4-element array: [x1, y1, x2, y2]
        val boxArr = obj.optJSONArray("box_2d") ?: obj.optJSONArray("bbox")
        if (boxArr != null && boxArr.length() >= 4) {
            val x1 = boxArr.optDouble(0, Double.NaN)
            val y1 = boxArr.optDouble(1, Double.NaN)
            val x2 = boxArr.optDouble(2, Double.NaN)
            val y2 = boxArr.optDouble(3, Double.NaN)
            if (!x1.isNaN() && !y1.isNaN() && !x2.isNaN() && !y2.isNaN()) {
                val cx = (x1 + x2) / 2.0
                val cy = (y1 + y2) / 2.0
                val boxSpace = if (obj.has("box_2d") && coordSpace == CoordSpace.AUTO) {
                    CoordSpace.NORMALIZED_1000
                } else {
                    coordSpace
                }
                return Pair(scaleCoordPair(cx, cy, screenW, screenH, boxSpace), fallbackLabel)
            }
        }

        // Standard x, y fields
        val rawX = optDoubleAny(obj, "x", "cx") ?: (screenW / 2.0)
        val rawY = optDoubleAny(obj, "y", "cy") ?: (screenH / 2.0)
        return Pair(scaleCoordPair(rawX, rawY, screenW, screenH, coordSpace), fallbackLabel)
    }

    internal fun scaleCoordPair(
        rawX: Double,
        rawY: Double,
        screenW: Int,
        screenH: Int,
        coordSpace: CoordSpace
    ): Pair<Int, Int> {
        val isUnitNormalized =
            rawX in 0.0..1.0 && rawY in 0.0..1.0 &&
                ((rawX > 0.0 && rawX < 1.0) || (rawY > 0.0 && rawY < 1.0))

        val (px, py) = when {
            isUnitNormalized -> Pair((rawX * screenW).roundToInt(), (rawY * screenH).roundToInt())
            coordSpace == CoordSpace.NORMALIZED_1000 -> Pair(
                ((rawX / 1000.0) * screenW).roundToInt(),
                ((rawY / 1000.0) * screenH).roundToInt()
            )
            else -> Pair(rawX.roundToInt(), rawY.roundToInt())
        }
        return clampPoint(px, py, screenW, screenH)
    }

    private fun clampPoint(x: Int, y: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val cx = x.coerceIn(1, (screenW - 1).coerceAtLeast(1))
        val cy = y.coerceIn(1, (screenH - 1).coerceAtLeast(1))
        return Pair(cx, cy)
    }

    private fun buildDirectionalSwipe(
        direction: String,
        screenW: Int,
        screenH: Int,
        durationMs: Long,
        label: String
    ): AgentAction.Swipe {
        val midX = screenW / 2
        val midY = screenH / 2
        return when (direction) {
            "up", "scroll_up" -> AgentAction.Swipe(
                startX = midX,
                startY = (screenH * 0.28).roundToInt(),
                endX = midX,
                endY = (screenH * 0.78).roundToInt(),
                durationMs = durationMs,
                label = label.ifBlank { "scroll up" }
            )
            "left", "swipe_left" -> AgentAction.Swipe(
                startX = (screenW * 0.82).roundToInt(),
                startY = midY,
                endX = (screenW * 0.18).roundToInt(),
                endY = midY,
                durationMs = durationMs,
                label = label.ifBlank { "swipe left" }
            )
            "right", "swipe_right" -> AgentAction.Swipe(
                startX = (screenW * 0.18).roundToInt(),
                startY = midY,
                endX = (screenW * 0.82).roundToInt(),
                endY = midY,
                durationMs = durationMs,
                label = label.ifBlank { "swipe right" }
            )
            else -> AgentAction.Swipe(
                startX = midX,
                startY = (screenH * 0.76).roundToInt(),
                endX = midX,
                endY = (screenH * 0.26).roundToInt(),
                durationMs = durationMs,
                label = label.ifBlank { "scroll down" }
            )
        }
    }

    private fun detectCoordSpace(obj: JSONObject, fallback: CoordSpace): CoordSpace {
        if (obj.optBoolean("normalized", false) || obj.optBoolean("normalized_1000", false)) {
            return CoordSpace.NORMALIZED_1000
        }
        val cs = firstNonBlank(obj, "coord_space", "coordinate_space", "coordSpace").lowercase()
        return when {
            cs.contains("1000") || cs.contains("norm") -> CoordSpace.NORMALIZED_1000
            cs.contains("pixel") || cs.contains("abs") -> CoordSpace.PIXEL
            else -> fallback
        }
    }

    private fun optNodeIndex(obj: JSONObject): Int? {
        for (key in listOf("node_index", "nodeIndex", "index")) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            when (value) {
                is Number -> return value.toInt()
                is String -> value.trim().toIntOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun findNodeByIndex(nodes: List<UiNode>, index: Int): UiNode? =
        nodes.firstOrNull { it.index == index } ?: nodes.getOrNull(index)

    private fun parseGlobalActionType(raw: String): GlobalActionType? = when (raw) {
        "BACK", "GO_BACK" -> GlobalActionType.BACK
        "HOME", "GO_HOME", "DESKTOP" -> GlobalActionType.HOME
        "RECENTS", "RECENT", "APP_SWITCH", "OVERVIEW" -> GlobalActionType.RECENTS
        "NOTIFICATIONS", "NOTIFICATION", "NOTIFICATION_SHADE" -> GlobalActionType.NOTIFICATIONS
        "QUICK_SETTINGS", "QUICKSETTINGS" -> GlobalActionType.QUICK_SETTINGS
        "LOCK_SCREEN", "LOCK" -> GlobalActionType.LOCK_SCREEN
        else -> runCatching { GlobalActionType.valueOf(raw) }.getOrNull()
    }

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val s = obj.optString(key, "").trim()
            if (s.isNotEmpty() && s != "null") return s
        }
        return ""
    }

    private fun optDoubleAny(obj: JSONObject, vararg keys: String): Double? {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val raw = obj.opt(key)
            when (raw) {
                is Number -> return raw.toDouble()
                is String -> raw.trim().toDoubleOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun isZeroOrNull(obj: JSONObject, vararg keys: String): Boolean {
        val v = optDoubleAny(obj, *keys) ?: return true
        return v == 0.0
    }
}
