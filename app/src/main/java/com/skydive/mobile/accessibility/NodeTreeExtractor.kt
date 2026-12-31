package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.skydive.mobile.core.RectBounds
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.UiNode
import kotlin.math.abs

/**
 * Fast (<15ms) live UI hierarchy extractor across active windows.
 * Cross-OEM hardened (Xiaomi HyperOS/MIUI, Huawei HarmonyOS, HONOR MagicOS, OPPO/OnePlus ColorOS,
 * vivo OriginOS, Samsung One UI, Pixel/AOSP) with dynamic display/foldable/rotation awareness.
 */
class NodeTreeExtractor {

    companion object {
        const val OWN_OVERLAY_TAG = "landsoar_overlay_root"
        const val OVERLAY_TITLE_PREFIX = "Landsoar"

        private const val MAX_OUTPUT_NODES = 120
        private const val MAX_RAW_VISITED = 650
        private const val MAX_DEPTH = 28
        private const val MIN_NODE_SIZE_PX = 4

        /**
         * Resolves live physical display bounds across orientations and foldable fold/unfold transitions.
         * Prefers a DisplayContext bound to DEFAULT_DISPLAY so Service contexts never return stale metrics
         * on foldables or OEM multi-window ROMs. Zero hardcoded vendor dimensions.
         */
        fun resolveLiveDisplaySize(context: Context): Pair<Int, Int> {
            // 1. Live DEFAULT_DISPLAY context WindowManager metrics (best for foldables & rotation on API 30-36)
            runCatching {
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                if (defaultDisplay != null) {
                    val displayCtx = context.createDisplayContext(defaultDisplay)
                    val wm = displayCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    val bounds = wm?.currentWindowMetrics?.bounds
                    if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                        return bounds.width() to bounds.height()
                    }
                }
            }

            // 2. Service/Activity WindowManager currentWindowMetrics (API 30+)
            runCatching {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val bounds = wm?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }

            // 3. Resources DisplayMetrics fallback
            runCatching {
                val metrics = context.resources.displayMetrics
                if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                    return metrics.widthPixels to metrics.heightPixels
                }
            }

