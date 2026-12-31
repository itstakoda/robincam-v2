package com.pureraw.cam

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Bitmap
import android.graphics.DashPathEffect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * Draws minimal overlays over the viewfinder:
 * - Composition grids (Rule of thirds, Golden ratio, Center crosshair)
 * - Electronic horizon level (snaps green when level within 1.5 degrees)
 * - Animated tap-to-focus reticle (white/green focusing, green AF locked)
 * - Red focus peaking edges
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var gridMode: GridMode = GridMode.THIRDS
    private var showLevel: Boolean = true
    private var rollDeg: Float = 0f
    private var pitchDeg: Float = 0f

    private var focusX: Float = -1f
    private var focusY: Float = -1f
    private var focusAlpha: Float = 0f
    private var focusScale: Float = 1f
    private var focusLocked: Boolean = false
    private var focusFailed: Boolean = false
    private var focusAnimator: ValueAnimator? = null
    private val hideFocusRunnable = Runnable { fadeOutFocus() }

    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 255, 255, 255)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
    }

    private var peakingMask: Bitmap? = null
    private val peakingRect = RectF()
    private val peakingPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun setPeaking(mask: Bitmap?) {
        if (mask == null && peakingMask == null) return
        peakingMask = mask
        invalidate()
    }

    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 255, 255, 255)
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    private val levelGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 255, 255, 255)
        strokeWidth = 1.2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
    }

    fun setGridMode(mode: GridMode) {
        if (gridMode != mode) {
            gridMode = mode
            invalidate()
        }
    }

    fun setShowLevel(show: Boolean) {
        if (showLevel != show) {
            showLevel = show
            invalidate()
        }
    }

    fun updateHorizon(rollDegrees: Float, pitchDegrees: Float) {
        // Low-pass smooth filter
        rollDeg = rollDeg * 0.78f + rollDegrees * 0.22f
        pitchDeg = pitchDeg * 0.78f + pitchDegrees * 0.22f
        if (showLevel) invalidate()
    }

    fun showFocusReticle(x: Float, y: Float, locked: Boolean = false) {
        removeCallbacks(hideFocusRunnable)
        focusAnimator?.cancel()
        focusX = x
        focusY = y
        focusLocked = locked
        focusFailed = false
        focusAlpha = 1f
        focusScale = 1.35f

        focusAnimator = ValueAnimator.ofFloat(1.35f, 1f).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                focusScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        postDelayed(hideFocusRunnable, if (locked) 2800L else 1800L)
        invalidate()
    }

    /** Half-press frame. locked = null while scanning. Stays visible until hideFocus(). */
    fun showHalfPress(locked: Boolean?) {
        removeCallbacks(hideFocusRunnable)
        focusAnimator?.cancel()
        if (focusX < 0f || focusY < 0f) {
            focusX = width / 2f
            focusY = height / 2f
        }
        focusLocked = locked == true
        focusFailed = locked == false
        focusScale = 1f
        focusAlpha = 1f
        invalidate()
    }

    fun hideFocus() {
        removeCallbacks(hideFocusRunnable)
        postDelayed(hideFocusRunnable, 250L)
    }

    fun resetFocusPoint() {
        focusX = -1f
        focusY = -1f
        invalidate()
    }

    private fun fadeOutFocus() {
        focusAnimator?.cancel()
        focusAnimator = ValueAnimator.ofFloat(focusAlpha, 0f).apply {
            duration = 300
            addUpdateListener {
                focusAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        peakingMask?.let {
            peakingRect.set(0f, 0f, w, h)
            canvas.drawBitmap(it, null, peakingRect, peakingPaint)
        }
        drawGrid(canvas, w, h)
        if (showLevel) drawHorizonLevel(canvas, w, h)
        if (focusAlpha > 0.01f && focusX >= 0f && focusY >= 0f) drawFocusReticle(canvas)
    }

    private fun drawGrid(canvas: Canvas, w: Float, h: Float) {
        when (gridMode) {
            GridMode.OFF -> Unit
            GridMode.THIRDS -> {
                canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
                canvas.drawLine(w * 2f / 3f, 0f, w * 2f / 3f, h, gridPaint)
                canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
                canvas.drawLine(0f, h * 2f / 3f, w, h * 2f / 3f, gridPaint)
            }
            GridMode.GOLDEN -> {
                val p1 = 0.382f
                val p2 = 0.618f
                canvas.drawLine(w * p1, 0f, w * p1, h, gridPaint)
                canvas.drawLine(w * p2, 0f, w * p2, h, gridPaint)
                canvas.drawLine(0f, h * p1, w, h * p1, gridPaint)
                canvas.drawLine(0f, h * p2, w, h * p2, gridPaint)
            }
            GridMode.CROSSHAIR -> {
                val cx = w / 2f
                val cy = h / 2f
                val arm = 18f * density
                canvas.drawLine(cx - arm, cy, cx + arm, cy, gridPaint)
                canvas.drawLine(cx, cy - arm, cx, cy + arm, gridPaint)
                canvas.drawCircle(cx, cy, 4f * density, gridPaint)
            }
        }
    }

    private fun drawHorizonLevel(canvas: Canvas, w: Float, h: Float) {
        val cx = w / 2f
        val cy = h / 2f
        val isLevel = abs(rollDeg) < 1.3f

        // Static reference ticks left and right
        val innerGap = 38f * density
        val outerGap = 54f * density
        canvas.drawLine(cx - outerGap, cy, cx - innerGap, cy, levelGuidePaint)
        canvas.drawLine(cx + innerGap, cy, cx + outerGap, cy, levelGuidePaint)

        levelPaint.color = if (isLevel) Color.parseColor("#5BD16A") else Color.argb(210, 255, 255, 255)
        levelPaint.strokeWidth = (if (isLevel) 2.2f else 1.6f) * density

        val clampedPitch = pitchDeg.coerceIn(-25f, 25f) * 1.4f * density
        canvas.save()
        canvas.translate(cx, cy + clampedPitch.coerceIn(-24f * density, 24f * density))
        canvas.rotate(-rollDeg.coerceIn(-45f, 45f))
        val barHalf = 28f * density
        canvas.drawLine(-barHalf, 0f, barHalf, 0f, levelPaint)
        canvas.restore()
    }

    private fun drawFocusReticle(canvas: Canvas) {
        val half = 26f * density * focusScale
        focusPaint.color = when {
            focusLocked -> Color.parseColor("#5BD16A")
            focusFailed -> Color.parseColor("#E2001A")
            else -> Color.WHITE
        }
        focusPaint.alpha = (focusAlpha * 240).toInt()
        canvas.drawRect(focusX - half, focusY - half, focusX + half, focusY + half, focusPaint)
    }
}
