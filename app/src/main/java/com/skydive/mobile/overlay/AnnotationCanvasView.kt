package com.skydive.mobile.overlay

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import com.skydive.mobile.accessibility.NodeTreeExtractor
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-screen transparent click-through Landsoar visual feedback layer:
 * - Apple-Intelligence-style 3-pass rotating SweepGradient screen-edge aura while actively listening/executing
 *   (smoothly ramps 0->1 in 280ms, 1->0 in 360ms; draws nothing at 0fps when idle)
 * - Silky aurora tap ripples & Freedive-inspired dark-haloed luminous swipe comet trails
 * - Frosted obsidian top status & bottom caption pills with ultra-fine hairline borders
 */
class AnnotationCanvasView(context: Context) : View(context) {

    private data class TapEffect(
        val x: Float,
        val y: Float,
        val label: String,
        val startMs: Long,
        val durationMs: Long = 960L
    )

    private data class SwipeEffect(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val label: String,
        val startMs: Long,
        val durationMs: Long = 1080L
    )

    private data class StatusBanner(
        val text: String,
        val latencyMs: Long?,
        val updatedAtMs: Long,
        val holdMs: Long = 3400L,
        val fadeMs: Long = 420L
    )

    private data class CaptionBanner(
        val text: String,
        val updatedAtMs: Long,
        val holdMs: Long = 4200L,
        val fadeMs: Long = 420L
    )

    companion object {
        // Unified Landsoar Flagship Design Tokens
        private const val COLOR_FROSTED_PILL = 0xE611141D.toInt()
        private const val COLOR_CONTRAST_HALO = 0xFF090B10.toInt()
        private const val COLOR_HAIRLINE_WHITE = 0xFFFFFFFF.toInt()
        private const val COLOR_AURORA_BLUE = 0xFF60A5FA.toInt()
        private const val COLOR_AURORA_SKY = 0xFF38BDF8.toInt()
        private const val COLOR_AURORA_VIOLET = 0xFFA78BFA.toInt()
        private const val COLOR_AURORA_INDIGO = 0xFF818CF8.toInt()
        private const val COLOR_EMERALD = 0xFF34D399.toInt()
        private const val COLOR_EMERALD_SOFT_BG = 0x2634D399
        private const val COLOR_TEXT_PRIMARY = 0xFFF4F6FA.toInt()
        private const val COLOR_TEXT_SUBTLE = 0xFFCBD5E1.toInt()

        private val EXEC_AURA_COLORS = intArrayOf(
            COLOR_AURORA_BLUE,
            COLOR_AURORA_VIOLET,
            COLOR_AURORA_SKY,
            COLOR_AURORA_INDIGO,
            COLOR_AURORA_BLUE
        )
        private val LISTEN_AURA_COLORS = intArrayOf(
            COLOR_EMERALD,
            COLOR_AURORA_SKY,
            COLOR_AURORA_BLUE,
            COLOR_EMERALD
        )

        private const val GLOW_FADE_IN_MS = 280f
        private const val GLOW_FADE_OUT_MS = 360f
        private const val MAX_CONCURRENT_EFFECTS = 6
    }