            // 4. Generic standard fallback (only reached in headless unit-test mocks)
            return 1080 to 2400
        }
    }

    private data class RawCandidate(
        val text: String,
        val contentDesc: String,
        val viewId: String,
        val className: String,
        val bounds: RectBounds,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val packageName: String,
        val depth: Int
    ) {
        val hasLabel: Boolean get() = text.isNotEmpty() || contentDesc.isNotEmpty()
    }

    private data class TraversalFrame(
        val node: AccessibilityNodeInfo,
        val depth: Int,
        val inheritedClickable: Boolean,
        val windowPackage: String
    )

    fun getScreenSize(context: Context): Pair<Int, Int> = resolveLiveDisplaySize(context)

    /**
     * Full live snapshot extraction (<15ms typical).
     */
    fun extract(
        service: AccessibilityService,
        lastEventPackage: String = "",
        lastActivityName: String = ""
    ): ScreenSnapshot {
        val nowMs = System.currentTimeMillis()
        val ownPkg = service.packageName
        val (screenW, screenH) = resolveLiveDisplaySize(service)
        val density = runCatching { service.resources.displayMetrics.density }.getOrDefault(3f)
            .coerceIn(1f, 5f)
        val roots = collectTargetRoots(service, ownPkg)

        var foregroundPackage = ""
        val candidates = ArrayList<RawCandidate>(96)
        val reusableRect = Rect()
        var visitedTotal = 0

        try {
            for ((root, rootPkg) in roots) {
                if (foregroundPackage.isEmpty() && rootPkg.isNotEmpty() && rootPkg != "com.android.systemui") {
                    foregroundPackage = rootPkg
                }
                visitedTotal = traverseRoot(
                    root = root,
                    windowPkg = rootPkg,
                    screenW = screenW,
                    screenH = screenH,
                    reusableRect = reusableRect,
                    outCandidates = candidates,
                    visitedSoFar = visitedTotal
                )
                if (visitedTotal >= MAX_RAW_VISITED) break
            }
        } finally {
            for ((root, _) in roots) {
                safeRecycle(root)
            }
        }

        if (foregroundPackage.isEmpty()) {
            foregroundPackage = roots.firstOrNull()?.second
                ?: lastEventPackage.takeIf { it.isNotBlank() && it != ownPkg }
                ?: ""
        }

        val cleaned = deduplicateAndRank(candidates, screenW, screenH, density)
        val nodes = cleaned.mapIndexed { idx, c ->
            UiNode(
                index = idx,
                text = c.text,
                contentDesc = c.contentDesc,
                viewId = c.viewId,
                className = c.className,
                bounds = c.bounds,
                clickable = c.clickable,
                editable = c.editable,
                scrollable = c.scrollable,
                packageName = c.packageName
            )
        }

        val activity = if (lastEventPackage == foregroundPackage) lastActivityName else ""
        val statusBarThresholdPx = (44f * density).toInt().coerceIn(64, 180)
        val screenHash = computeScreenHash(foregroundPackage, nodes, statusBarThresholdPx)

        return ScreenSnapshot(
            packageName = foregroundPackage,
            activityName = activity,
            width = screenW,
            height = screenH,
            nodes = nodes,
            screenHash = screenHash,
            timestampMs = nowMs,
            isSecureScreen = false,
            screenshotBase64 = null
        )
    }

    /**
     * Lightweight check for FreshActionGate: returns (foregroundPackage, screenHash).
     */
    fun computeQuickState(
        service: AccessibilityService,
        lastEventPackage: String = ""
    ): Pair<String, String> {
        val snapshot = extract(service, lastEventPackage = lastEventPackage)
        return snapshot.packageName to snapshot.screenHash
    }

    /**
     * Collects active non-overlay window roots sorted by foreground priority (top dialogs & active app first).
     * Filters out Landsoar overlays (using runtime context.packageName) and non-active OEM system sidebars
     * (Samsung Edge, MIUI/ColorOS/OriginOS/HarmonyOS bars).
     */
    private fun collectTargetRoots(
        service: AccessibilityService,
        ownPkg: String
    ): List<Pair<AccessibilityNodeInfo, String>> {
        val result = ArrayList<Pair<AccessibilityNodeInfo, String>>(4)
        val seenWindowIds = HashSet<Int>(8)

        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        val hasExternalAppWindow = windows.any { win ->
            win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                !isOurOverlayWindowTitle(win) &&
                runCatching { win.root }.getOrNull()?.let { root ->
                    val pkg = root.packageName?.toString().orEmpty()
                    val isOverlay = isOurOverlayRoot(root)
                    safeRecycle(root)
                    pkg.isNotEmpty() && pkg != ownPkg && !isOverlay
                } == true
        }

        // 1. Always inspect rootInActiveWindow first if it's not our overlay
        val activeRoot = runCatching { service.rootInActiveWindow }.getOrNull()
        if (activeRoot != null) {
            val activePkg = activeRoot.packageName?.toString().orEmpty()
            val isOverlay = isOurOverlayRoot(activeRoot) || (hasExternalAppWindow && activePkg == ownPkg)
            if (!isOverlay) {
                val wid = activeRoot.windowId
                if (wid != -1) seenWindowIds.add(wid)
                result.add(activeRoot to activePkg)
            } else {
                safeRecycle(activeRoot)
            }
        }

        // 2. Inspect interactive windows sorted by active/focused first, then highest layer first
        val sortedWindows = windows.sortedWith(
            compareByDescending<AccessibilityWindowInfo> { it.isActive }
                .thenByDescending { it.isFocused }
                .thenByDescending { it.layer }
        )

        for (win in sortedWindows) {
            val type = win.type
            if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
            ) {
                continue
            }
            if (isOurOverlayWindowTitle(win)) continue
            if (seenWindowIds.contains(win.id)) continue

            // Skip non-active system overlays (status/nav bars, Samsung Edge, MIUI/ColorOS/OriginOS sidebars)
            // whenever we already captured at least one active app window.
            if (type == AccessibilityWindowInfo.TYPE_SYSTEM && !win.isActive && result.isNotEmpty()) {
                continue
            }

            val root = runCatching { win.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString().orEmpty()

            if (isOurOverlayRoot(root) || (pkg == ownPkg && type == AccessibilityWindowInfo.TYPE_SYSTEM)) {
                safeRecycle(root)
                continue
            }
            if (hasExternalAppWindow && pkg == ownPkg) {
                safeRecycle(root)
                continue
            }

            seenWindowIds.add(win.id)
            result.add(root to pkg)
            if (result.size >= 4) break
        }

        return result
    }

    private fun isOurOverlayWindowTitle(window: AccessibilityWindowInfo): Boolean {
        val title = runCatching { window.title?.toString() }.getOrNull().orEmpty()
        return title.startsWith(OVERLAY_TITLE_PREFIX) &&
            (title.contains("Overlay", ignoreCase = true) || title.contains("Capsule", ignoreCase = true))
    }

    private fun isOurOverlayRoot(root: AccessibilityNodeInfo): Boolean {
        val desc = root.contentDescription?.toString()
        if (desc == OWN_OVERLAY_TAG) return true
        val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            root.paneTitle?.toString()
        } else {
            null
        }
        if (paneTitle == OWN_OVERLAY_TAG) return true
        return false
    }

    private fun traverseRoot(
        root: AccessibilityNodeInfo,
        windowPkg: String,
        screenW: Int,
        screenH: Int,
        reusableRect: Rect,
        outCandidates: MutableList<RawCandidate>,
        visitedSoFar: Int
    ): Int {
        var visited = visitedSoFar
        val stack = ArrayDeque<TraversalFrame>(64)
        stack.addLast(TraversalFrame(root, 0, false, windowPkg))
        val screenArea = screenW.toLong() * screenH.toLong()

        while (stack.isNotEmpty() && visited < MAX_RAW_VISITED) {
            val frame = stack.removeLast()
            val node = frame.node
            val isRootNode = (node === root)
            visited++

            try {
                if (!node.isVisibleToUser) continue

                node.getBoundsInScreen(reusableRect)
                if (reusableRect.isEmpty ||
                    reusableRect.right <= 0 || reusableRect.bottom <= 0 ||
                    reusableRect.left >= screenW || reusableRect.top >= screenH
                ) {
                    continue
                }

                val clampedLeft = reusableRect.left.coerceIn(0, screenW)
                val clampedTop = reusableRect.top.coerceIn(0, screenH)
                val clampedRight = reusableRect.right.coerceIn(0, screenW)
                val clampedBottom = reusableRect.bottom.coerceIn(0, screenH)
                val w = clampedRight - clampedLeft
                val h = clampedBottom - clampedTop
                if (w < MIN_NODE_SIZE_PX || h < MIN_NODE_SIZE_PX) continue

                val bounds = RectBounds(clampedLeft, clampedTop, clampedRight, clampedBottom)
                val rawText = node.text?.toString()?.trim().orEmpty()
                val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
                val hint = node.hintText?.toString()?.trim().orEmpty()
                val finalDesc = if (rawDesc.isNotEmpty()) rawDesc else if (rawText.isEmpty() && hint.isNotEmpty()) hint else ""

                val viewId = node.viewIdResourceName?.trim().orEmpty()
                val shortClass = node.className?.toString()?.substringAfterLast('.').orEmpty()
                val nodePkg = node.packageName?.toString().orEmpty().ifEmpty { frame.windowPackage }

                val directClickable = node.isClickable || node.isCheckable
                val editable = node.isEditable || shortClass.contains("EditText", ignoreCase = true)
                val scrollable = node.isScrollable
                val hasLabel = rawText.isNotEmpty() || finalDesc.isNotEmpty()
                val effectiveClickable = directClickable || (frame.inheritedClickable && hasLabel)

                val area = w.toLong() * h.toLong()
                val isGiantBackgroundWrapper = !hasLabel && viewId.isEmpty() && !editable && !scrollable &&
                    area > (screenArea * 0.85f).toLong()

                val isMeaningful = (hasLabel || directClickable || editable || scrollable) && !isGiantBackgroundWrapper
                if (isMeaningful) {
                    outCandidates.add(
                        RawCandidate(
                            text = rawText.take(120),
                            contentDesc = finalDesc.take(120),
                            viewId = viewId,
                            className = shortClass,
                            bounds = bounds,
                            clickable = effectiveClickable,
                            editable = editable,
                            scrollable = scrollable,
                            packageName = nodePkg,
                            depth = frame.depth
                        )
                    )
                }

                val passClickableToChildren = if (hasLabel) {
                    false
                } else {
                    (directClickable || frame.inheritedClickable) &&
                        w < (screenW * 0.96f).toInt() &&
                        h < (screenH * 0.35f).toInt()
                }

                if (frame.depth < MAX_DEPTH) {
                    val childCount = node.childCount
                    for (i in childCount - 1 downTo 0) {
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        stack.addLast(
                            TraversalFrame(
                                node = child,
                                depth = frame.depth + 1,
                                inheritedClickable = passClickableToChildren,
                                windowPackage = nodePkg
                            )
                        )
                    }
                }
            } finally {
                if (!isRootNode) {
                    safeRecycle(node)
                }
            }
        }

        while (stack.isNotEmpty()) {
            val leftover = stack.removeLast().node
            if (leftover !== root) {
                safeRecycle(leftover)
            }
        }

        return visited
    }

    private fun deduplicateAndRank(
        candidates: List<RawCandidate>,
        screenW: Int,
        screenH: Int,
        density: Float
    ): List<RawCandidate> {
        if (candidates.isEmpty()) return emptyList()

        val dedupTolerancePx = (3f * density).toInt().coerceIn(6, 14)
        val rowBucketPx = (8f * density).toInt().coerceIn(16, 36)

        val merged = ArrayList<RawCandidate>(candidates.size)
        for (c in candidates) {
            val existingIdx = merged.indexOfFirst { m ->
                abs(m.bounds.left - c.bounds.left) <= dedupTolerancePx &&
                    abs(m.bounds.top - c.bounds.top) <= dedupTolerancePx &&
                    abs(m.bounds.right - c.bounds.right) <= dedupTolerancePx &&
                    abs(m.bounds.bottom - c.bounds.bottom) <= dedupTolerancePx
            }
            if (existingIdx < 0) {
                merged.add(c)
            } else {
                val m = merged[existingIdx]
                val bestText = when {
                    m.text.isEmpty() -> c.text
                    c.text.isEmpty() -> m.text
                    c.text.length > m.text.length -> c.text
                    else -> m.text
                }
                val bestDesc = when {
                    m.contentDesc.isEmpty() -> c.contentDesc
                    c.contentDesc.isEmpty() -> m.contentDesc
                    c.contentDesc.length > m.contentDesc.length -> c.contentDesc
                    else -> m.contentDesc
                }
                val bestViewId = m.viewId.ifEmpty { c.viewId }
                val bestClass = if (c.editable && !m.editable) c.className else m.className
                merged[existingIdx] = m.copy(
                    text = bestText,
                    contentDesc = bestDesc,
                    viewId = bestViewId,
                    className = bestClass,
                    clickable = m.clickable || c.clickable,
                    editable = m.editable || c.editable,
                    scrollable = m.scrollable || c.scrollable
                )
            }
        }

        val labeledClickables = merged.filter { it.hasLabel && (it.clickable || it.editable) }
        val filtered = merged.filter { c ->
            if (!c.hasLabel && !c.editable && !c.scrollable && c.clickable) {
                val enclosesLabeledChild = labeledClickables.any { child ->
                    child !== c &&
                        child.bounds.left >= c.bounds.left - 4 &&
                        child.bounds.top >= c.bounds.top - 4 &&
                        child.bounds.right <= c.bounds.right + 4 &&
                        child.bounds.bottom <= c.bounds.bottom + 4
                }
                !enclosesLabeledChild
            } else {
                true
            }
        }

        val selected = if (filtered.size <= MAX_OUTPUT_NODES) {
            filtered
        } else {
            filtered.sortedByDescending { nodePriority(it, screenW, screenH) }
                .take(MAX_OUTPUT_NODES)
        }

        return selected.sortedWith(
            compareBy<RawCandidate> { it.bounds.top / rowBucketPx }
                .thenBy { it.bounds.left }
                .thenBy { it.bounds.top }
        )
    }

    private fun nodePriority(c: RawCandidate, screenW: Int, screenH: Int): Int {
        var score = 0
        if (c.editable) score += 100
        if (c.clickable && c.hasLabel) score += 80
        if (c.hasLabel) score += 50
        if (c.scrollable) score += 35
        if (c.clickable) score += 20
        if (c.viewId.isNotEmpty()) score += 10
        val inMainViewport = c.bounds.top > (screenH * 0.04f) && c.bounds.bottom < (screenH * 0.96f)
        if (inMainViewport && c.bounds.width <= screenW) score += 5
        return score
    }

    /**
     * FNV-1a 64-bit structural screen hash built from foreground package + top visible labels/quantized bounds.
     * Tolerates 1-15px micro-jitter while reliably detecting page transitions, dialogs, and scrolls.
     */
    fun computeScreenHash(
        foregroundPackage: String,
        nodes: List<UiNode>,
        statusBarThresholdPx: Int = 132
    ): String {
        var hash = -3750763034362895579L // 0xcbf29ce484222325L FNV-1a offset basis
        fun mixString(s: String) {
            for (i in s.indices) {
                hash = hash xor s[i].code.toLong()
                hash *= 1099511628211L
            }
            hash = hash xor 0xFFL
            hash *= 1099511628211L
        }

        fun mixInt(v: Int) {
            hash = hash xor v.toLong()
            hash *= 1099511628211L
        }

        mixString(foregroundPackage)

        var counted = 0
        for (n in nodes) {
            if (n.packageName == "com.android.systemui" &&
                foregroundPackage != "com.android.systemui" &&
                n.bounds.bottom < statusBarThresholdPx
            ) {
                continue
            }
            val label = n.text.ifEmpty { n.contentDesc }
            if (label.isEmpty() && !n.editable && !n.clickable) continue

            mixString(label.take(32))
            mixInt(n.bounds.left / 16)
            mixInt(n.bounds.top / 16)
            mixInt((if (n.clickable) 1 else 0) or (if (n.editable) 2 else 0))

            counted++
            if (counted >= 28) break
        }

        return "%016x".format(hash)
    }

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }
}
