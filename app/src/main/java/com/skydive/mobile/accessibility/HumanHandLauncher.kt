package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.skydive.mobile.core.GlobalActionType
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.UiNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * 100% Pure Human-Hand App Launcher for Android 11–16 across all major OEM launchers
 * (HONOR UniHomeLauncher, Huawei HarmonyOS, Xiaomi HyperOS/MIUI, OPPO ColorOS, vivo OriginOS,
 * Samsung One UI, Google Pixel / AOSP).
 *
 * STRICT ZERO-POPUP CONTRACT:
 * NEVER calls startActivity() from background/UID to launch another app.
 * Opens apps exclusively via human gestures:
 *   Home -> desktop page scan -> desktop folder scan -> pull-down Global Search -> swipe-up App Drawer.
 * If all human-hand strategies fail, returns cleanly to the Home screen with HUMAN_HAND_ICON_NOT_FOUND
 * so the LLM Brain can visually inspect folders/search and tap by hand.
 */
class HumanHandLauncher(
    private val nodeTreeExtractor: NodeTreeExtractor,
    private val gestureExecutor: GestureExecutor,
    private val nativeImeInput: NativeImeInput
) {

    // Caches packageName -> home page offset (0 = main page, +1..+4 = right pages, -1..-2 = left pages)
    private val cachedPageOffsets = ConcurrentHashMap<String, Int>()

    companion object {
        private const val TAG = "HumanHandLauncher"
        private const val MAX_RIGHT_PAGES = 4
        private const val MAX_LEFT_PAGES = 2
        private const val MAX_FOLDERS_TO_INSPECT = 3
        private const val HOME_SETTLE_POLL_MS = 65L
        private const val HOME_SETTLE_MAX_POLLS = 8
        private const val PAGE_SWIPE_DURATION_MS = 210L
        private const val PAGE_SETTLE_DELAY_MS = 270L
        private const val FOLDER_OPEN_DELAY_MS = 390L
        private const val FOLDER_CLOSE_DELAY_MS = 260L
        private const val SEARCH_OPEN_DELAY_MS = 550L
        private const val SEARCH_RESULTS_DELAY_MS = 750L
        private const val LAUNCH_VERIFY_POLL_MS = 100L
        private const val LAUNCH_VERIFY_MAX_POLLS = 24 // 2.4s to allow heavy cold starts (Taobao/WeChat/Bilibili)

        private val COMMON_FOLDER_KEYWORDS = listOf(
            "文件夹", "folder",
            "购物", "社交", "常用", "工具", "生活", "影音", "出行", "系统", "实用工具",
            "办公", "学习", "娱乐", "金融", "理财", "美食", "旅游", "游戏", "效率", "通讯",
            "拍摄", "音乐", "视频", "阅读", "运动", "健康", "其他",
            "shopping", "social", "tools", "utilities", "media", "system", "lifestyle", "finance", "work"
        )
    }

    suspend fun launchApp(
        service: AccessibilityService,
        packageName: String,
        appName: String,
        lastEventPackage: String = ""
    ): Result<String> {
        coroutineContext.ensureActive()
        val ownPkg = service.packageName
        val targetPkg = packageName.trim()
        val displayName = appName.trim().ifEmpty { targetPkg }

        // Step 0: Already in target app -> zero-latency no-op success
        val initialSnapshot = captureFast(service, lastEventPackage)
        if (targetPkg.isNotEmpty() && initialSnapshot.packageName == targetPkg) {
            Log.i(TAG, "HUMAN_ALREADY_FOREGROUND: $targetPkg")
            return Result.success("HUMAN_ALREADY_FOREGROUND:$targetPkg($displayName)")
        }

        // Step 1: Resolve exact on-device icon labels (launcher activity label -> app label -> passed appName)
        val candidateLabels = resolveCandidateIconLabels(service, targetPkg, displayName)
        val searchQuery = candidateLabels.firstOrNull().orEmpty().ifBlank { displayName }
        val homePkg = resolveHomeLauncherPackage(service)

        if (candidateLabels.isEmpty()) {
            goToCleanHomeScreen(service, homePkg, initialSnapshot.packageName)
            return iconNotFoundFailure(displayName)
        }

        Log.i(
            TAG,
            "Starting pure human-hand launch for pkg=$targetPkg labels=$candidateLabels homePkg=$homePkg"
        )
        SkydiveRuntime.overlayFeedback?.showStatus("👆 桌面寻找 $searchQuery…")

        // Step 2: Press GLOBAL_ACTION_HOME like a human thumb
        val homeSnapshot = goToCleanHomeScreen(service, homePkg, initialSnapshot.packageName)
        val launcherPkg = homePkg.ifEmpty {
            homeSnapshot.packageName.takeIf { it.isNotEmpty() && it != ownPkg } ?: ""
        }

        // Step 3: Scan main home page (page 0) for direct icon OR folder whose contentDesc explicitly names target app
        tryTapMatchingIconOnSnapshot(
            service = service,
            snapshot = homeSnapshot,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg,
            pageOffset = 0,
            sourceTag = "HUMAN_TAP_ICON"
        )?.let { return it }

        tryOpenExplicitMatchingFolderOnPage(
            service = service,
            snapshot = homeSnapshot,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg
        )?.let { return it }

        // Step 4A: If we cached a non-zero page offset earlier, jump directly to that page first
        val cachedOffset = if (targetPkg.isNotEmpty()) cachedPageOffsets[targetPkg] else null
        if (cachedOffset != null && cachedOffset != 0) {
            val jumpedSnap = swipeToPageOffset(service, homeSnapshot, cachedOffset, launcherPkg)
            if (jumpedSnap != null) {
                tryTapMatchingIconOnSnapshot(
                    service = service,
                    snapshot = jumpedSnap,
                    candidateLabels = candidateLabels,
                    targetPkg = targetPkg,
                    launcherPkg = launcherPkg,
                    pageOffset = cachedOffset,
                    sourceTag = "HUMAN_TAP_ICON"
                )?.let { return it }
            }
            cachedPageOffsets.remove(targetPkg)
            goToCleanHomeScreen(service, launcherPkg, "")
        }

        // Step 4B: Human swipe through right-side home pages (1..MAX_RIGHT_PAGES)
        var prevHash = homeSnapshot.screenHash
        for (page in 1..MAX_RIGHT_PAGES) {
            coroutineContext.ensureActive()
            swipeHomePage(service, toNextRightPage = true)
            delay(PAGE_SETTLE_DELAY_MS)
            val snap = captureFast(service, launcherPkg)

            if (snap.screenHash == prevHash) break
            if (launcherPkg.isNotEmpty() && snap.packageName.isNotEmpty() && snap.packageName != launcherPkg) {
                break
            }
            prevHash = snap.screenHash

            tryTapMatchingIconOnSnapshot(
                service = service,
                snapshot = snap,
                candidateLabels = candidateLabels,
                targetPkg = targetPkg,
                launcherPkg = launcherPkg,
                pageOffset = page,
                sourceTag = "HUMAN_TAP_ICON"
            )?.let { return it }

            tryOpenExplicitMatchingFolderOnPage(
                service = service,
                snapshot = snap,
                candidateLabels = candidateLabels,
                targetPkg = targetPkg,
                launcherPkg = launcherPkg
            )?.let { return it }
        }

        // Step 4C: Return to page 0 and check left-side home pages (-1..-MAX_LEFT_PAGES)
        val resetHome = goToCleanHomeScreen(service, launcherPkg, "")
        prevHash = resetHome.screenHash
        for (step in 1..MAX_LEFT_PAGES) {
            coroutineContext.ensureActive()
            swipeHomePage(service, toNextRightPage = false)
            delay(PAGE_SETTLE_DELAY_MS)
            val snap = captureFast(service, launcherPkg)

            if (snap.screenHash == prevHash) break
            if (launcherPkg.isNotEmpty() && snap.packageName.isNotEmpty() && snap.packageName != launcherPkg) {
                break
            }
            prevHash = snap.screenHash

            tryTapMatchingIconOnSnapshot(
                service = service,
                snapshot = snap,
                candidateLabels = candidateLabels,
                targetPkg = targetPkg,
                launcherPkg = launcherPkg,
                pageOffset = -step,
                sourceTag = "HUMAN_TAP_ICON"
            )?.let { return it }

            tryOpenExplicitMatchingFolderOnPage(
                service = service,
                snapshot = snap,
                candidateLabels = candidateLabels,
                targetPkg = targetPkg,
                launcherPkg = launcherPkg
            )?.let { return it }
        }

        // Step 4D: Desktop Folder Scanning on Page 0–1 (up to 3 visible folders before Global Search)
        tryOpenMatchingDesktopFolders(
            service = service,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg
        )?.let { return it }

        // Step 5A: Pull-down Desktop Global Search (HONOR / Huawei / Xiaomi / OPPO / vivo)
        val preSearchHome = goToCleanHomeScreen(service, launcherPkg, "")
        tryDesktopGlobalSearch(
            service = service,
            homeSnapshot = preSearchHome,
            searchQuery = searchQuery,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg
        )?.let { return it }

        // Step 5B: Swipe-up App Drawer (Pixel / Samsung One UI / OxygenOS / AOSP / drawer-mode launchers)
        val preDrawerHome = goToCleanHomeScreen(service, launcherPkg, "")
        tryAppDrawerLaunch(
            service = service,
            homeSnapshot = preDrawerHome,
            searchQuery = searchQuery,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg
        )?.let { return it }

        // Step 6: NEVER call startActivity()! Return cleanly to Home screen so the Brain can inspect & tap by hand.
        goToCleanHomeScreen(service, launcherPkg, "")
        Log.w(TAG, "HUMAN_HAND_ICON_NOT_FOUND for $targetPkg ($displayName); staying on Home screen")
        return iconNotFoundFailure(displayName)
    }

    fun clearCache() {
        cachedPageOffsets.clear()
    }

    private fun iconNotFoundFailure(displayName: String): Result<String> {
        return Result.failure(
            IllegalStateException(
                "HUMAN_HAND_ICON_NOT_FOUND: Returned to Home screen — inspect desktop folders/search and tap $displayName by hand (no background startActivity)"
            )
        )
    }

    private suspend fun goToCleanHomeScreen(
        service: AccessibilityService,
        homePkg: String,
        previousPkg: String
    ): ScreenSnapshot {
        gestureExecutor.globalAction(service, GlobalActionType.HOME)
        var snap = captureFast(service, homePkg)
        for (i in 0 until HOME_SETTLE_MAX_POLLS) {
            coroutineContext.ensureActive()
            delay(HOME_SETTLE_POLL_MS)
            snap = captureFast(service, homePkg)
            val onHome = (homePkg.isNotEmpty() && snap.packageName == homePkg) ||
                (homePkg.isEmpty() && snap.packageName.isNotEmpty() && snap.packageName != previousPkg)
            if (onHome && snap.nodes.isNotEmpty() && i >= 2) {
                break
            }
        }
        return snap
    }

    private suspend fun swipeToPageOffset(
        service: AccessibilityService,
        startSnapshot: ScreenSnapshot,
        offset: Int,
        launcherPkg: String
    ): ScreenSnapshot? {
        val toRight = offset > 0
        val count = kotlin.math.abs(offset).coerceAtMost(MAX_RIGHT_PAGES)
        var prevHash = startSnapshot.screenHash
        var current = startSnapshot
        for (i in 0 until count) {
            coroutineContext.ensureActive()
            swipeHomePage(service, toNextRightPage = toRight)
            delay(PAGE_SETTLE_DELAY_MS)
            current = captureFast(service, launcherPkg)
            if (current.screenHash == prevHash) return null
            if (launcherPkg.isNotEmpty() && current.packageName.isNotEmpty() && current.packageName != launcherPkg) {
                return null
            }
            prevHash = current.screenHash
        }
        return current
    }

    private suspend fun swipeHomePage(service: AccessibilityService, toNextRightPage: Boolean) {
        val (w, h) = NodeTreeExtractor.resolveLiveDisplaySize(service)
        // Keep horizontal swipes inside [16%, 84%] so we NEVER trigger Android edge-back gestures
        val startX = if (toNextRightPage) (w * 0.84f).toInt() else (w * 0.16f).toInt()
        val endX = if (toNextRightPage) (w * 0.16f).toInt() else (w * 0.84f).toInt()
        val y = (h * 0.52f).toInt()
        SkydiveRuntime.overlayFeedback?.showSwipe(startX, y, endX, y, "翻页")
        gestureExecutor.swipe(service, startX, y, endX, y, PAGE_SWIPE_DURATION_MS, "launcher_page")
    }

    /**
     * Immediately opens a folder on the current Home page if its contentDesc already explicitly
     * lists one of the target app's candidate labels (e.g. "购物文件夹，含淘宝、京东").
     */
    private suspend fun tryOpenExplicitMatchingFolderOnPage(
        service: AccessibilityService,
        snapshot: ScreenSnapshot,
        candidateLabels: List<String>,
        targetPkg: String,
        launcherPkg: String
    ): Result<String>? {
        val folderNode = findDesktopFolderNodes(snapshot).firstOrNull { node ->
            val combined = "${node.text} ${node.contentDesc}".lowercase(Locale.ROOT)
            candidateLabels.any { lbl -> lbl.length >= 2 && combined.contains(lbl.lowercase(Locale.ROOT)) }
        } ?: return null

        return inspectSingleFolder(service, folderNode, candidateLabels, targetPkg, launcherPkg)
    }

    /**
     * Inspects up to [MAX_FOLDERS_TO_INSPECT] visible desktop folders across Home Page 0–1
     * (tapping folder -> scanning inside -> tapping matching icon -> or pressing BACK to close cleanly).
     */
    private suspend fun tryOpenMatchingDesktopFolders(
        service: AccessibilityService,
        candidateLabels: List<String>,
        targetPkg: String,
        launcherPkg: String
    ): Result<String>? {
        var inspectedCount = 0
        val visitedFolderKeys = HashSet<String>()

        val page0 = goToCleanHomeScreen(service, launcherPkg, "")
        for (pageIdx in 0..1) {
            coroutineContext.ensureActive()
            if (inspectedCount >= MAX_FOLDERS_TO_INSPECT) break

            val pageSnap = if (pageIdx == 0) {
                page0
            } else {
                swipeHomePage(service, toNextRightPage = true)
                delay(PAGE_SETTLE_DELAY_MS)
                val next = captureFast(service, launcherPkg)
                if (next.screenHash == page0.screenHash) break
                if (launcherPkg.isNotEmpty() && next.packageName.isNotEmpty() && next.packageName != launcherPkg) {
                    break
                }
                next
            }

            val folders = findDesktopFolderNodes(pageSnap)
            for (folder in folders) {
                if (inspectedCount >= MAX_FOLDERS_TO_INSPECT) break
                val key = "${pageIdx}:${folder.text}:${folder.contentDesc}:${folder.bounds.centerX / 40}:${folder.bounds.centerY / 40}"
                if (!visitedFolderKeys.add(key)) continue

                inspectedCount++
                inspectSingleFolder(service, folder, candidateLabels, targetPkg, launcherPkg)
                    ?.let { return it }
            }
        }
        return null
    }

    private suspend fun inspectSingleFolder(
        service: AccessibilityService,
        folderNode: UiNode,
        candidateLabels: List<String>,
        targetPkg: String,
        launcherPkg: String
    ): Result<String>? {
        val folderLabel = folderNode.text.ifBlank { folderNode.contentDesc }.take(18).ifBlank { "文件夹" }
        val fx = folderNode.bounds.centerX
        val fy = folderNode.bounds.centerY

        Log.i(TAG, "Inspecting desktop folder '$folderLabel' at ($fx,$fy)")
        SkydiveRuntime.overlayFeedback?.showTap(fx, fy, folderLabel)
        val openRes = gestureExecutor.tap(service, fx, fy, folderLabel)
        if (openRes.isFailure) return null

        delay(FOLDER_OPEN_DELAY_MS)
        val insideSnap = captureFast(service, launcherPkg)

        tryTapMatchingIconOnSnapshot(
            service = service,
            snapshot = insideSnap,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg,
            pageOffset = null,
            sourceTag = "HUMAN_TAP_FOLDER_ICON"
        )?.let { return it }

        // Not in this folder -> press BACK cleanly to close folder
        gestureExecutor.globalAction(service, GlobalActionType.BACK)
        delay(FOLDER_CLOSE_DELAY_MS)
        return null
    }

    private fun findDesktopFolderNodes(snapshot: ScreenSnapshot): List<UiNode> {
        val screenW = snapshot.width.coerceAtLeast(1)
        val screenH = snapshot.height.coerceAtLeast(1)
        val safeTop = (screenH * 0.05f).toInt()
        val safeBottom = (screenH * 0.88f).toInt()

        return snapshot.nodes.filter { node ->
            if (node.editable) return@filter false
            if (node.bounds.top < safeTop || node.bounds.bottom > safeBottom) return@filter false
            if (node.bounds.width > (screenW * 0.55f).toInt() || node.bounds.height > (screenH * 0.35f).toInt()) {
                return@filter false
            }

            val textLow = node.text.trim().lowercase(Locale.ROOT)
            val descLow = node.contentDesc.trim().lowercase(Locale.ROOT)
            val clsLow = node.className.lowercase(Locale.ROOT)
            val idLow = node.viewId.lowercase(Locale.ROOT)

            val explicitFolder = descLow.contains("文件夹") ||
                descLow.contains("folder") ||
                clsLow.contains("folder") ||
                idLow.contains("folder")

            val commonFolderName = COMMON_FOLDER_KEYWORDS.any { kw ->
                textLow == kw || descLow == kw || descLow.startsWith("$kw，") || descLow.startsWith("$kw,")
            }

            explicitFolder || commonFolderName
        }.sortedWith(
            compareByDescending<UiNode> {
                val d = it.contentDesc.lowercase(Locale.ROOT)
                d.contains("文件夹") || d.contains("folder")
            }.thenBy { it.bounds.top }
        )
    }

    private suspend fun tryTapMatchingIconOnSnapshot(
        service: AccessibilityService,
        snapshot: ScreenSnapshot,
        candidateLabels: List<String>,
        targetPkg: String,
        launcherPkg: String,
        pageOffset: Int?,
        sourceTag: String,
        minTopY: Int = 0
    ): Result<String>? {
        val iconNode = findBestIconNode(snapshot, candidateLabels, minTopY) ?: return null
        val matchedLabel = iconNode.text.ifBlank { iconNode.contentDesc }.take(24)
        val cx = iconNode.bounds.centerX

        // In OEM Global Search results, app titles are often non-clickable TextViews right below the app icon tile.
        val cy = if (minTopY > 0 && !iconNode.clickable && iconNode.bounds.height < (snapshot.height * 0.05f).toInt()) {
            (iconNode.bounds.top - (snapshot.height * 0.022f).toInt()).coerceAtLeast(minTopY)
        } else {
            iconNode.bounds.centerY
        }

        Log.i(TAG, "$sourceTag tapping '$matchedLabel' at ($cx,$cy) page=$pageOffset clickable=${iconNode.clickable} for $targetPkg")
        SkydiveRuntime.overlayFeedback?.showTap(cx, cy, matchedLabel)
        val tapRes = gestureExecutor.tap(service, cx, cy, matchedLabel)
        if (tapRes.isFailure) return null

        val launched = verifyAppLeftLauncher(
            service = service,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg,
            searchPkg = snapshot.packageName
        )
        if (launched) {
            if (targetPkg.isNotEmpty() && pageOffset != null) {
                cachedPageOffsets[targetPkg] = pageOffset
            }
            val pageInfo = pageOffset?.let { "@page$it" }.orEmpty()
            Log.i(TAG, "$sourceTag succeeded: $targetPkg ($matchedLabel$pageInfo)")
            return Result.success("$sourceTag:$targetPkg($matchedLabel$pageInfo)")
        }
        return null
    }

    private suspend fun tryDesktopGlobalSearch(
        service: AccessibilityService,
        homeSnapshot: ScreenSnapshot,
        searchQuery: String,
        candidateLabels: List<String>,
        targetPkg: String,
        launcherPkg: String
    ): Result<String>? {
        val (w, h) = NodeTreeExtractor.resolveLiveDisplaySize(service)
        val startX = (w * 0.50f).toInt()
        val startY = (h * 0.34f).toInt()
        val endY = (h * 0.68f).toInt()

        SkydiveRuntime.overlayFeedback?.showSwipe(startX, startY, startX, endY, "桌面搜索")
        gestureExecutor.swipe(service, startX, startY, startX, endY, 220L, "open_global_search")
        delay(SEARCH_OPEN_DELAY_MS)

        var searchSnap = captureFast(service, "")
        if (searchSnap.screenHash == homeSnapshot.screenHash && searchSnap.packageName == homeSnapshot.packageName) {
            return null
        }

        var editNode = findSearchInputNode(searchSnap)
        if (editNode == null) {
            val triggerNode = findSearchTriggerNode(searchSnap)
            if (triggerNode != null) {
                SkydiveRuntime.overlayFeedback?.showTap(
                    triggerNode.bounds.centerX,
                    triggerNode.bounds.centerY,
                    "搜索框"
                )
                gestureExecutor.tap(service, triggerNode.bounds.centerX, triggerNode.bounds.centerY, "search_bar")
                delay(320L)
                searchSnap = captureFast(service, "")
                editNode = findSearchInputNode(searchSnap)
            }
        }
        if (editNode == null) return null

        SkydiveRuntime.overlayFeedback?.showStatus("🔍 桌面搜索 $searchQuery")
        // submit = false keeps OEM Global Search on the local App Icon row instead of triggering a browser web search
        val inputRes = nativeImeInput.inputText(
            service = service,
            text = searchQuery,
            submit = false,
            targetNodeHint = editNode,
            gestureExecutor = gestureExecutor
        )
        if (inputRes.isFailure) return null

        delay(SEARCH_RESULTS_DELAY_MS)
        val resultsSnap = captureFast(service, "")
        val minResultY = editNode.bounds.bottom + 8

        tryTapMatchingIconOnSnapshot(
            service = service,
            snapshot = resultsSnap,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg,
            pageOffset = null,
            sourceTag = "HUMAN_GLOBAL_SEARCH",
            minTopY = minResultY
        )?.let { return it }

        // Some OEM global search UIs render an explicit "打开" / "Open" button next to the matched app card
        val openBtn = resultsSnap.nodes.firstOrNull { n ->
            !n.editable &&
                n.bounds.top >= minResultY &&
                n.bounds.bottom < (resultsSnap.height * 0.65f).toInt() &&
                (n.text.equals("打开", true) || n.text.equals("Open", true))
        }
        if (openBtn != null) {
            SkydiveRuntime.overlayFeedback?.showTap(openBtn.bounds.centerX, openBtn.bounds.centerY, "打开")
            gestureExecutor.tap(service, openBtn.bounds.centerX, openBtn.bounds.centerY, "打开")
            if (verifyAppLeftLauncher(service, targetPkg, launcherPkg, resultsSnap.packageName)) {
                Log.i(TAG, "HUMAN_GLOBAL_SEARCH succeeded via 打开 button: $targetPkg")
                return Result.success("HUMAN_GLOBAL_SEARCH:$targetPkg($searchQuery)")
            }
        }

        return null
    }

    private suspend fun tryAppDrawerLaunch(
        service: AccessibilityService,
        homeSnapshot: ScreenSnapshot,
        searchQuery: String,
        candidateLabels: List<String>,
        targetPkg: String,
        launcherPkg: String
    ): Result<String>? {
        val (w, h) = NodeTreeExtractor.resolveLiveDisplaySize(service)
        val startX = (w * 0.50f).toInt()
        val startY = (h * 0.82f).toInt()
        val endY = (h * 0.30f).toInt()

        SkydiveRuntime.overlayFeedback?.showSwipe(startX, startY, startX, endY, "应用抽屉")
        gestureExecutor.swipe(service, startX, startY, startX, endY, 220L, "open_app_drawer")
        delay(380L)

        var drawerSnap = captureFast(service, launcherPkg)
        if (drawerSnap.screenHash == homeSnapshot.screenHash) {
            return null
        }

        // 1. Direct visible icon match inside App Drawer
        tryTapMatchingIconOnSnapshot(
            service = service,
            snapshot = drawerSnap,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg,
            pageOffset = null,
            sourceTag = "HUMAN_APP_DRAWER"
        )?.let { return it }

        // 2. App Drawer search bar (Pixel / Samsung One UI / OxygenOS / MIUI drawer)
        var editNode = findSearchInputNode(drawerSnap)
        if (editNode == null) {
            val trigger = findSearchTriggerNode(drawerSnap)
            if (trigger != null) {
                SkydiveRuntime.overlayFeedback?.showTap(trigger.bounds.centerX, trigger.bounds.centerY, "搜索应用")
                gestureExecutor.tap(service, trigger.bounds.centerX, trigger.bounds.centerY, "drawer_search")
                delay(300L)
                drawerSnap = captureFast(service, launcherPkg)
                editNode = findSearchInputNode(drawerSnap)
            }
        }
        if (editNode == null) return null

        val inputRes = nativeImeInput.inputText(
            service = service,
            text = searchQuery,
            submit = false,
            targetNodeHint = editNode,
            gestureExecutor = gestureExecutor
        )
        if (inputRes.isFailure) return null

        delay(SEARCH_RESULTS_DELAY_MS)
        val resultsSnap = captureFast(service, launcherPkg)
        val minResultY = editNode.bounds.bottom + 8

        return tryTapMatchingIconOnSnapshot(
            service = service,
            snapshot = resultsSnap,
            candidateLabels = candidateLabels,
            targetPkg = targetPkg,
            launcherPkg = launcherPkg,
            pageOffset = null,
            sourceTag = "HUMAN_GLOBAL_SEARCH",
            minTopY = minResultY
        )
    }

    /**
     * Polls up to 2.4s (24 x 100ms) using both direct rootInActiveWindow.packageName and live NodeTreeExtractor
     * so cold-starting heavy apps (Taobao/WeChat/Meituan/Bilibili) never trigger a false launch timeout.
     */
    private suspend fun verifyAppLeftLauncher(
        service: AccessibilityService,
        targetPkg: String,
        launcherPkg: String,
        searchPkg: String
    ): Boolean {
        val ownPkg = service.packageName
        for (i in 0 until LAUNCH_VERIFY_MAX_POLLS) {
            coroutineContext.ensureActive()
            delay(LAUNCH_VERIFY_POLL_MS)

            // Fast direct active-window check first
            val directPkg = runCatching {
                val root = service.rootInActiveWindow
                val pkg = root?.packageName?.toString().orEmpty()
                if (root != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    runCatching { root.recycle() }
                }
                pkg
            }.getOrDefault("")

            if (isTargetLaunchedPackage(directPkg, targetPkg, launcherPkg, searchPkg, ownPkg)) {
                return true
            }

            // Full window-tree check (handles overlays/splash windows)
            val snap = captureFast(service, "")
            if (isTargetLaunchedPackage(snap.packageName, targetPkg, launcherPkg, searchPkg, ownPkg)) {
                return true
            }
        }
        return false
    }

    private fun isTargetLaunchedPackage(
        curPkg: String,
        targetPkg: String,
        launcherPkg: String,
        searchPkg: String,
        ownPkg: String
    ): Boolean {
        if (curPkg.isEmpty()) return false
        if (targetPkg.isNotEmpty() && curPkg == targetPkg) return true
        return curPkg != launcherPkg &&
            curPkg != searchPkg &&
            curPkg != ownPkg &&
            curPkg != "com.android.systemui"
    }

    private fun findBestIconNode(
        snapshot: ScreenSnapshot,
        candidateLabels: List<String>,
        minTopY: Int = 0
    ): UiNode? {
        if (snapshot.nodes.isEmpty() || candidateLabels.isEmpty()) return null
        val screenW = snapshot.width.coerceAtLeast(1)
        val screenH = snapshot.height.coerceAtLeast(1)
        val statusBarSafeTop = (screenH * 0.04f).toInt()
        val effectiveMinTop = maxOf(minTopY, statusBarSafeTop)

        var bestNode: UiNode? = null
        var bestScore = Int.MIN_VALUE

        for (node in snapshot.nodes) {
            if (node.editable) continue
            if (node.bounds.top < effectiveMinTop) continue
            if (node.bounds.width > (screenW * 0.65f).toInt() && node.bounds.height > (screenH * 0.25f).toInt()) {
                continue
            }

            val rawText = node.text.trim()
            val rawDesc = node.contentDesc.trim()
            if (rawText.isEmpty() && rawDesc.isEmpty()) continue

            if (minTopY > 0 && (rawText.startsWith("搜索") || rawText.contains("去浏览器"))) {
                continue
            }

            val matchScore = scoreIconMatch(rawText, rawDesc, candidateLabels)
            if (matchScore <= 0) continue

            var totalScore = matchScore
            if (node.clickable) totalScore += 18
            val isIconSized = node.bounds.width <= (screenW * 0.36f).toInt() &&
                node.bounds.height <= (screenH * 0.20f).toInt()
            if (isIconSized) totalScore += 25
            if (minTopY > 0 && node.bounds.top < (screenH * 0.55f).toInt()) totalScore += 12

            if (totalScore > bestScore) {
                bestScore = totalScore
                bestNode = node
            }
        }
        return bestNode
    }

    private fun scoreIconMatch(text: String, desc: String, labels: List<String>): Int {
        var best = 0
        for ((idx, label) in labels.withIndex()) {
            val priorityBoost = (labels.size - idx).coerceAtMost(8) * 3
            val lLow = label.lowercase(Locale.ROOT)
            val tLow = text.lowercase(Locale.ROOT)
            val dLow = desc.lowercase(Locale.ROOT)

            if (tLow == lLow || dLow == lLow) {
                best = maxOf(best, 100 + priorityBoost)
                continue
            }

            if (matchesDecoratedIconLabel(tLow, lLow) || matchesDecoratedIconLabel(dLow, lLow)) {
                best = maxOf(best, 88 + priorityBoost)
                continue
            }

            if (lLow.length >= 2) {
                if (tLow.isNotEmpty() && tLow.length <= lLow.length + 6 && tLow.startsWith(lLow)) {
                    best = maxOf(best, 62 + priorityBoost)
                } else if (dLow.isNotEmpty() && dLow.length <= lLow.length + 8 && dLow.startsWith(lLow)) {
                    best = maxOf(best, 56 + priorityBoost)
                }
            }
        }
        return best
    }

    private fun matchesDecoratedIconLabel(actual: String, target: String): Boolean {
        if (actual.length <= target.length || !actual.startsWith(target)) return false
        val sep = actual[target.length]
        return sep == ',' || sep == '，' || sep == ' ' || sep == '(' || sep == '（' ||
            sep == ':' || sep == '：' || sep == '\n'
    }

    private fun findSearchInputNode(snapshot: ScreenSnapshot): UiNode? {
        return snapshot.nodes.firstOrNull { node ->
            node.editable && node.bounds.top < (snapshot.height * 0.45f).toInt()
        } ?: snapshot.nodes.firstOrNull { it.editable }
    }

    private fun findSearchTriggerNode(snapshot: ScreenSnapshot): UiNode? {
        val maxY = (snapshot.height * 0.40f).toInt()
        return snapshot.nodes.firstOrNull { n ->
            n.bounds.top < maxY && (
                n.text.contains("搜索", true) ||
                    n.contentDesc.contains("搜索", true) ||
                    n.text.contains("search", true) ||
                    n.contentDesc.contains("search", true) ||
                    n.viewId.contains("search", true)
                )
        }
    }

    private fun resolveCandidateIconLabels(
        service: AccessibilityService,
        packageName: String,
        appName: String
    ): List<String> {
        val labels = LinkedHashSet<String>()
        val pm = service.packageManager

        fun addLabel(raw: String?) {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return
            labels.add(clean)
            if (clean.startsWith("手机") && clean.length >= 4) {
                labels.add(clean.removePrefix("手机"))
            }
            if (clean.endsWith("App", ignoreCase = true) && clean.length >= 5) {
                labels.add(clean.dropLast(3).trim())
            }
        }

        if (packageName.isNotEmpty()) {
            runCatching {
                val queryIntent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setPackage(packageName)
                val activities = queryActivitiesCompat(pm, queryIntent)
                for (info in activities) {
                    addLabel(info.loadLabel(pm)?.toString())
                }
            }

            runCatching {
                val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Api33LauncherHelper.getApplicationInfo(pm, packageName)
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(packageName, 0)
                }
                addLabel(pm.getApplicationLabel(appInfo)?.toString())
            }
        }

        if (appName.isNotEmpty()) {
            addLabel(appName)
            if (appName.contains('/')) {
                appName.split('/').forEach { addLabel(it) }
            }
        }

        return labels.toList()
    }

    private fun resolveHomeLauncherPackage(service: AccessibilityService): String {
        return runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Api33LauncherHelper.resolveActivity(service.packageManager, homeIntent)
            } else {
                @Suppress("DEPRECATION")
                service.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolved?.activityInfo?.packageName.orEmpty()
        }.getOrDefault("")
    }

    private suspend fun captureFast(
        service: AccessibilityService,
        lastEventPackage: String
    ): ScreenSnapshot = withContext(Dispatchers.Default) {
        nodeTreeExtractor.extract(service, lastEventPackage = lastEventPackage)
    }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Api33LauncherHelper.queryIntentActivities(pm, intent)
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }
        }.getOrDefault(emptyList())
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33LauncherHelper {
        fun queryIntentActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> {
            return pm.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
            )
        }

        fun resolveActivity(pm: PackageManager, intent: Intent): ResolveInfo? {
            return pm.resolveActivity(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        }

        fun getApplicationInfo(pm: PackageManager, packageName: String) =
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
    }
}
