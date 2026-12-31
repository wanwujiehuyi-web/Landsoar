package com.skydive.mobile.overlay

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.skydive.mobile.accessibility.NodeTreeExtractor
import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.OverlayFeedback
import com.skydive.mobile.core.SkydiveRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Cross-OEM Foreground Service (Android 11–16 / API 30–36) managing dual Landsoar overlays:
 * 1. [AnnotationCanvasView] — full-screen transparent click-through tap/swipe/status/caption layer
 * 2. [FloatingCapsuleView] — draggable edge-snapped status orb, mic toggle, emergency STOP, and inline confirmation card
 *
 * Handles Android 11–13 (2-arg startForeground) and Android 14–16 (SPECIAL_USE | MICROPHONE with
 * automatic SPECIAL_USE fallback), plus live rotation and foldable fold/unfold re-layout.
 */
class OverlayManagerService : Service(), OverlayFeedback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var displayManager: DisplayManager? = null
    private var annotationView: AnnotationCanvasView? = null
    private var capsuleView: FloatingCapsuleView? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    private var edgeSnapAnimator: ValueAnimator? = null
    private var viewsAttached = false

    private var dockedRightEdge: Boolean = true
    private var verticalRatio: Float = 0.44f
    private var lastDisplayW: Int = 0
    private var lastDisplayH: Int = 0
    private var isUserDragging: Boolean = false
    private var lastForegroundWakeStandby: Boolean? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                relayoutForDisplayChange()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SkydiveRuntime.init(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        runCatching { displayManager?.registerDisplayListener(displayListener, mainHandler) }
        ensureNotificationChannel()
        startAsForegroundSafe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy startForeground before any possible stopSelf() on Android 12–16
        startAsForegroundSafe()

        if (intent?.action == ACTION_STOP || intent?.action == LEGACY_ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW permission not granted; stopping OverlayManagerService")
            SkydiveRuntime.updateStatus("请先开启悬浮窗权限 · Overlay permission required")
            SkydiveRuntime.updateOverlayActive(false)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!viewsAttached) {
            attachOverlayViews()
        } else {
            relayoutForDisplayChange()
        }

        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        relayoutForDisplayChange()
    }

    private fun attachOverlayViews() {
        val wm = windowManager ?: return
        val (screenW, screenH) = getScreenSize()
        lastDisplayW = screenW
        lastDisplayH = screenH
        val density = resources.displayMetrics.density
        val edgeMargin = (10f * density).toInt()

        try {
            // 1. Full-screen transparent click-through Landsoar annotation canvas
            val canvasView = AnnotationCanvasView(this)
            val annotationParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                title = "LandsoarAnnotationOverlay"
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            wm.addView(canvasView, annotationParams)
            annotationView = canvasView

            // 2. Interactive draggable floating Landsoar capsule
            val capsule = FloatingCapsuleView(
                context = this,
                onMicToggle = {
                    val exec = SkydiveRuntime.commandExecutor
                    if (exec != null) {
                        exec.triggerVoiceToggle()
                    } else {
                        SkydiveRuntime.requestVoiceToggle()
                    }
                },
                onStopClick = {
                    SkydiveRuntime.commandExecutor?.cancelCurrentTask()
                    SkydiveRuntime.onVoiceStopRequested?.invoke()
                    annotationView?.setActiveEdgeGlow(active = false, listening = false)
                    showStatus("已停止")
                },
                onBadgeClick = {
                    openMainActivity()
                },
                onDragDelta = { dx, dy ->
                    if (!isUserDragging) {
                        beginDragFromDockedEdge()
                    }
                    isUserDragging = true
                    updateCapsulePosition(dx, dy)
                },
                onDragEnd = {
                    isUserDragging = false
                    snapCapsuleToEdge()
                }
            )
            capsule.updateMaxCardWidth(screenW)
            capsule.setDockedRightEdge(dockedRightEdge)

            // Keep Y clamped within display bounds whenever capsule height changes (e.g. Confirmation card)
            capsule.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val newH = bottom - top
                val oldH = oldBottom - oldTop
                if (newH != oldH && newH > 0 && !isUserDragging && edgeSnapAnimator?.isRunning != true) {
                    v.post { clampDockedCapsuleVertical(newH) }
                }
            }

            // Use Gravity.TOP | Gravity.RIGHT when docked on the right edge so WindowManager gives
            // WRAP_CONTENT full screen width to expand leftward (preventing text truncation & drift).
            val initialParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                title = "LandsoarFloatingCapsule"
                gravity = if (dockedRightEdge) {
                    Gravity.TOP or Gravity.RIGHT
                } else {
                    Gravity.TOP or Gravity.LEFT
                }
                x = edgeMargin
                y = (screenH * verticalRatio).toInt().coerceAtLeast((64f * density).toInt())
            }
            wm.addView(capsule, initialParams)
            capsuleView = capsule
            capsuleParams = initialParams
            viewsAttached = true

            SkydiveRuntime.overlayFeedback = this
            SkydiveRuntime.updateOverlayActive(true)
            observeRuntimeState()

            canvasView.showStatus("Landsoar 悬浮球已就绪")
            Log.i(TAG, "Dual Landsoar overlays attached (${screenW}x${screenH}, API ${Build.VERSION.SDK_INT})")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to attach overlay views: ${t.message}", t)
            detachOverlayViews()
            SkydiveRuntime.updateStatus("悬浮窗创建失败: ${t.message}")
            stopSelf()
        }
    }

    /**
     * Re-docks and clamps the floating capsule cleanly whenever screen size changes
     * (portrait <-> landscape rotation or foldable fold/unfold).
     */
    private fun relayoutForDisplayChange() {
        runOnUi {
            if (!viewsAttached) return@runOnUi
            val wm = windowManager ?: return@runOnUi
            val view = capsuleView ?: return@runOnUi
            val params = capsuleParams ?: return@runOnUi

            val (screenW, screenH) = getScreenSize()
            if (screenW == lastDisplayW && screenH == lastDisplayH) return@runOnUi
            lastDisplayW = screenW
            lastDisplayH = screenH

            edgeSnapAnimator?.cancel()
            view.updateMaxCardWidth(screenW)

            val density = resources.displayMetrics.density
            val margin = (10f * density).toInt()
            val topSafe = (48f * density).toInt()
            val viewH = view.height.coerceAtLeast((48f * density).toInt())

            params.gravity = if (dockedRightEdge) {
                Gravity.TOP or Gravity.RIGHT
            } else {
                Gravity.TOP or Gravity.LEFT
            }
            params.x = margin
            val maxY = (screenH - viewH - margin).coerceAtLeast(topSafe)
            params.y = (screenH * verticalRatio).toInt().coerceIn(topSafe, maxY)

            runCatching { wm.updateViewLayout(view, params) }
            annotationView?.requestLayout()
            annotationView?.invalidate()
        }
    }

    /**
     * Converts a right-anchored (Gravity.RIGHT) window into left-anchored (Gravity.LEFT) coordinates
     * at the exact same on-screen pixel position right before a free drag begins.
     */
    private fun beginDragFromDockedEdge() {
        val view = capsuleView ?: return
        val params = capsuleParams ?: return
        edgeSnapAnimator?.cancel()

        if ((params.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT) {
            val (screenW, _) = getScreenSize()
            val margin = (6f * resources.displayMetrics.density).toInt()
            val viewW = view.width.coerceAtLeast(1)
            params.gravity = Gravity.TOP or Gravity.LEFT
            params.x = (screenW - viewW - params.x).coerceIn(margin, (screenW - viewW - margin).coerceAtLeast(margin))
        }
    }

    /**
     * Keeps vertical position inside safe display bounds when the inline confirmation card opens/closes.
     */
    private fun clampDockedCapsuleVertical(measuredH: Int) {
        if (!viewsAttached || isUserDragging || edgeSnapAnimator?.isRunning == true) return
        val wm = windowManager ?: return
        val view = capsuleView ?: return
        val params = capsuleParams ?: return

        val (_, screenH) = getScreenSize()
        val density = resources.displayMetrics.density
        val margin = (10f * density).toInt()
        val topSafe = (44f * density).toInt()
        val viewH = measuredH.coerceAtLeast(view.height).coerceAtLeast(1)
        val maxY = (screenH - viewH - margin).coerceAtLeast(topSafe)
        val clampedY = params.y.coerceIn(topSafe, maxY)

        if (params.y != clampedY) {
            params.y = clampedY
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun observeRuntimeState() {
        serviceScope.launch {
            combine(
                SkydiveRuntime.activeBrain,
                SkydiveRuntime.isListening,
                SkydiveRuntime.isExecuting,
                SkydiveRuntime.lastLatencyMs,
                SkydiveRuntime.statusText
            ) { brain, listening, executing, latencyMs, status ->
                CapsuleSnapshot(brain, listening, executing, latencyMs, status)
            }.collect { snap ->
                val visualState = when {
                    SkydiveRuntime.pendingConfirmation.value != null -> FloatingCapsuleView.VisualState.CONFIRMATION
                    snap.listening -> FloatingCapsuleView.VisualState.LISTENING
                    snap.executing -> FloatingCapsuleView.VisualState.EXECUTING
                    else -> FloatingCapsuleView.VisualState.IDLE
                }
                val subtitle = when {
                    snap.listening -> SkydiveRuntime.partialTranscript.value.ifBlank { "聆听中…" }
                    snap.executing -> snap.status.take(18)
                    else -> ""
                }
                capsuleView?.updateCapsuleState(
                    state = visualState,
                    brainShortName = shortBrainLabel(snap.brain),
                    latencyMs = snap.latencyMs,
                    subtitle = subtitle
                )
                annotationView?.setActiveEdgeGlow(
                    active = snap.executing || snap.listening,
                    listening = snap.listening
                )
            }
        }

        serviceScope.launch {
            combine(
                SkydiveRuntime.wakeWordEnabled,
                SkydiveRuntime.wakeWordActive
            ) { enabled, active -> enabled to active }.collect { (enabled, active) ->
                capsuleView?.setWakeStandby(active)
                val wakeStandby = enabled || active
                if (lastForegroundWakeStandby != wakeStandby || (enabled && active)) {
                    lastForegroundWakeStandby = wakeStandby
                    startAsForegroundSafe(wakeStandby)
                }
            }
        }

        serviceScope.launch {
            SkydiveRuntime.partialTranscript.collect { partial ->
                if (partial.isNotBlank() && SkydiveRuntime.isListening.value) {
                    annotationView?.showCaption("🎤 $partial")
                }
            }
        }

        serviceScope.launch {
            SkydiveRuntime.pendingConfirmation.collect { pending ->
                if (pending == null) {
                    capsuleView?.hideConfirmation()
                } else {
                    capsuleView?.showConfirmation(
                        reason = pending.reason,
                        onApprove = {
                            SkydiveRuntime.setPendingConfirmation(null)
                            pending.onApprove()
                        },
                        onReject = {
                            SkydiveRuntime.setPendingConfirmation(null)
                            pending.onReject()
                        }
                    )
                }
            }
        }
    }

    private fun updateCapsulePosition(dx: Int, dy: Int) {
        val wm = windowManager ?: return
        val view = capsuleView ?: return
        val params = capsuleParams ?: return
        edgeSnapAnimator?.cancel()

        val (screenW, screenH) = getScreenSize()
        val density = resources.displayMetrics.density
        val viewW = view.width.coerceAtLeast((50f * density).toInt())
        val viewH = view.height.coerceAtLeast((46f * density).toInt())
        val margin = (6f * density).toInt()
        val topSafe = (44f * density).toInt()

        params.x = (params.x + dx).coerceIn(margin, (screenW - viewW - margin).coerceAtLeast(margin))
        params.y = (params.y + dy).coerceIn(topSafe, (screenH - viewH - margin).coerceAtLeast(topSafe))
        if (screenH > 0) {
            verticalRatio = (params.y.toFloat() / screenH.toFloat()).coerceIn(0.05f, 0.88f)
        }

        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun snapCapsuleToEdge() {
        val wm = windowManager ?: return
        val view = capsuleView ?: return
        val params = capsuleParams ?: return

        val (screenW, _) = getScreenSize()
        val density = resources.displayMetrics.density
        val viewW = view.width.coerceAtLeast((50f * density).toInt())
        val margin = (10f * density).toInt()
        val centerX = params.x + viewW / 2
        dockedRightEdge = centerX >= screenW / 2
        view.setDockedRightEdge(dockedRightEdge)
        val targetX = if (dockedRightEdge) {
            (screenW - viewW - margin).coerceAtLeast(margin)
        } else {
            margin
        }

        edgeSnapAnimator?.cancel()
        var cancelled = false
        edgeSnapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (!viewsAttached || capsuleView == null) return@addUpdateListener
                params.x = anim.animatedValue as Int
                runCatching { wm.updateViewLayout(view, params) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || !viewsAttached || capsuleView == null) return
                    params.gravity = if (dockedRightEdge) {
                        Gravity.TOP or Gravity.RIGHT
                    } else {
                        Gravity.TOP or Gravity.LEFT
                    }
                    params.x = margin
                    runCatching { wm.updateViewLayout(view, params) }
                }
            })
            start()
        }
    }

    private fun openMainActivity() {
        runCatching {
            val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (launch != null) {
                startActivity(launch)
            }
        }
    }

    private fun shortBrainLabel(profile: BrainProfile): String = when (profile.type) {
        BrainProviderType.LOCAL_FAST -> "Local"
        BrainProviderType.GEMINI -> "Gemini"
        BrainProviderType.OPENAI -> "GPT"
        BrainProviderType.ANTHROPIC -> "Claude"
        BrainProviderType.DEEPSEEK -> "DeepSeek"
        BrainProviderType.QWEN -> "Qwen"
        BrainProviderType.ZHIPU_GLM -> "GLM"
        BrainProviderType.DOUBAO_UITARS -> "Doubao"
        BrainProviderType.OPENROUTER -> "Router"
        BrainProviderType.CUSTOM_OPENAI -> "Custom"
    }

    // ---- OverlayFeedback implementation (thread-safe) ----

    override fun showStatus(text: String, latencyMs: Long?) {
        runOnUi { annotationView?.showStatus(text, latencyMs) }
    }

    override fun showTap(x: Int, y: Int, label: String) {
        runOnUi { annotationView?.showTap(x, y, label) }
    }

    override fun showSwipe(x1: Int, y1: Int, x2: Int, y2: Int, label: String) {
        runOnUi { annotationView?.showSwipe(x1, y1, x2, y2, label) }
    }

    override fun showCaption(text: String) {
        runOnUi { annotationView?.showCaption(text) }
    }

    override fun showConfirmation(reason: String, onApprove: () -> Unit, onReject: () -> Unit) {
        runOnUi {
            capsuleView?.showConfirmation(
                reason = reason,
                onApprove = {
                    SkydiveRuntime.setPendingConfirmation(null)
                    onApprove()
                },
                onReject = {
                    SkydiveRuntime.setPendingConfirmation(null)
                    onReject()
                }
            )
            annotationView?.showStatus("需要安全确认")
        }
    }

    override fun clearAnnotations() {
        runOnUi {
            annotationView?.clearAnnotations()
            capsuleView?.hideConfirmation()
        }
    }

    /**
     * Cross-API foreground promotion:
     * - Android 11–13 (API 30–33): standard 2-arg startForeground(id, notification)
     * - Android 14–16 (API 34–36): SPECIAL_USE | MICROPHONE (when RECORD_AUDIO granted),
     *   with clean fallback to SPECIAL_USE if background restrictions deny MICROPHONE type.
     */
    private fun startAsForegroundSafe(
        wakeStandby: Boolean = SkydiveRuntime.wakeWordEnabled.value || SkydiveRuntime.wakeWordActive.value
    ) {
        val notification = buildNotification(wakeStandby)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMicPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val preferredType = if (hasMicPermission) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }

            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, preferredType)
            } catch (t: Throwable) {
                Log.w(TAG, "Falling back to SPECIAL_USE FGS type: ${t.message}")
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }.onFailure { fallbackErr ->
                    Log.e(TAG, "SPECIAL_USE startForeground failed: ${fallbackErr.message}")
                }
            }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
                .onFailure { err -> Log.e(TAG, "API 30-33 startForeground failed: ${err.message}") }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Landsoar 悬浮控制层",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Landsoar floating voice capsule & transparent action overlay"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(wakeStandby: Boolean = false): Notification {
        val openIntent = packageManager.getLaunchIntentForPackage(packageName) ?: Intent()
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, OverlayManagerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (wakeStandby) "Landsoar 语音待命" else "Landsoar 运行中"
        val body = if (wakeStandby) {
            "Landsoar 语音待命 · 说「你好 Landsoar」唤醒"
        } else {
            "悬浮语音操控已开启，轻触打开"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "关闭", stopPending)
            .build()
    }

    private fun detachOverlayViews() {
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
        val wm = windowManager
        annotationView?.let { v ->
            v.clearAnnotations()
            runCatching { wm?.removeViewImmediate(v) }
        }
        capsuleView?.let { v ->
            v.cleanup()
            runCatching { wm?.removeViewImmediate(v) }
        }
        annotationView = null
        capsuleView = null
        capsuleParams = null
        viewsAttached = false
    }

    private fun getScreenSize(): Pair<Int, Int> = NodeTreeExtractor.resolveLiveDisplaySize(this)

    private fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    override fun onDestroy() {
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        detachOverlayViews()
        if (SkydiveRuntime.overlayFeedback === this) {
            SkydiveRuntime.overlayFeedback = null
        }
        SkydiveRuntime.updateOverlayActive(false)
        Log.i(TAG, "OverlayManagerService destroyed cleanly")
        super.onDestroy()
    }

    private data class CapsuleSnapshot(
        val brain: BrainProfile,
        val listening: Boolean,
        val executing: Boolean,
        val latencyMs: Long?,
        val status: String
    )

    companion object {
        private const val TAG = "OverlayManagerService"
        private const val CHANNEL_ID = "landsoar_overlay_channel"
        private const val NOTIFICATION_ID = 2048

        const val ACTION_START = "com.landsoar.mobile.overlay.ACTION_START"
        const val ACTION_STOP = "com.landsoar.mobile.overlay.ACTION_STOP"
        private const val LEGACY_ACTION_STOP = "com.skydive.mobile.overlay.ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, OverlayManagerService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "startForegroundService failed (${err.message}); retrying startService")
                runCatching { context.startService(intent) }
                    .onFailure { err2 ->
                        Log.e(TAG, "Unable to start OverlayManagerService: ${err2.message}")
                        SkydiveRuntime.updateStatus("悬浮窗启动受限，请回到应用内开启")
                    }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, OverlayManagerService::class.java))
            }
        }
    }
}
