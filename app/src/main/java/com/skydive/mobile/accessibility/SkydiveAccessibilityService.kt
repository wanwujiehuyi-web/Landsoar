package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import com.skydive.mobile.core.AgentAction
import com.skydive.mobile.core.DeviceController
import com.skydive.mobile.core.ScreenSnapshot
import com.skydive.mobile.core.SkydiveRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Core Android AccessibilityService implementing [DeviceController] for Landsoar.
 * Provides sub-15ms UI tree extraction, smooth gesture execution with overscroll braking,
 * three-tier native bilingual IME text input, rate-limited screenshots with FLAG_SECURE detection,
 * and pre-action freshness gating.
 */
class SkydiveAccessibilityService : AccessibilityService(), DeviceController {

    private val connected = AtomicBoolean(false)
    private val nodeTreeExtractor = NodeTreeExtractor()
    private val gestureExecutor = GestureExecutor()
    private val nativeImeInput = NativeImeInput()
    private val screenCaptureHelper = ScreenCaptureHelper()
    private val freshActionGate = FreshActionGate(nodeTreeExtractor)
    private val humanHandLauncher = HumanHandLauncher(nodeTreeExtractor, gestureExecutor, nativeImeInput)

    @Volatile
    private var currentPackageName: String = ""

    @Volatile
    private var currentActivityName: String = ""

    @Volatile
    private var lastSnapshot: ScreenSnapshot? = null

    @Volatile
    private var cachedInstalledApps: List<Pair<String, String>> = emptyList()

