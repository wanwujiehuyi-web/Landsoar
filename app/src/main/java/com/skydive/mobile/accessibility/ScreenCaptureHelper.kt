package com.skydive.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Cross-OEM API 30–36 AccessibilityService.takeScreenshot helper.
 * - Safe 1/sec rate-limit protection + automatic retry/cache fallback on stricter OEM throttles (MIUI/HarmonyOS/ColorOS/OriginOS/One UI)
 * - Resilient HardwareBuffer / ColorSpace fallback for wide-gamut/HDR OEM displays
 * - Scaled ~540px JPEG(q=68) Base64 compression with FLAG_SECURE & all-black frame detection
 */
class ScreenCaptureHelper {

    data class CaptureResult(
        val base64Jpeg: String?,
        val isSecureScreen: Boolean,
        val fromCache: Boolean = false,
        val error: String? = null
    )

    companion object {
        private const val TARGET_MAX_WIDTH_PX = 540
        private const val JPEG_QUALITY = 68
        private const val MIN_CAPTURE_INTERVAL_MS = 1150L
        private const val FAST_CACHE_WINDOW_MS = 650L
        private const val THROTTLE_CACHE_GRACE_MS = 5000L
        private const val THROTTLE_RETRY_DELAY_MS = 1100L
        private const val CAPTURE_TIMEOUT_MS = 3500L
        private const val BLACK_FRAME_THRESHOLD_RATIO = 0.985f
    }