    private val density = resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())

    private val tapEffects = ArrayList<TapEffect>(4)
    private val swipeEffects = ArrayList<SwipeEffect>(4)
    private var statusBanner: StatusBanner? = null
    private var captionBanner: CaptionBanner? = null

    // Active screen-edge aura state (0fps when inactive and faded out)
    private var edgeGlowActive = false
    private var edgeGlowListening = false
    private var glowIntensity = 0f
    private var glowPhaseDeg = 0f
    private var lastGlowTickMs = 0L

    private var cachedExecSweep: SweepGradient? = null
    private var cachedListenSweep: SweepGradient? = null
    private var cachedSweepW = 0
    private var cachedSweepH = 0
    private val sweepMatrix = Matrix()
    private val edgeRect = RectF()

    private val fadeWakeupRunnable = Runnable { invalidate() }

    // 3-pass Apple-Intelligence screen-edge aura paints
    private val edgeOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(14f)
        maskFilter = BlurMaskFilter(dp(12f), BlurMaskFilter.Blur.NORMAL)
    }

    private val edgeMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(6f)
        maskFilter = BlurMaskFilter(dp(5f), BlurMaskFilter.Blur.NORMAL)
    }

    private val edgeSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val swipeHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val swipeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_FROSTED_PILL
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textSize = sp(12f)
        isFakeBoldText = true
    }

    private val statusTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textSize = sp(13f)
        isFakeBoldText = true
    }

    private val latencyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_EMERALD
        textSize = sp(11.5f)
        isFakeBoldText = true
    }

    private val captionTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_SUBTLE
        textSize = sp(13f)
    }

    private val tempRect = RectF()
    private val arrowPath = Path()

    init {
        contentDescription = NodeTreeExtractor.OWN_OVERLAY_TAG
        accessibilityPaneTitle = NodeTreeExtractor.OWN_OVERLAY_TAG
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedExecSweep = null
        cachedListenSweep = null
        cachedSweepW = 0
        cachedSweepH = 0
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
            tapEffects.clear()
            swipeEffects.clear()
            invalidate()
        }
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun setActiveEdgeGlow(active: Boolean, listening: Boolean = false) {
        runOnUi {
            val changed = (edgeGlowActive != active) || (edgeGlowListening != listening)
            edgeGlowActive = active
            edgeGlowListening = listening
            if (changed) {
                if (lastGlowTickMs == 0L) {
                    lastGlowTickMs = SystemClock.uptimeMillis()
                }
                invalidate()
            }
        }
    }

    fun showTap(x: Int, y: Int, label: String = "") {
        runOnUi {
            val now = SystemClock.uptimeMillis()
            if (tapEffects.size >= MAX_CONCURRENT_EFFECTS) {
                tapEffects.removeAt(0)
            }
            tapEffects.add(TapEffect(x.toFloat(), y.toFloat(), label.trim(), now))
            invalidate()
        }
    }

    fun showSwipe(x1: Int, y1: Int, x2: Int, y2: Int, label: String = "") {
        runOnUi {
            val now = SystemClock.uptimeMillis()
            if (swipeEffects.size >= MAX_CONCURRENT_EFFECTS) {
                swipeEffects.removeAt(0)
            }
            swipeEffects.add(
                SwipeEffect(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), label.trim(), now)
            )
            invalidate()
        }
    }

    fun showStatus(text: String, latencyMs: Long? = null) {
        runOnUi {
            val clean = text.trim()
            statusBanner = if (clean.isEmpty() && latencyMs == null) {
                null
            } else {
                StatusBanner(
                    text = clean,
                    latencyMs = latencyMs,
                    updatedAtMs = SystemClock.uptimeMillis()
                )
            }
            invalidate()
        }
    }

    fun showCaption(text: String) {
        runOnUi {
            val clean = text.trim()
            captionBanner = if (clean.isEmpty()) {
                null
            } else {
                CaptionBanner(
                    text = clean,
                    updatedAtMs = SystemClock.uptimeMillis()
                )
            }
            invalidate()
        }
    }

    fun clearAnnotations() {
        runOnUi {
            tapEffects.clear()
            swipeEffects.clear()
            statusBanner = null
            captionBanner = null
            edgeGlowActive = false
            glowIntensity = 0f
            lastGlowTickMs = 0L
            mainHandler.removeCallbacks(fadeWakeupRunnable)
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        var needsContinuousFrame = false
        var nextScheduledWakeMs = Long.MAX_VALUE

        // 0. Draw Apple-Intelligence-style active screen-edge aura (0fps when inactive & faded)
        if (edgeGlowActive || glowIntensity > 0.005f) {
            val dt = if (lastGlowTickMs == 0L) 16L else (now - lastGlowTickMs).coerceIn(1L, 64L)
            lastGlowTickMs = now

            glowIntensity = if (edgeGlowActive) {
                (glowIntensity + dt / GLOW_FADE_IN_MS).coerceAtMost(1f)
            } else {
                (glowIntensity - dt / GLOW_FADE_OUT_MS).coerceAtLeast(0f)
            }
            glowPhaseDeg = (glowPhaseDeg + dt * 0.085f) % 360f

            if (glowIntensity > 0.005f) {
                drawScreenEdgeAura(canvas, glowIntensity, glowPhaseDeg, edgeGlowListening)
                needsContinuousFrame = true
            } else {
                glowIntensity = 0f
                lastGlowTickMs = 0L
            }
        } else {
            lastGlowTickMs = 0L
        }

        // 1. Draw delicate aurora tap ripples
        val tapIt = tapEffects.iterator()
        while (tapIt.hasNext()) {
            val effect = tapIt.next()
            val elapsed = now - effect.startMs
            if (elapsed >= effect.durationMs) {
                tapIt.remove()
                continue
            }
            drawTapEffect(canvas, effect, (elapsed.toFloat() / effect.durationMs).coerceIn(0f, 1f))
            needsContinuousFrame = true
        }

        // 2. Draw contrast-haloed luminous swipe comet trails
        val swipeIt = swipeEffects.iterator()
        while (swipeIt.hasNext()) {
            val effect = swipeIt.next()
            val elapsed = now - effect.startMs
            if (elapsed >= effect.durationMs) {
                swipeIt.remove()
                continue
            }
            drawSwipeEffect(canvas, effect, (elapsed.toFloat() / effect.durationMs).coerceIn(0f, 1f))
            needsContinuousFrame = true
        }

        // 3. Draw minimalist frosted top status + latency pill
        statusBanner?.let { banner ->
            val elapsed = now - banner.updatedAtMs
            val total = banner.holdMs + banner.fadeMs
            if (elapsed >= total) {
                statusBanner = null
            } else {
                val alpha = if (elapsed <= banner.holdMs) {
                    nextScheduledWakeMs = min(nextScheduledWakeMs, banner.holdMs - elapsed + 16L)
                    1f
                } else {
                    needsContinuousFrame = true
                    (1f - (elapsed - banner.holdMs).toFloat() / banner.fadeMs).coerceIn(0f, 1f)
                }
                drawStatusBanner(canvas, banner, alpha)
            }
        }

        // 4. Draw minimalist frosted bottom caption pill
        captionBanner?.let { banner ->
            val elapsed = now - banner.updatedAtMs
            val total = banner.holdMs + banner.fadeMs
            if (elapsed >= total) {
                captionBanner = null
            } else {
                val alpha = if (elapsed <= banner.holdMs) {
                    nextScheduledWakeMs = min(nextScheduledWakeMs, banner.holdMs - elapsed + 16L)
                    1f
                } else {
                    needsContinuousFrame = true
                    (1f - (elapsed - banner.holdMs).toFloat() / banner.fadeMs).coerceIn(0f, 1f)
                }
                drawCaptionBanner(canvas, banner, alpha)
            }
        }

        mainHandler.removeCallbacks(fadeWakeupRunnable)
        if (needsContinuousFrame) {
            postInvalidateOnAnimation()
        } else if (nextScheduledWakeMs < Long.MAX_VALUE) {
            mainHandler.postDelayed(fadeWakeupRunnable, nextScheduledWakeMs.coerceAtLeast(16L))
        }
    }

    private fun drawScreenEdgeAura(canvas: Canvas, intensity: Float, phaseDeg: Float, listening: Boolean) {
        if (width <= 0 || height <= 0) return
        val cx = width * 0.5f
        val cy = height * 0.5f

        if (cachedSweepW != width || cachedSweepH != height || cachedExecSweep == null || cachedListenSweep == null) {
            cachedExecSweep = SweepGradient(cx, cy, EXEC_AURA_COLORS, null)
            cachedListenSweep = SweepGradient(cx, cy, LISTEN_AURA_COLORS, null)
            cachedSweepW = width
            cachedSweepH = height
        }

        val shader = (if (listening) cachedListenSweep else cachedExecSweep) ?: return
        sweepMatrix.setRotate(phaseDeg, cx, cy)
        shader.setLocalMatrix(sweepMatrix)

        val inset = dp(1f)
        val corner = dp(30f)
        edgeRect.set(inset, inset, width - inset, height - inset)

        // Pass 1: Outer diffuse bloom
        edgeOuterPaint.shader = shader
        edgeOuterPaint.alpha = (255 * 0.30f * intensity).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(edgeRect, corner, corner, edgeOuterPaint)

        // Pass 2: Mid glow
        edgeMidPaint.shader = shader
        edgeMidPaint.alpha = (255 * 0.52f * intensity).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(edgeRect, corner, corner, edgeMidPaint)

        // Pass 3: Crisp luminous edge sheen
        edgeSheenPaint.shader = shader
        edgeSheenPaint.alpha = (255 * 0.78f * intensity).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(edgeRect, corner, corner, edgeSheenPaint)
    }

    private fun drawTapEffect(canvas: Canvas, effect: TapEffect, t: Float) {
        val eased = easeOutCubic(t)
        val fade = if (t < 0.22f) 1f else (1f - (t - 0.22f) / 0.78f).coerceIn(0f, 1f)

        // Soft subtle aurora radial halo
        fillPaint.color = withAlpha(COLOR_AURORA_BLUE, fade * 0.20f)
        canvas.drawCircle(effect.x, effect.y, dp(14f) + dp(10f) * eased, fillPaint)

        // Delicate outer aurora-blue expanding ring
        val outerRadius = dp(10f) + dp(38f) * eased
        ringPaint.color = withAlpha(COLOR_AURORA_BLUE, fade * 0.88f)
        ringPaint.strokeWidth = dp(1.8f) * (1f - 0.35f * t)
        canvas.drawCircle(effect.x, effect.y, outerRadius, ringPaint)

        // Delicate inner violet expanding ring
        val innerRadius = dp(6f) + dp(20f) * eased
        ringPaint.color = withAlpha(COLOR_AURORA_VIOLET, fade * 0.90f)
        ringPaint.strokeWidth = dp(1.1f)
        canvas.drawCircle(effect.x, effect.y, innerRadius, ringPaint)

        // Crisp luminous white core dot
        fillPaint.color = withAlpha(COLOR_TEXT_PRIMARY, fade)
        canvas.drawCircle(effect.x, effect.y, dp(3.5f), fillPaint)

        if (effect.label.isNotEmpty()) {
            val tagY = if (effect.y > dp(120f)) effect.y - dp(40f) else effect.y + dp(44f)
            drawFloatingTag(canvas, effect.x, tagY, effect.label, fade)
        }
    }

    private fun drawSwipeEffect(canvas: Canvas, effect: SwipeEffect, t: Float) {
        val travelProgress = easeOutCubic((t / 0.38f).coerceIn(0f, 1f))
        val fade = if (t < 0.45f) 1f else (1f - (t - 0.45f) / 0.55f).coerceIn(0f, 1f)

        val curX = effect.x1 + (effect.x2 - effect.x1) * travelProgress
        val curY = effect.y1 + (effect.y2 - effect.y1) * travelProgress

        // Freedive-inspired subtle dark contrast halo (keeps trail crisp on bright white apps)
        swipeHaloPaint.strokeWidth = dp(5.5f)
        swipeHaloPaint.color = withAlpha(COLOR_CONTRAST_HALO, fade * 0.42f)
        canvas.drawLine(effect.x1, effect.y1, curX, curY, swipeHaloPaint)

        // Sleek aurora comet gradient stroke (blue -> violet -> white-hot tip)
        swipeCorePaint.strokeWidth = dp(3.0f)
        swipeCorePaint.shader = LinearGradient(
            effect.x1,
            effect.y1,
            curX,
            curY,
            intArrayOf(
                withAlpha(COLOR_AURORA_BLUE, fade * 0.45f),
                withAlpha(COLOR_AURORA_VIOLET, fade * 0.90f),
                withAlpha(COLOR_TEXT_PRIMARY, fade)
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawLine(effect.x1, effect.y1, curX, curY, swipeCorePaint)
        swipeCorePaint.shader = null

        // Subtle start anchor dot
        fillPaint.color = withAlpha(COLOR_AURORA_BLUE, fade * 0.78f)
        canvas.drawCircle(effect.x1, effect.y1, dp(4.0f), fillPaint)

        // Delicate directional chevron arrowhead
        val angle = atan2((effect.y2 - effect.y1).toDouble(), (effect.x2 - effect.x1).toDouble())
        val headLen = dp(13f)
        val spread = Math.toRadians(27.0)
        val leftX = curX - (headLen * cos(angle - spread)).toFloat()
        val leftY = curY - (headLen * sin(angle - spread)).toFloat()
        val rightX = curX - (headLen * cos(angle + spread)).toFloat()
        val rightY = curY - (headLen * sin(angle + spread)).toFloat()

        arrowPath.reset()
        arrowPath.moveTo(leftX, leftY)
        arrowPath.lineTo(curX, curY)
        arrowPath.lineTo(rightX, rightY)

        swipeHaloPaint.strokeWidth = dp(5.0f)
        canvas.drawPath(arrowPath, swipeHaloPaint)

        swipeCorePaint.color = withAlpha(COLOR_TEXT_PRIMARY, fade)
        swipeCorePaint.strokeWidth = dp(2.6f)
        canvas.drawPath(arrowPath, swipeCorePaint)

        if (effect.label.isNotEmpty()) {
            val midX = (effect.x1 + effect.x2) * 0.5f
            val midY = (effect.y1 + effect.y2) * 0.5f - dp(22f)
            drawFloatingTag(canvas, midX, midY, effect.label, fade)
        }
    }

    private fun drawFloatingTag(canvas: Canvas, centerX: Float, centerY: Float, text: String, alpha: Float) {
        val display = if (text.length > 20) text.take(19) + "…" else text
        val textW = labelTextPaint.measureText(display)
        val padH = dp(10f)
        val padV = dp(5f)
        val fm = labelTextPaint.fontMetrics
        val textH = fm.descent - fm.ascent

        val pillW = textW + padH * 2f
        val pillH = textH + padV * 2f
        val margin = dp(12f)
        val left = (centerX - pillW * 0.5f).coerceIn(margin, max(margin, width - pillW - margin))
        val top = (centerY - pillH * 0.5f).coerceIn(dp(48f), max(dp(48f), height - pillH - dp(48f)))

        tempRect.set(left, top, left + pillW, top + pillH)
        val radius = pillH * 0.5f

        pillBgPaint.color = withAlpha(COLOR_FROSTED_PILL, alpha * 0.94f)
        canvas.drawRoundRect(tempRect, radius, radius, pillBgPaint)

        pillBorderPaint.color = withAlpha(COLOR_HAIRLINE_WHITE, alpha * 0.16f)
        canvas.drawRoundRect(tempRect, radius, radius, pillBorderPaint)

        labelTextPaint.color = withAlpha(COLOR_TEXT_PRIMARY, alpha)
        val baseline = top + padV - fm.ascent
        canvas.drawText(display, left + padH, baseline, labelTextPaint)
    }

    private fun drawStatusBanner(canvas: Canvas, banner: StatusBanner, alpha: Float) {
        if (width <= 0) return

        val latencyStr = banner.latencyMs?.let { "${it}ms" }
        val maxBannerW = width - dp(40f)
        val dotRadius = dp(3.5f)
        val padH = dp(14f)
        val padV = dp(7.5f)
        val gap = dp(8f)

        val latencyBadgeW = if (latencyStr != null) {
            latencyTextPaint.measureText(latencyStr) + dp(12f)
        } else {
            0f
        }

        val reservedW = padH * 2f + dotRadius * 2f + gap + if (latencyStr != null) latencyBadgeW + gap else 0f
        val availTextW = (maxBannerW - reservedW).coerceAtLeast(dp(60f))
        val displayText = ellipsize(banner.text, statusTextPaint, availTextW)
        val textW = statusTextPaint.measureText(displayText)

        val pillW = (reservedW + textW).coerceAtMost(maxBannerW)
        val fm = statusTextPaint.fontMetrics
        val pillH = (fm.descent - fm.ascent) + padV * 2f

        val topY = getStatusBarOffsetPx() + dp(10f)
        val leftX = (width - pillW) * 0.5f

        tempRect.set(leftX, topY, leftX + pillW, topY + pillH)
        val radius = pillH * 0.5f

        pillBgPaint.color = withAlpha(COLOR_FROSTED_PILL, alpha * 0.94f)
        canvas.drawRoundRect(tempRect, radius, radius, pillBgPaint)

        pillBorderPaint.color = withAlpha(COLOR_HAIRLINE_WHITE, alpha * 0.14f)
        canvas.drawRoundRect(tempRect, radius, radius, pillBorderPaint)

        val dotCx = leftX + padH + dotRadius
        val dotCy = topY + pillH * 0.5f
        val dotColor = when {
            latencyStr != null -> COLOR_EMERALD
            edgeGlowListening -> COLOR_EMERALD
            else -> COLOR_AURORA_BLUE
        }
        fillPaint.color = withAlpha(dotColor, alpha)
        canvas.drawCircle(dotCx, dotCy, dotRadius, fillPaint)

        statusTextPaint.color = withAlpha(COLOR_TEXT_PRIMARY, alpha)
        val textX = dotCx + dotRadius + gap
        val baseline = topY + (pillH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
        canvas.drawText(displayText, textX, baseline, statusTextPaint)

        if (latencyStr != null) {
            val badgeLeft = leftX + pillW - padH - latencyBadgeW
            val badgeTop = topY + dp(4f)
            val badgeBottom = topY + pillH - dp(4f)
            tempRect.set(badgeLeft, badgeTop, badgeLeft + latencyBadgeW, badgeBottom)
            fillPaint.color = withAlpha(COLOR_EMERALD_SOFT_BG, alpha)
            canvas.drawRoundRect(tempRect, (badgeBottom - badgeTop) * 0.5f, (badgeBottom - badgeTop) * 0.5f, fillPaint)

            latencyTextPaint.color = withAlpha(COLOR_EMERALD, alpha)
            val lfm = latencyTextPaint.fontMetrics
            val lBaseline = badgeTop + ((badgeBottom - badgeTop) - (lfm.descent - lfm.ascent)) * 0.5f - lfm.ascent
            val lTextW = latencyTextPaint.measureText(latencyStr)
            canvas.drawText(latencyStr, badgeLeft + (latencyBadgeW - lTextW) * 0.5f, lBaseline, latencyTextPaint)
        }
    }

    private fun drawCaptionBanner(canvas: Canvas, banner: CaptionBanner, alpha: Float) {
        if (width <= 0 || height <= 0) return

        val maxBannerW = width - dp(44f)
        val padH = dp(16f)
        val padV = dp(9.5f)
        val availW = (maxBannerW - padH * 2f).coerceAtLeast(dp(100f))

        val lines = wrapUpToTwoLines(banner.text, captionTextPaint, availW)
        val fm = captionTextPaint.fontMetrics
        val lineH = fm.descent - fm.ascent
        val lineGap = dp(3f)

        val maxLineW = lines.maxOfOrNull { captionTextPaint.measureText(it) } ?: 0f
        val pillW = (maxLineW + padH * 2f).coerceAtMost(maxBannerW)
        val pillH = padV * 2f + lineH * lines.size + lineGap * (lines.size - 1).coerceAtLeast(0)

        val bottomMargin = getNavBarOffsetPx() + dp(26f)
        val topY = (height - bottomMargin - pillH).coerceAtLeast(dp(120f))
        val leftX = (width - pillW) * 0.5f

        tempRect.set(leftX, topY, leftX + pillW, topY + pillH)
        val radius = dp(18f)

        pillBgPaint.color = withAlpha(COLOR_FROSTED_PILL, alpha * 0.94f)
        canvas.drawRoundRect(tempRect, radius, radius, pillBgPaint)

        pillBorderPaint.color = withAlpha(COLOR_HAIRLINE_WHITE, alpha * 0.14f)
        canvas.drawRoundRect(tempRect, radius, radius, pillBorderPaint)

        captionTextPaint.color = withAlpha(COLOR_TEXT_SUBTLE, alpha)
        var cursorY = topY + padV - fm.ascent
        for (line in lines) {
            val lw = captionTextPaint.measureText(line)
            canvas.drawText(line, leftX + (pillW - lw) * 0.5f, cursorY, captionTextPaint)
            cursorY += lineH + lineGap
        }
    }

    private fun wrapUpToTwoLines(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (paint.measureText(text) <= maxWidth) return listOf(text)
        val firstCount = paint.breakText(text, true, maxWidth, null).coerceAtLeast(1)
        val line1 = text.substring(0, firstCount).trimEnd()
        val remaining = text.substring(firstCount).trimStart()
        if (remaining.isEmpty()) return listOf(line1)
        val line2 = ellipsize(remaining, paint, maxWidth)
        return listOf(line1, line2)
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellW = paint.measureText(ellipsis)
        val count = paint.breakText(text, true, (maxWidth - ellW).coerceAtLeast(0f), null)
        return if (count <= 0) ellipsis else text.substring(0, count).trimEnd() + ellipsis
    }

    private fun getStatusBarOffsetPx(): Float {
        val insetTop = runCatching {
            rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
        }.getOrDefault(0)
        return if (insetTop > 0) insetTop.toFloat() else dp(34f)
    }

    private fun getNavBarOffsetPx(): Float {
        val insetBottom = runCatching {
            rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0
        }.getOrDefault(0)
        return if (insetBottom > 0) insetBottom.toFloat() else dp(36f)
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    private fun withAlpha(color: Int, factor: Float): Int {
        val baseA = Color.alpha(color)
        val newA = (baseA * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return Color.argb(newA, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacksAndMessages(null)
        tapEffects.clear()
        swipeEffects.clear()
        statusBanner = null
        captionBanner = null
        edgeGlowActive = false
        glowIntensity = 0f
        cachedExecSweep = null
        cachedListenSweep = null
        super.onDetachedFromWindow()
    }
}
