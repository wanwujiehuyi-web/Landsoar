package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import androidx.annotation.RequiresApi
import com.skydive.mobile.core.GlobalActionType
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.hypot

/**
 * Cross-OEM millisecond-responsive Accessibility gesture & intent executor (Android 11–16 / API 30–36).
 * - Always reads live display dimensions (rotation & foldable safe) and clamps points to [1, w-1] x [1, h-1]
 * - Two-phase StrokeDescription.continueStroke deceleration brake on swipes prevents overscroll inertia
 * - Wraps gesture callbacks in NonCancellable so cancellation never leaves a stuck virtual finger
 * - Supports generic Android intent actions (android.settings.*, android.intent.action.*, android.media.action.*,
 *   CATEGORY_APP_*) and fuzzy launcher fallback when vendor package names differ across OEMs
 */
class GestureExecutor {

    private val gestureMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val TAP_MIN_DURATION_MS = 55L
        private const val TAP_MAX_DURATION_MS = 85L
        private const val TAP_JITTER_PX = 2
        private const val MIN_LONG_PRESS_MS = 300L
        private const val MAX_LONG_PRESS_MS = 3000L
        private const val MIN_SWIPE_MS = 140L
        private const val MAX_SWIPE_MS = 2500L
        private const val CALLBACK_TIMEOUT_MARGIN_MS = 1500L
    }

    private fun clampPoint(context: Context, x: Int, y: Int): Pair<Float, Float> {
        val (w, h) = NodeTreeExtractor.resolveLiveDisplaySize(context)
        val cx = x.coerceIn(1, (w - 1).coerceAtLeast(1)).toFloat()
        val cy = y.coerceIn(1, (h - 1).coerceAtLeast(1)).toFloat()
        return cx to cy
    }

    suspend fun tap(
        service: AccessibilityService,
        x: Int,
        y: Int,
        label: String = ""
    ): Result<String> {
        coroutineContext.ensureActive()
        val rng = ThreadLocalRandom.current()
        // Subtle natural human finger realism: ±2px micro-jitter within bounds, 55–85ms press duration
        val jitterX = rng.nextInt(-TAP_JITTER_PX, TAP_JITTER_PX + 1)
        val jitterY = rng.nextInt(-TAP_JITTER_PX, TAP_JITTER_PX + 1)
        val (cx, cy) = clampPoint(service, x + jitterX, y + jitterY)
        val pressDuration = rng.nextLong(TAP_MIN_DURATION_MS, TAP_MAX_DURATION_MS + 1)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, pressDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        return gestureMutex.withLock {
            val res = dispatchSingleStrokeSafe(service, gesture, pressDuration)
            res.map { "tap(${cx.toInt()},${cy.toInt()},${pressDuration}ms)${if (label.isNotBlank()) ":$label" else ""}" }
        }
    }

    suspend fun longPress(
        service: AccessibilityService,
        x: Int,
        y: Int,
        durationMs: Long = 600L,
        label: String = ""
    ): Result<String> {
        coroutineContext.ensureActive()
        val (cx, cy) = clampPoint(service, x, y)
        val clampedDuration = durationMs.coerceIn(MIN_LONG_PRESS_MS, MAX_LONG_PRESS_MS)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        return gestureMutex.withLock {
            val res = dispatchSingleStrokeSafe(service, gesture, clampedDuration)
            res.map { "long_press(${cx.toInt()},${cy.toInt()},${clampedDuration}ms)${if (label.isNotBlank()) ":$label" else ""}" }
        }
    }

    /**
     * Two-phase swipe with smooth end-of-stroke deceleration brake so Android VelocityTracker
     * does not trigger unwanted fling overscroll inertia.
     */
    suspend fun swipe(
        service: AccessibilityService,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long = 320L,
        label: String = ""
    ): Result<String> {
        coroutineContext.ensureActive()
        val (sx, sy) = clampPoint(service, startX, startY)
        val (ex, ey) = clampPoint(service, endX, endY)
        val totalDuration = durationMs.coerceIn(MIN_SWIPE_MS, MAX_SWIPE_MS)
        val dist = hypot((ex - sx).toDouble(), (ey - sy).toDouble())

        return gestureMutex.withLock {
            val result = if (dist < 16.0) {
                val path = Path().apply {
                    moveTo(sx, sy)
                    lineTo(ex, ey)
                }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, totalDuration))
                    .build()
                dispatchSingleStrokeSafe(service, gesture, totalDuration)
            } else {
                val brakeFrac = 0.94f
                val midX = sx + (ex - sx) * brakeFrac
                val midY = sy + (ey - sy) * brakeFrac

                val brakeDuration = (totalDuration * 0.24f).toLong().coerceIn(65L, 130L)
                val mainDuration = (totalDuration - brakeDuration).coerceAtLeast(80L)

                // Subtle natural human thumb arc on Phase 1 (quadratic Bezier bowed <= 18px)
                val rng = ThreadLocalRandom.current()
                val arcDir = if (rng.nextBoolean()) 1f else -1f
                val arcOffset = (dist.toFloat() * 0.032f).coerceIn(3f, 18f) * arcDir
                val dxNorm = (midX - sx) / dist.toFloat()
                val dyNorm = (midY - sy) / dist.toFloat()
                val rawCtrlX = (sx + midX) * 0.5f - dyNorm * arcOffset
                val rawCtrlY = (sy + midY) * 0.5f + dxNorm * arcOffset
                val (ctrlX, ctrlY) = clampPoint(service, rawCtrlX.toInt(), rawCtrlY.toInt())

                val movePath = Path().apply {
                    moveTo(sx, sy)
                    quadTo(ctrlX, ctrlY, midX, midY)
                }
                val brakePath = Path().apply {
                    moveTo(midX, midY)
                    lineTo(ex, ey)
                }

                val stroke1 = GestureDescription.StrokeDescription(
                    movePath,
                    0L,
                    mainDuration,
                    /* willContinue = */ true
                )
                val stroke2 = stroke1.continueStroke(
                    brakePath,
                    0L,
                    brakeDuration,
                    /* willContinue = */ false
                )

                val gesture1 = GestureDescription.Builder().addStroke(stroke1).build()
                val gesture2 = GestureDescription.Builder().addStroke(stroke2).build()

                withContext(NonCancellable) {
                    val phase1 = dispatchRawGesture(service, gesture1, mainDuration)
                    if (phase1.isSuccess) {
                        dispatchRawGesture(service, gesture2, brakeDuration)
                    } else {
                        phase1
                    }
                }
            }

            coroutineContext.ensureActive()

            result.map {
                "swipe(${sx.toInt()},${sy.toInt()}->${ex.toInt()},${ey.toInt()},${totalDuration}ms)" +
                    if (label.isNotBlank()) ":$label" else ""
            }
        }
    }

    private suspend fun dispatchSingleStrokeSafe(
        service: AccessibilityService,
        gesture: GestureDescription,
        expectedDurationMs: Long
    ): Result<Unit> {
        val outcome = withContext(NonCancellable) {
            dispatchRawGesture(service, gesture, expectedDurationMs)
        }
        coroutineContext.ensureActive()
        return outcome
    }

    private suspend fun dispatchRawGesture(
        service: AccessibilityService,
        gesture: GestureDescription,
        expectedDurationMs: Long
    ): Result<Unit> = suspendCoroutine { cont ->
        val settled = AtomicBoolean(false)

        val timeoutRunnable = Runnable {
            if (settled.compareAndSet(false, true)) {
                cont.resume(Result.failure(IllegalStateException("gesture_timeout after ${expectedDurationMs}ms")))
            }
        }

        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.removeCallbacks(timeoutRunnable)
                if (settled.compareAndSet(false, true)) {
                    cont.resume(Result.success(Unit))
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.removeCallbacks(timeoutRunnable)
                if (settled.compareAndSet(false, true)) {
                    cont.resume(Result.failure(IllegalStateException("gesture_cancelled_by_system")))
                }
            }
        }

        mainHandler.postDelayed(timeoutRunnable, expectedDurationMs + CALLBACK_TIMEOUT_MARGIN_MS)

        val dispatched = try {
            service.dispatchGesture(gesture, callback, mainHandler)
        } catch (t: Throwable) {
            mainHandler.removeCallbacks(timeoutRunnable)
            if (settled.compareAndSet(false, true)) {
                cont.resume(Result.failure(t))
            }
            return@suspendCoroutine
        }

        if (!dispatched) {
            mainHandler.removeCallbacks(timeoutRunnable)
            if (settled.compareAndSet(false, true)) {
                cont.resume(Result.failure(IllegalStateException("dispatchGesture returned false")))
            }
        }
    }

    fun globalAction(service: AccessibilityService, type: GlobalActionType): Result<String> {
        val actionId = when (type) {
            GlobalActionType.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalActionType.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalActionType.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalActionType.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            GlobalActionType.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            GlobalActionType.LOCK_SCREEN -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
        }
        val ok = runCatching { service.performGlobalAction(actionId) }.getOrDefault(false)
        return if (ok) {
            Result.success("global_action:${type.name}")
        } else {
            Result.failure(IllegalStateException("performGlobalAction(${type.name}) returned false"))
        }
    }

    /**
     * Launches an app by packageName with multi-OEM fallback:
     * 1. Direct package launch (or launcher query)
     * 2. Generic Android Intent action / CATEGORY_APP_* fallback when a vendor package differs across OEMs
     * 3. Installed launcher label match on appName
     */
    fun launchApp(
        service: AccessibilityService,
        packageName: String,
        appName: String
    ): Result<String> {
        val pm = service.packageManager

        // 0. Prefer standard Settings.ACTION_SETTINGS for com.android.settings (MagicOS/HarmonyOS/MIUI
        //    often ignore getLaunchIntentForPackage("com.android.settings") from AccessibilityService)
        if (packageName.equals("com.android.settings", ignoreCase = true)) {
            val settingsIntent = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            val res = runCatching {
                service.startActivity(settingsIntent)
                "launch_settings_action:${Settings.ACTION_SETTINGS}($appName)"
            }
            if (res.isSuccess) return res
        }

        // 1. Direct package launch if installed on this device
        if (packageName.isNotBlank()) {
            val directIntent = resolveLaunchIntentForPackage(pm, packageName)
            if (directIntent != null) {
                directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                val res = runCatching {
                    service.startActivity(directIntent)
                    "launch_app:$packageName($appName)"
                }
                if (res.isSuccess) return res
            }
        }

        // 2. Generic standard Android system intent fallback (works across Xiaomi/Huawei/HONOR/OPPO/vivo/Samsung/Pixel)
        val genericIntent = buildGenericSystemAppIntent(packageName, appName)
        if (genericIntent != null) {
            genericIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val res = runCatching {
                service.startActivity(genericIntent)
                "launch_generic_intent:${genericIntent.action ?: genericIntent.selector?.categories?.firstOrNull()}($appName)"
            }
            if (res.isSuccess) return res
        }

        // 3. Fuzzy launcher label match across installed apps on this device
        if (appName.isNotBlank()) {
            val fuzzyPkg = findInstalledPackageByLabel(pm, appName)
            if (fuzzyPkg != null) {
                val fuzzyIntent = resolveLaunchIntentForPackage(pm, fuzzyPkg)
                if (fuzzyIntent != null) {
                    fuzzyIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                    val res = runCatching {
                        service.startActivity(fuzzyIntent)
                        "launch_app_matched:$fuzzyPkg($appName)"
                    }
                    if (res.isSuccess) return res
                }
            }
        }

        return Result.failure(
            ActivityNotFoundException("App not installed or no handler found: $appName ($packageName)")
        )
    }

    /**
     * Opens deep links, generic Android actions (`android.settings.*`, `android.intent.action.*`,
     * `android.media.action.*`), `CATEGORY_APP_*` selectors, `intent:` URIs, or standard URI schemes,
     * with resilient fallback to [fallbackPackage] or Settings root across all OEMs.
     */
    fun openDeepLink(
        service: AccessibilityService,
        uri: String,
        label: String,
        fallbackPackage: String? = null
    ): Result<String> {
        val trimmed = uri.trim()
        if (trimmed.isEmpty()) {
            return if (!fallbackPackage.isNullOrBlank()) {
                launchApp(service, fallbackPackage, label)
            } else {
                Result.failure(IllegalArgumentException("open_deep_link: empty uri"))
            }
        }

        val intent = runCatching {
            parseTargetIntent(trimmed).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }.getOrElse { err ->
            return if (!fallbackPackage.isNullOrBlank()) {
                launchApp(service, fallbackPackage, label)
                    .map { "deeplink_parse_fallback:$it" }
            } else {
                Result.failure(err)
            }
        }

        val directLaunch = runCatching {
            service.startActivity(intent)
            "open_deep_link:$trimmed${if (label.isNotBlank()) "($label)" else ""}"
        }
        if (directLaunch.isSuccess) return directLaunch

        // Fallback 1: explicit fallbackPackage (with launchApp's own cross-OEM generic fallback!)
        if (!fallbackPackage.isNullOrBlank()) {
            val fallback = launchApp(service, fallbackPackage, label)
            if (fallback.isSuccess) {
                return fallback.map { "deeplink_fallback:$it" }
            }
        }

        // Fallback 2: if an OEM removed/renamed a specific Settings sub-activity, open top-level Settings
        if (trimmed.startsWith("android.settings.", ignoreCase = true)) {
            val rootSettings = runCatching {
                service.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                "deeplink_settings_root_fallback:$trimmed"
            }
            if (rootSettings.isSuccess) return rootSettings
        }

        // Fallback 3: infer generic system app intent from label when no fallbackPackage was provided
        if (label.isNotBlank()) {
            val generic = buildGenericSystemAppIntent("", label)
            if (generic != null) {
                val res = runCatching {
                    service.startActivity(generic.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "deeplink_generic_fallback:$label"
                }
                if (res.isSuccess) return res
            }
        }

        return directLaunch
    }

    private fun parseTargetIntent(raw: String): Intent {
        // 1. Standard Android intent:#Intent;...;end URI
        if (raw.startsWith("intent:", ignoreCase = true)) {
            return Intent.parseUri(raw, Intent.URI_INTENT_SCHEME)
        }

        // 2. Category selector: "android.intent.category.APP_*", "CATEGORY_APP_*", or "category:..."
        val normalizedCategory = resolveAppCategory(raw)
        if (normalizedCategory != null) {
            return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, normalizedCategory)
        }

        // 3. Generic Android action strings (Settings, Dial, Camera, Alarm, Media, Downloads, etc.)
        if (raw.startsWith("android.settings.", ignoreCase = true) ||
            raw.startsWith("android.intent.action.", ignoreCase = true) ||
            raw.startsWith("android.media.action.", ignoreCase = true) ||
            raw.startsWith("android.provider.", ignoreCase = true)
        ) {
            return Intent(raw)
        }

        // 4. Standard URI scheme (https://, bilibili://, weixin://, alipays://, tel:, sms:, geo:, etc.)
        return Intent(Intent.ACTION_VIEW, Uri.parse(raw))
    }

    private fun resolveAppCategory(raw: String): String? {
        val cleaned = raw.removePrefix("category:").trim()
        if (cleaned.startsWith("android.intent.category.APP_", ignoreCase = false)) {
            return cleaned
        }
        return when (cleaned.uppercase(Locale.ROOT)) {
            "CATEGORY_APP_BROWSER" -> Intent.CATEGORY_APP_BROWSER
            "CATEGORY_APP_CALCULATOR" -> Intent.CATEGORY_APP_CALCULATOR
            "CATEGORY_APP_CALENDAR" -> Intent.CATEGORY_APP_CALENDAR
            "CATEGORY_APP_CONTACTS" -> Intent.CATEGORY_APP_CONTACTS
            "CATEGORY_APP_EMAIL" -> Intent.CATEGORY_APP_EMAIL
            "CATEGORY_APP_FILES" -> Intent.CATEGORY_APP_FILES
            "CATEGORY_APP_FITNESS" -> Intent.CATEGORY_APP_FITNESS
            "CATEGORY_APP_GALLERY" -> Intent.CATEGORY_APP_GALLERY
            "CATEGORY_APP_MAPS" -> Intent.CATEGORY_APP_MAPS
            "CATEGORY_APP_MARKET" -> Intent.CATEGORY_APP_MARKET
            "CATEGORY_APP_MESSAGING" -> Intent.CATEGORY_APP_MESSAGING
            "CATEGORY_APP_MUSIC" -> Intent.CATEGORY_APP_MUSIC
            "CATEGORY_APP_WEATHER" -> Intent.CATEGORY_APP_WEATHER
            else -> null
        }
    }

    private fun buildGenericSystemAppIntent(packageName: String, appName: String): Intent? {
        val combined = "$packageName $appName".lowercase(Locale.ROOT)
        return when {
            combined.contains("settings") || combined.contains("设置") ->
                Intent(Settings.ACTION_SETTINGS)

            combined.contains("camera") || combined.contains("相机") || combined.contains("拍照") ->
                Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)

            combined.contains("dialer") || combined.contains("telecom") ||
                combined.contains("phone") || combined.contains("电话") || combined.contains("拨号") ->
                Intent(Intent.ACTION_DIAL)

            combined.contains("browser") || combined.contains("chrome") || combined.contains("浏览器") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER)

            combined.contains("gallery") || combined.contains("photos") ||
                combined.contains("相册") || combined.contains("图库") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)

            combined.contains("calculator") || combined.contains("calc") || combined.contains("计算器") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)

            combined.contains("calendar") || combined.contains("日历") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)

            combined.contains("contacts") || combined.contains("联系人") || combined.contains("通讯录") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)

            combined.contains("mms") || combined.contains("messaging") ||
                combined.contains("sms") || combined.contains("短信") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)

            combined.contains("deskclock") || combined.contains("clock") ||
                combined.contains("alarm") || combined.contains("时钟") || combined.contains("闹钟") ->
                Intent(AlarmClock.ACTION_SHOW_ALARMS)

            combined.contains("filemanager") || combined.contains("fileexplorer") ||
                combined.contains("myfiles") || combined.contains("hidisk") ||
                combined.contains("文件管理") || combined.contains("文件") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_FILES)

            combined.contains("appmarket") || combined.contains("appstore") ||
                combined.contains("market") || combined.contains("vending") ||
                combined.contains("应用商店") || combined.contains("应用市场") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MARKET)

            combined.contains("email") || combined.contains("mail") ||
                combined.contains("邮件") || combined.contains("邮箱") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)

            combined.contains("music") || combined.contains("音乐") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)

            combined.contains("weather") || combined.contains("天气") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_WEATHER)

            else -> null
        }
    }

    private fun resolveLaunchIntentForPackage(pm: PackageManager, packageName: String): Intent? {
        pm.getLaunchIntentForPackage(packageName)?.let { return it }
        val queryIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(packageName)
        val resolved = queryActivitiesCompat(pm, queryIntent).firstOrNull()
        return resolved?.activityInfo?.let { info ->
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(info.packageName, info.name)
        }
    }

    private fun findInstalledPackageByLabel(pm: PackageManager, appName: String): String? {
        val target = appName.trim().lowercase(Locale.ROOT)
        if (target.isEmpty()) return null
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = queryActivitiesCompat(pm, mainIntent)
        var partialMatch: String? = null
        for (info in activities) {
            val pkg = info.activityInfo?.packageName ?: continue
            val label = runCatching { info.loadLabel(pm)?.toString()?.trim()?.lowercase(Locale.ROOT) }
                .getOrNull()
                .orEmpty()
            if (label == target) return pkg
            if (partialMatch == null && label.isNotEmpty() && (label.contains(target) || target.contains(label))) {
                partialMatch = pkg
            }
        }
        return partialMatch
    }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Api33PackageHelper.queryIntentActivities(pm, intent)
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }
        }.getOrDefault(emptyList())
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33PackageHelper {
        fun queryIntentActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> {
            return pm.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
            )
        }
    }
}