    private val captureMutex = Mutex()
    private val workerExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LandsoarScreenCapture").apply { isDaemon = true }
    }

    @Volatile
    private var lastCaptureElapsedMs: Long = 0L

    @Volatile
    private var lastScreenHash: String? = null

    @Volatile
    private var lastResult: CaptureResult? = null

    suspend fun capture(
        service: AccessibilityService,
        currentScreenHash: String? = null
    ): CaptureResult = captureMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastCaptureElapsedMs
        val cached = lastResult

        if (cached != null && elapsed < MIN_CAPTURE_INTERVAL_MS) {
            val sameScreen = currentScreenHash != null && currentScreenHash == lastScreenHash
            if (sameScreen || elapsed < FAST_CACHE_WINDOW_MS) {
                return@withLock cached.copy(fromCache = true)
            }
            val waitMs = (MIN_CAPTURE_INTERVAL_MS - elapsed).coerceAtLeast(0L)
            if (waitMs > 0L) {
                delay(waitMs)
            }
        }

        var fresh = captureOnce(service)

        // Handle OEMs with stricter screenshot throttles (Android 11-16 ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT)
        if (fresh.error == "takeScreenshot_error_${AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT}") {
            val cacheAge = SystemClock.elapsedRealtime() - lastCaptureElapsedMs
            if (cached != null && cacheAge < THROTTLE_CACHE_GRACE_MS &&
                (currentScreenHash == null || currentScreenHash == lastScreenHash)
            ) {
                return@withLock cached.copy(fromCache = true)
            }
            delay(THROTTLE_RETRY_DELAY_MS)
            fresh = captureOnce(service)
        }

        lastCaptureElapsedMs = SystemClock.elapsedRealtime()
        if (fresh.base64Jpeg != null || fresh.isSecureScreen) {
            lastResult = fresh
            lastScreenHash = currentScreenHash
        }
        return@withLock fresh
    }

    private suspend fun captureOnce(service: AccessibilityService): CaptureResult {
        if (workerExecutor.isShutdown) {
            return CaptureResult(null, isSecureScreen = false, error = "capture_executor_shutdown")
        }

        val outcome = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
            suspendCancellableCoroutine<CaptureResult> { cont ->
                val settled = AtomicBoolean(false)
                val callback = object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val result = processScreenshotResult(screenshot)
                        if (settled.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(result)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        val isSecure = errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                        val result = CaptureResult(
                            base64Jpeg = null,
                            isSecureScreen = isSecure,
                            error = if (isSecure) "secure_window_$errorCode" else "takeScreenshot_error_$errorCode"
                        )
                        if (settled.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(result)
                        }
                    }
                }

                try {
                    service.takeScreenshot(Display.DEFAULT_DISPLAY, workerExecutor, callback)
                } catch (t: Throwable) {
                    if (settled.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(
                            CaptureResult(
                                base64Jpeg = null,
                                isSecureScreen = false,
                                error = t.message ?: t::class.java.simpleName
                            )
                        )
                    }
                }
            }
        }

        return outcome ?: CaptureResult(
            base64Jpeg = null,
            isSecureScreen = false,
            error = "takeScreenshot_timeout"
        )
    }

    private fun processScreenshotResult(screenshot: AccessibilityService.ScreenshotResult): CaptureResult {
        var hwBitmap: Bitmap? = null
        var swBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null

        return try {
            val hardwareBuffer = screenshot.hardwareBuffer
            try {
                hwBitmap = wrapHardwareBufferSafe(hardwareBuffer, screenshot.colorSpace)
                val wrapped = hwBitmap
                    ?: return CaptureResult(null, isSecureScreen = false, error = "wrapHardwareBuffer_null")
                swBitmap = copyHardwareToSoftwareSafe(wrapped)
            } finally {
                runCatching {
                    if (!hardwareBuffer.isClosed) {
                        hardwareBuffer.close()
                    }
                }
            }
            hwBitmap?.recycle()
            hwBitmap = null

            val source = swBitmap
                ?: return CaptureResult(null, isSecureScreen = false, error = "bitmap_copy_null")

            val targetW = minOf(TARGET_MAX_WIDTH_PX, source.width).coerceAtLeast(1)
            val targetH = (source.height.toFloat() * targetW / source.width.coerceAtLeast(1))
                .roundToInt()
                .coerceAtLeast(1)

            scaledBitmap = if (targetW == source.width && targetH == source.height) {
                source
            } else {
                Bitmap.createScaledBitmap(source, targetW, targetH, true)
            }

            if (scaledBitmap !== source) {
                source.recycle()
                swBitmap = null
            }

            val finalBmp = scaledBitmap!!
            if (isAllBlackFrame(finalBmp)) {
                return CaptureResult(
                    base64Jpeg = null,
                    isSecureScreen = true,
                    error = "flag_secure_or_black_frame"
                )
            }

            val baos = ByteArrayOutputStream(32 * 1024)
            finalBmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
            val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            CaptureResult(base64Jpeg = base64, isSecureScreen = false)
        } catch (oom: OutOfMemoryError) {
            CaptureResult(null, isSecureScreen = false, error = "oom:${oom.message}")
        } catch (t: Throwable) {
            CaptureResult(null, isSecureScreen = false, error = t.message ?: t::class.java.simpleName)
        } finally {
            runCatching { hwBitmap?.recycle() }
            runCatching {
                if (scaledBitmap != null && scaledBitmap !== swBitmap) {
                    scaledBitmap?.recycle()
                }
            }
            runCatching { swBitmap?.recycle() }
        }
    }

    /**
     * Handles OEM color-space quirks (Samsung P3/HDR10+, Huawei HarmonyOS, Xiaomi HyperOS, vivo OriginOS)
     * where wrapHardwareBuffer may throw or return null for exotic/null ColorSpace objects.
     */
    private fun wrapHardwareBufferSafe(
        hardwareBuffer: HardwareBuffer,
        reportedColorSpace: ColorSpace?
    ): Bitmap? {
        if (reportedColorSpace != null) {
            runCatching { Bitmap.wrapHardwareBuffer(hardwareBuffer, reportedColorSpace) }
                .getOrNull()
                ?.let { return it }
        }
        runCatching {
            Bitmap.wrapHardwareBuffer(hardwareBuffer, ColorSpace.get(ColorSpace.Named.SRGB))
        }.getOrNull()?.let { return it }

        return runCatching { Bitmap.wrapHardwareBuffer(hardwareBuffer, null) }.getOrNull()
    }

    /**
     * Converts hardware bitmap cleanly to ARGB_8888 (falling back to RGB_565 -> ARGB_8888 if needed on HDR buffers).
     */
    private fun copyHardwareToSoftwareSafe(hwBitmap: Bitmap): Bitmap? {
        runCatching { hwBitmap.copy(Bitmap.Config.ARGB_8888, false) }
            .getOrNull()
            ?.let { return it }

        val rgb565 = runCatching { hwBitmap.copy(Bitmap.Config.RGB_565, false) }.getOrNull()
            ?: return null
        val argb = runCatching { rgb565.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        return if (argb != null) {
            rgb565.recycle()
            argb
        } else {
            rgb565
        }
    }

    /**
     * Detects FLAG_SECURE protected windows (banking/payment/DRM) which Android renders as pure black frames.
     */
    private fun isAllBlackFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return false

        val cols = 12
        val rows = 20
        val startY = (h * 0.06f).toInt().coerceIn(0, h - 1)
        val endY = (h * 0.94f).toInt().coerceIn(startY + 1, h)
        val stepX = (w / cols).coerceAtLeast(1)
        val stepY = ((endY - startY) / rows).coerceAtLeast(1)

        var total = 0
        var black = 0
        var y = startY
        while (y < endY) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val a = Color.alpha(px)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                if (a == 0 || (r <= 2 && g <= 2 && b <= 2)) {
                    black++
                }
                total++
                x += stepX
            }
            y += stepY
        }

        if (total == 0) return false
        return (black.toFloat() / total.toFloat()) >= BLACK_FRAME_THRESHOLD_RATIO
    }

    fun clearCache() {
        lastResult = null
        lastScreenHash = null
    }

    fun shutdown() {
        clearCache()
        runCatching { workerExecutor.shutdownNow() }
    }
}
