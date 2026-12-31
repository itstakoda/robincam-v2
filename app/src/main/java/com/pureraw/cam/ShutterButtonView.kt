package com.pureraw.cam

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Solid white shutter button with animated press scale,
 * and glowing red progress arc for self-timer / AEB bracket / long-exposure saving.
 */
class ShutterButtonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var innerScale = 1f
    private var progress: Float = 0f // 0..1
    private var isBusy: Boolean = false
    private var countdownText: String? = null
    private var scaleAnim: ValueAnimator? = null
    private val density = resources.displayMetrics.density

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2001A")
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        textSize = 22f * density
        isFakeBoldText = true
    }

    private val arcRect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    fun setBusy(busy: Boolean, progressFraction: Float = 0f) {
        isBusy = busy
        progress = progressFraction.coerceIn(0f, 1f)
        innerPaint.color = if (busy) Color.parseColor("#E2001A") else Color.WHITE
        invalidate()
    }

    fun setCountdown(sec: Int?) {
        countdownText = sec?.toString()
        innerPaint.color = if (sec != null) Color.parseColor("#E2001A") else Color.WHITE
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> animateScale(0.84f)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animateScale(1f)
        }
        return super.onTouchEvent(event)
    }

    private fun animateScale(target: Float) {
        scaleAnim?.cancel()
        scaleAnim = ValueAnimator.ofFloat(innerScale, target).apply {
            duration = 160
            interpolator = OvershootInterpolator(1.6f)
            addUpdateListener {
                innerScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = (minOf(width, height) / 2f) - 4f * density
        if (maxR <= 0f) return

        // Solid white disc; while saving it shrinks to leave room for the progress arc
        val innerR = (if (isBusy) maxR - 6.5f * density else maxR) * innerScale
        canvas.drawCircle(cx, cy, innerR, innerPaint)

        // Active red progress arc
        if (isBusy) {
            arcRect.set(cx - maxR, cy - maxR, cx + maxR, cy + maxR)
            val sweep = (if (progress > 0f) progress else 0.25f) * 360f
            canvas.drawArc(arcRect, -90f, sweep, false, progressPaint)
        }

        // Countdown number inside shutter
        val label = countdownText
        if (label != null) {
            val fm = textPaint.fontMetrics
            val textY = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, cx, textY, textPaint)
        }
    }
}