    @Volatile
    private var cachedAppsTimestampMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        SkydiveRuntime.init(applicationContext)
        connected.set(true)
        instance = this
        // Must set connected=true BEFORE assigning SkydiveRuntime.deviceController
        SkydiveRuntime.deviceController = this
        SkydiveRuntime.updateAccessibilityConnected(true)
        Log.i(TAG, "SkydiveAccessibilityService connected (API ${Build.VERSION.SDK_INT})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()?.trim().orEmpty()
            val cls = event.className?.toString()?.trim().orEmpty()
            if (pkg.isNotEmpty() &&
                pkg != packageName &&
                pkg != "com.android.systemui" &&
                !cls.startsWith("android.widget.") &&
                !cls.startsWith("android.view.")
            ) {
                currentPackageName = pkg
                if (cls.isNotEmpty()) {
                    currentActivityName = cls
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "SkydiveAccessibilityService interrupted by system")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        detachFromRuntime("onUnbind")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        detachFromRuntime("onDestroy")
        screenCaptureHelper.shutdown()
        humanHandLauncher.clearCache()
        lastSnapshot = null
        cachedInstalledApps = emptyList()
        super.onDestroy()
    }

    private fun detachFromRuntime(reason: String) {
        val wasConnected = connected.getAndSet(false)
        if (instance === this) {
            instance = null
        }
        if (SkydiveRuntime.deviceController === this) {
            SkydiveRuntime.deviceController = null
        }
        SkydiveRuntime.updateAccessibilityConnected(false)
        if (wasConnected) {
            Log.i(TAG, "SkydiveAccessibilityService detached ($reason)")
        }
    }

    override fun isConnected(): Boolean = connected.get()

    override suspend fun captureSnapshot(includeScreenshot: Boolean): ScreenSnapshot {
        if (!isConnected()) {
            val (w, h) = nodeTreeExtractor.getScreenSize(this)
            return ScreenSnapshot(
                packageName = "",
                activityName = "",
                width = w,
                height = h,
                nodes = emptyList(),
                screenHash = "",
                timestampMs = System.currentTimeMillis(),
                isSecureScreen = false,
                screenshotBase64 = null
            )
        }

        val baseSnapshot = withContext(Dispatchers.Default) {
            nodeTreeExtractor.extract(
                service = this@SkydiveAccessibilityService,
                lastEventPackage = currentPackageName,
                lastActivityName = currentActivityName
            )
        }

        val finalSnapshot = if (includeScreenshot) {
            val capture = screenCaptureHelper.capture(this, baseSnapshot.screenHash)
            baseSnapshot.copy(
                isSecureScreen = capture.isSecureScreen,
                screenshotBase64 = capture.base64Jpeg
            )
        } else {
            baseSnapshot
        }

        lastSnapshot = finalSnapshot
        return finalSnapshot
    }

    override suspend fun execute(
        action: AgentAction,
        expectedScreenHash: String?
    ): Result<String> {
        if (!isConnected()) {
            return Result.failure(IllegalStateException("accessibility_not_connected"))
        }

        // FreshActionGate protects coordinate-based gestures against stale screens
        val gateResult = freshActionGate.verifyBeforeAction(
            service = this,
            action = action,
            expectedScreenHash = expectedScreenHash,
            lastEventPackage = currentPackageName
        )
        if (gateResult.isFailure) {
            return Result.failure(
                gateResult.exceptionOrNull()
                    ?: IllegalStateException("stale_screen: screen changed before action")
            )
        }

        return when (action) {
            is AgentAction.Tap -> {
                gestureExecutor.tap(this, action.x, action.y, action.label)
            }
            is AgentAction.LongPress -> {
                gestureExecutor.longPress(this, action.x, action.y, action.durationMs, action.label)
            }
            is AgentAction.Swipe -> {
                gestureExecutor.swipe(
                    service = this,
                    startX = action.startX,
                    startY = action.startY,
                    endX = action.endX,
                    endY = action.endY,
                    durationMs = action.durationMs,
                    label = action.label
                )
            }
            is AgentAction.InputText -> {
                val targetNode = action.targetNodeIndex?.let { idx ->
                    lastSnapshot?.nodes?.firstOrNull { it.index == idx }
                }
                nativeImeInput.inputText(
                    service = this,
                    text = action.text,
                    submit = action.submit,
                    targetNodeHint = targetNode,
                    gestureExecutor = gestureExecutor
                )
            }
            is AgentAction.LaunchApp -> {
                // Primary human-hand launcher: Home -> scan desktop icons -> Global Search / Drawer -> intent fallback
                humanHandLauncher.launchApp(
                    service = this,
                    packageName = action.packageName,
                    appName = action.appName,
                    lastEventPackage = currentPackageName
                )
            }
            is AgentAction.OpenDeepLink -> {
                gestureExecutor.openDeepLink(this, action.uri, action.label, action.fallbackPackage)
            }
            is AgentAction.GlobalAction -> {
                gestureExecutor.globalAction(this, action.type)
            }
            is AgentAction.Wait -> {
                val waitMs = action.durationMs.coerceIn(50L, 10_000L)
                delay(waitMs)
                Result.success("wait:${waitMs}ms")
            }
            is AgentAction.Speak -> {
                Result.success("speak:${action.text.take(40)}")
            }
            is AgentAction.SwitchBrain -> {
                Result.success("switch_brain:${action.targetType.name}")
            }
            is AgentAction.Done -> {
                Result.success("done:${action.summary.take(60)}")
            }
            is AgentAction.NeedConfirmation -> {
                Result.success("need_confirmation:${action.reason.take(60)}")
            }
        }
    }

    override fun getInstalledApps(): List<Pair<String, String>> {
        val now = SystemClock.elapsedRealtime()
        val cached = cachedInstalledApps
        if (cached.isNotEmpty() && (now - cachedAppsTimestampMs) < APPS_CACHE_TTL_MS) {
            return cached
        }

        val apps = runCatching {
            val pm = packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Api33QueryHelper.queryLauncherActivities(pm, mainIntent)
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
            }
            resolved.mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.trim() ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                pkg to label
            }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
        }.getOrElse { err ->
            Log.w(TAG, "Failed to query installed apps: ${err.message}")
            cached
        }

        if (apps.isNotEmpty()) {
            cachedInstalledApps = apps
            cachedAppsTimestampMs = now
        }
        return apps
    }

    companion object {
        private const val TAG = "SkydiveA11yService"
        private const val APPS_CACHE_TTL_MS = 30_000L

        @Volatile
        var instance: SkydiveAccessibilityService? = null
            private set
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33QueryHelper {
        fun queryLauncherActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> {
            return pm.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
            )
        }
    }
}
