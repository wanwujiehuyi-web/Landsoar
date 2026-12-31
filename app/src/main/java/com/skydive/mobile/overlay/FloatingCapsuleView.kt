package com.skydive.mobile.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.skydive.mobile.accessibility.NodeTreeExtractor
import kotlin.math.hypot

/**
 * Flagship Morphing Landsoar Floating Overlay:
 * - IDLE state: sleek 50dp x 50dp frosted-dark circular mini-orb with breathing aurora ring + white mic glyph
 *   (tap to talk, long-press to open Landsoar, drag to dock on left/right screen edge)
 * - ACTIVE states (LISTENING / EXECUTING / CONFIRMATION / ERROR): smoothly reveals a slim frosted 46dp pill
 *   with animated mini-aurora orb, crisp brain + live status label, and minimalist 30dp circular Stop button
 * - CONFIRMATION card: sleek frosted dark card with soft amber hairline and full-pill Cancel / Confirm buttons
 */
class FloatingCapsuleView(
    context: Context,
    private val onMicToggle: () -> Unit,
    private val onStopClick: () -> Unit,
    private val onBadgeClick: () -> Unit,
    private val onDragDelta: (dx: Int, dy: Int) -> Unit,
    private val onDragEnd: () -> Unit
) : LinearLayout(context) {

    enum class VisualState {
        IDLE,
        LISTENING,
        EXECUTING,
        CONFIRMATION,
        ERROR
    }

    companion object {
        // Unified Landsoar Flagship Design Tokens
        private const val COLOR_ORB_FILL = 0xE80C101A.toInt()
        private const val COLOR_PILL_FILL = 0xEE0C101A.toInt()
        private const val COLOR_CARD_FILL = 0xF2141824.toInt()
        private const val COLOR_SURFACE_HIGH = 0xFF1F2535.toInt()
        private const val COLOR_AURORA_BLUE = 0xFF60A5FA.toInt()
        private const val COLOR_AURORA_SKY = 0xFF38BDF8.toInt()
        private const val COLOR_AURORA_VIOLET = 0xFFA78BFA.toInt()
        private const val COLOR_AURORA_DEEP = 0xFF4F46E5.toInt()
        private const val COLOR_EMERALD = 0xFF34D399.toInt()
        private const val COLOR_AMBER = 0xFFFBBF24.toInt()
        private const val COLOR_CORAL_RED = 0xFFF87171.toInt()
        private const val COLOR_STOP_BG = 0x33F87171
        private const val COLOR_TEXT_PRIMARY = 0xFFF4F6FA.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFF949DB2.toInt()
    }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var isDragging = false

    private var currentState: VisualState = VisualState.IDLE
    private var lastBaseState: VisualState = VisualState.IDLE
    private var pendingApprove: (() -> Unit)? = null
    private var pendingReject: (() -> Unit)? = null

    private val idleOrbView: IdleMiniOrbView
    private val activePillBg: GradientDrawable
    private val activePillRow: LinearLayout
    private val miniAuroraOrb: MiniAuroraOrbView
    private val badgeTitle: TextView
    private val badgeSub: TextView
    private val stopIconButton: StopIconButton

    private val confirmCard: LinearLayout
    private val confirmReasonView: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        contentDescription = NodeTreeExtractor.OWN_OVERLAY_TAG
        accessibilityPaneTitle = NodeTreeExtractor.OWN_OVERLAY_TAG
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        // 1. IDLE state: Compact 50dp x 50dp frosted-dark circular mini-orb
        idleOrbView = IdleMiniOrbView(context).apply {
            layoutParams = LayoutParams(dpInt(50f), dpInt(50f))
            elevation = dp(10f)
            setOnClickListener { onMicToggle() }
            setOnLongClickListener {
                onBadgeClick()
                true
            }
        }
        addView(idleOrbView)

        // 2. ACTIVE state: Sleek horizontal 46dp frosted pill (hidden while IDLE)
        activePillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(23f)
            setColor(COLOR_PILL_FILL)
            setStroke(dpInt(1f), withAlpha(COLOR_AURORA_VIOLET, 0.50f))
        }

        activePillRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activePillBg
            elevation = dp(10f)
            setPadding(dpInt(10f), dpInt(7f), dpInt(8f), dpInt(7f))
            visibility = View.GONE
        }

        miniAuroraOrb = MiniAuroraOrbView(context).apply {
            layoutParams = LayoutParams(dpInt(26f), dpInt(26f)).apply {
                marginEnd = dpInt(8f)
            }
            setOnClickListener { onMicToggle() }
        }
        activePillRow.addView(miniAuroraOrb)

        val badgeColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, dpInt(10f), 0)
            setOnClickListener { onBadgeClick() }
        }

        badgeTitle = TextView(context).apply {
            text = "Local"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dpInt(152f)
        }
        badgeSub = TextView(context).apply {
            text = ""
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dpInt(152f)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(1.5f)
            }
            visibility = View.GONE
        }
        badgeColumn.addView(badgeTitle)
        badgeColumn.addView(badgeSub)
        activePillRow.addView(badgeColumn)

        stopIconButton = StopIconButton(context).apply {
            layoutParams = LayoutParams(dpInt(30f), dpInt(30f))
            setOnClickListener { onStopClick() }
        }
        activePillRow.addView(stopIconButton)

        addView(
            activePillRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, dpInt(46f))
        )

        // 3. Inline Frosted Confirmation Card (shown when SafetyGate requests user approval)
        confirmCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22f)
                setColor(COLOR_CARD_FILL)
                setStroke(dpInt(0.75f), withAlpha(COLOR_AMBER, 0.45f))
            }
            elevation = dp(12f)
            setPadding(dpInt(16f), dpInt(14f), dpInt(16f), dpInt(14f))
            visibility = View.GONE
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val amberDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_AMBER)
            }
            layoutParams = LayoutParams(dpInt(7f), dpInt(7f)).apply {
                marginEnd = dpInt(7f)
            }
        }
        val headerText = TextView(context).apply {
            text = "安全确认"
            setTextColor(COLOR_AMBER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }
        headerRow.addView(amberDot)
        headerRow.addView(headerText)
        confirmCard.addView(headerRow)

        confirmReasonView = TextView(context).apply {
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(0f, 1.24f)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(8f)
                bottomMargin = dpInt(14f)
            }
        }
        confirmCard.addView(confirmReasonView)

        val buttonRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val rejectBtn = TextView(context).apply {
            text = "取消"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(COLOR_SURFACE_HIGH)
                setStroke(dpInt(0.75f), 0x1AFFFFFF)
            }
            layoutParams = LayoutParams(0, dpInt(38f), 1f).apply {
                marginEnd = dpInt(8f)
            }
            setOnClickListener {
                val cb = pendingReject
                hideConfirmation()
                cb?.invoke()
            }
        }

        val approveBtn = TextView(context).apply {
            text = "确认继续"
            setTextColor(0xFF051B14.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(COLOR_EMERALD)
            }
            layoutParams = LayoutParams(0, dpInt(38f), 1f)
            setOnClickListener {
                val cb = pendingApprove
                hideConfirmation()
                cb?.invoke()
            }
        }

        buttonRow.addView(rejectBtn)
        buttonRow.addView(approveBtn)
        confirmCard.addView(buttonRow)

        val cardWidthPx = minOf(dpInt(272f), resources.displayMetrics.widthPixels - dpInt(28f))
        addView(
            confirmCard,
            LayoutParams(cardWidthPx, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(8f)
            }
        )
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawX = ev.rawX
                lastRawY = ev.rawY
                isDragging = false
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val dist = hypot((ev.rawX - downRawX).toDouble(), (ev.rawY - downRawY).toDouble())
                if (dist > touchSlop) {
                    isDragging = true
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                isDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - lastRawX).toInt()
                val dy = (event.rawY - lastRawY).toInt()
                if (!isDragging && hypot((event.rawX - downRawX).toDouble(), (event.rawY - downRawY).toDouble()) > touchSlop) {
                    isDragging = true
                }
                if (isDragging && (dx != 0 || dy != 0)) {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    onDragDelta(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = isDragging
                isDragging = false
                if (wasDragging) {
                    onDragEnd()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    fun updateCapsuleState(
        state: VisualState,
        brainShortName: String,
        latencyMs: Long?,
        subtitle: String = ""
    ) {
        if (state != VisualState.CONFIRMATION) {
            lastBaseState = state
        }
        currentState = if (confirmCard.visibility == View.VISIBLE) VisualState.CONFIRMATION else state

        badgeTitle.text = brainShortName

        val cleanSub = subtitle.trim()
        if (cleanSub.isNotEmpty() && currentState != VisualState.IDLE) {
            badgeSub.text = cleanSub
            badgeSub.visibility = View.VISIBLE
        } else {
            badgeSub.visibility = View.GONE
        }

        applyVisualState(currentState)
    }

    private fun applyVisualState(state: VisualState) {
        val showMiniOrb = (state == VisualState.IDLE && confirmCard.visibility != View.VISIBLE)

        if (showMiniOrb) {
            if (idleOrbView.visibility != View.VISIBLE) {
                activePillRow.visibility = View.GONE
                idleOrbView.visibility = View.VISIBLE
                animateEntrance(idleOrbView)
            }
            miniAuroraOrb.setVisualState(VisualState.IDLE, animating = false)
            idleOrbView.setBreathing(true)
            return
        }

        // Morph cleanly into sleek active pill
        if (activePillRow.visibility != View.VISIBLE) {
            idleOrbView.visibility = View.GONE
            idleOrbView.setBreathing(false)
            activePillRow.visibility = View.VISIBLE
            animateEntrance(activePillRow)
        }

        val borderColor = when (state) {
            VisualState.LISTENING -> withAlpha(COLOR_EMERALD, 0.55f)
            VisualState.EXECUTING -> withAlpha(COLOR_AURORA_VIOLET, 0.55f)
            VisualState.CONFIRMATION -> withAlpha(COLOR_AMBER, 0.60f)
            VisualState.ERROR -> withAlpha(COLOR_CORAL_RED, 0.60f)
            VisualState.IDLE -> 0x29FFFFFF
        }
        activePillBg.setStroke(dpInt(1f), borderColor)

        val subColor = when (state) {
            VisualState.LISTENING -> COLOR_EMERALD
            VisualState.ERROR -> COLOR_CORAL_RED
            VisualState.CONFIRMATION -> COLOR_AMBER
            else -> COLOR_TEXT_SECONDARY
        }
        badgeSub.setTextColor(subColor)

        val activeAnim = state == VisualState.LISTENING ||
            state == VisualState.EXECUTING ||
            state == VisualState.CONFIRMATION
        miniAuroraOrb.setVisualState(state, animating = activeAnim)

        stopIconButton.visibility = if (state == VisualState.EXECUTING || state == VisualState.LISTENING) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun animateEntrance(view: View) {
        view.animate().cancel()
        view.alpha = 0.72f
        view.scaleX = 0.90f
        view.scaleY = 0.90f
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(170L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun showConfirmation(reason: String, onApprove: () -> Unit, onReject: () -> Unit) {
        pendingApprove = onApprove
        pendingReject = onReject
        confirmReasonView.text = reason.ifBlank { "高风险操作需要你的确认" }
        confirmCard.visibility = View.VISIBLE
        currentState = VisualState.CONFIRMATION
        applyVisualState(VisualState.CONFIRMATION)
        animateEntrance(confirmCard)
    }

    fun hideConfirmation() {
        pendingApprove = null
        pendingReject = null
        confirmCard.visibility = View.GONE
        currentState = lastBaseState
        applyVisualState(currentState)
    }

    fun setWakeStandby(active: Boolean) {
        idleOrbView.setWakeStandby(active)
    }

    fun setDockedRightEdge(rightEdge: Boolean) {
        val desired = if (rightEdge) Gravity.END else Gravity.START
        if (gravity != desired) {
            gravity = desired
        }
    }

    fun updateMaxCardWidth(screenWidthPx: Int) {
        val targetW = minOf(dpInt(272f), (screenWidthPx - dpInt(28f)).coerceAtLeast(dpInt(180f)))
        val lp = confirmCard.layoutParams as? LayoutParams ?: return
        if (lp.width != targetW) {
            lp.width = targetW
            confirmCard.layoutParams = lp
        }
    }

    fun cleanup() {
        idleOrbView.stopAnimation()
        miniAuroraOrb.stopAnimation()
        pendingApprove = null
        pendingReject = null
    }

    override fun onDetachedFromWindow() {
        cleanup()
        super.onDetachedFromWindow()
    }

    private fun dp(v: Float): Float = v * density
    private fun dpInt(v: Float): Int = (v * density).toInt().coerceAtLeast(1)

    private fun withAlpha(color: Int, factor: Float): Int {
        val a = (255 * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    /**
     * Compact 50dp frosted-dark circular mini-orb shown while Landsoar is idle:
     * subtle breathing aurora ring + delicate white hairline + minimalist centered white mic glyph.
     */
    private class IdleMiniOrbView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.85f * density
            color = 0x29FFFFFF
        }
        private val micFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_TEXT_PRIMARY
        }
        private val micStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.85f * density
            color = COLOR_TEXT_PRIMARY
        }

        private val capsuleRect = RectF()
        private val arcRect = RectF()
        private val sweepMatrix = Matrix()
        private var auroraSweep: SweepGradient? = null
        private var sheenGrad: RadialGradient? = null
        private var wakeStandby = false
        private var phase = 0f
        private var animator: ValueAnimator? = null
        private val wakeHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val wakeCutoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_ORB_FILL
        }
        private val wakeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_EMERALD
        }

        init {
            isClickable = true
            isLongClickable = true
            setBreathing(true)
        }

        fun setWakeStandby(active: Boolean) {
            if (wakeStandby != active) {
                wakeStandby = active
                invalidate()
            }
        }

        fun setBreathing(enabled: Boolean) {
            if (enabled) {
                if (animator == null) {
                    animator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 4600L
                        repeatCount = ValueAnimator.INFINITE
                        repeatMode = ValueAnimator.RESTART
                        interpolator = LinearInterpolator()
                        addUpdateListener {
                            phase = it.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                }
            } else {
                stopAnimation()
            }
        }

        fun stopAnimation() {
            animator?.cancel()
            animator = null
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = minOf(cx, cy).coerceAtLeast(1f)
            auroraSweep = SweepGradient(
                cx,
                cy,
                intArrayOf(
                    0xAA60A5FA.toInt(),
                    0xBBA78BFA.toInt(),
                    0x8838BDF8.toInt(),
                    0x554F46E5.toInt(),
                    0xAA60A5FA.toInt()
                ),
                null
            )
            sheenGrad = RadialGradient(
                cx - r * 0.28f,
                cy - r * 0.30f,
                r * 0.95f,
                intArrayOf(0x2E60A5FA, 0x16A78BFA, 0x00000000),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = minOf(cx, cy) - 1.5f * density
            if (r <= 0f) return

            // Frosted obsidian circle body
            fillPaint.color = COLOR_ORB_FILL
            canvas.drawCircle(cx, cy, r, fillPaint)

            // Soft top-left luminous aurora specular sheen
            sheenGrad?.let {
                sheenPaint.shader = it
                canvas.drawCircle(cx, cy, r, sheenPaint)
            }

            // Rotating aurora glow ring
            auroraSweep?.let { sweep ->
                sweepMatrix.setRotate(phase * 360f, cx, cy)
                sweep.setLocalMatrix(sweepMatrix)
                ringPaint.shader = sweep
                canvas.drawCircle(cx, cy, r - 0.8f * density, ringPaint)
            }

            // Ultra-fine white hairline edge
            canvas.drawCircle(cx, cy, r, hairlinePaint)

            // Crisp centered minimalist white microphone glyph
            val capW = 5.4f * density
            val capH = 9.8f * density
            capsuleRect.set(cx - capW * 0.5f, cy - capH * 0.68f, cx + capW * 0.5f, cy + capH * 0.32f)
            canvas.drawRoundRect(capsuleRect, capW * 0.5f, capW * 0.5f, micFillPaint)

            val arcR = 6.2f * density
            arcRect.set(cx - arcR, cy - arcR * 0.45f, cx + arcR, cy + arcR * 1.15f)
            canvas.drawArc(arcRect, 14f, 152f, false, micStrokePaint)

            val stemTop = cy + arcR * 1.15f
            val stemBottom = stemTop + 3.2f * density
            canvas.drawLine(cx, stemTop, cx, stemBottom, micStrokePaint)
            canvas.drawLine(cx - 3.6f * density, stemBottom, cx + 3.6f * density, stemBottom, micStrokePaint)

            // Subtle 6dp glowing emerald ready dot on top-right rim when "你好 Landsoar" wake standby is active
            if (wakeStandby) {
                val dotOffset = (r - 1.5f * density) * 0.7071f
                val dotCx = cx + dotOffset
                val dotCy = cy - dotOffset
                val pulse = 0.5f + 0.5f * kotlin.math.sin(phase * Math.PI * 2.0).toFloat()
                wakeHaloPaint.color = Color.argb(
                    (55 + 65 * pulse).toInt(),
                    Color.red(COLOR_EMERALD),
                    Color.green(COLOR_EMERALD),
                    Color.blue(COLOR_EMERALD)
                )
                canvas.drawCircle(dotCx, dotCy, (4.8f + 0.9f * pulse) * density, wakeHaloPaint)
                canvas.drawCircle(dotCx, dotCy, 3.8f * density, wakeCutoutPaint)
                canvas.drawCircle(dotCx, dotCy, 3.0f * density, wakeDotPaint)
            }
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }
    }

    /**
     * Animated 26dp mini-aurora orb inside the expanded active pill.
     */
    private class MiniAuroraOrbView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val sweepMatrix = Matrix()
        private var sweep: SweepGradient? = null
        private var state: VisualState = VisualState.IDLE
        private var phase = 0f
        private var animator: ValueAnimator? = null

        init {
            isClickable = true
        }

        fun setVisualState(newState: VisualState, animating: Boolean) {
            if (state != newState) {
                state = newState
                rebuildShader()
            }
            if (animating) {
                if (animator == null) {
                    animator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 1600L
                        repeatCount = ValueAnimator.INFINITE
                        repeatMode = ValueAnimator.RESTART
                        interpolator = LinearInterpolator()
                        addUpdateListener {
                            phase = it.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                }
            } else {
                stopAnimation()
                phase = 0f
                invalidate()
            }
        }

        fun stopAnimation() {
            animator?.cancel()
            animator = null
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rebuildShader()
        }

        private fun rebuildShader() {
            if (width <= 0 || height <= 0) return
            val cx = width * 0.5f
            val cy = height * 0.5f
            val colors = when (state) {
                VisualState.LISTENING -> intArrayOf(COLOR_EMERALD, COLOR_AURORA_SKY, COLOR_AURORA_BLUE, COLOR_EMERALD)
                VisualState.CONFIRMATION -> intArrayOf(COLOR_AMBER, 0xFFFDE68A.toInt(), COLOR_AMBER)
                VisualState.ERROR -> intArrayOf(COLOR_CORAL_RED, 0xFFFCA5A5.toInt(), COLOR_CORAL_RED)
                else -> intArrayOf(COLOR_AURORA_BLUE, COLOR_AURORA_VIOLET, COLOR_AURORA_SKY, COLOR_AURORA_DEEP, COLOR_AURORA_BLUE)
            }
            sweep = SweepGradient(cx, cy, colors, null)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = minOf(cx, cy) - 1f * density
            if (r <= 0f) return

            val primary = when (state) {
                VisualState.LISTENING -> COLOR_EMERALD
                VisualState.CONFIRMATION -> COLOR_AMBER
                VisualState.ERROR -> COLOR_CORAL_RED
                else -> COLOR_AURORA_BLUE
            }
            val pulse = 0.5f + 0.5f * kotlin.math.sin(phase * Math.PI * 2.0).toFloat()

            haloPaint.color = Color.argb((45 + 65 * pulse).toInt(), Color.red(primary), Color.green(primary), Color.blue(primary))
            canvas.drawCircle(cx, cy, r * (0.78f + 0.20f * pulse), haloPaint)

            sweep?.let { s ->
                sweepMatrix.setRotate(phase * 360f, cx, cy)
                s.setLocalMatrix(sweepMatrix)
                ringPaint.shader = s
                canvas.drawCircle(cx, cy, r * 0.72f, ringPaint)
            }

            corePaint.color = primary
            canvas.drawCircle(cx, cy, r * (0.40f + 0.08f * pulse), corePaint)
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }
    }

    /**
     * Minimalist 30dp circular Stop icon button (#33F87171 circle + #F87171 rounded square).
     */
    private class StopIconButton(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_STOP_BG
        }
        private val squarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_CORAL_RED
        }
        private val squareRect = RectF()

        init {
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = minOf(cx, cy)
            canvas.drawCircle(cx, cy, r, bgPaint)

            val half = 4.6f * density
            squareRect.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(squareRect, 2.4f * density, 2.4f * density, squarePaint)
        }
    }
}
