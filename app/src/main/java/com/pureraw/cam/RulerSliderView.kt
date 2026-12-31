package com.pureraw.cam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/**
 * Tactile horizontal tick-mark ruler slider inspired by Pixel Camera Pro & Sony Alpha Photo Pro.
 * Smoothly scrubs values from 0..maxProgress with subtle haptic clock ticks.
 */
class RulerSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var maxProgress: Int = 100
        set(value) {
            field = value.coerceAtLeast(1)
            progress = progress.coerceIn(0, field)
            invalidate()
        }

    var progress: Int = 50
        set(value) {
            val clamped = value.coerceIn(0, maxProgress)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var label: String = ""

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 13f * resources.displayMetrics.density
        typeface = android.graphics.Typeface.MONOSPACE
        fontFeatureSettings = "tnum"
    }

    /** Distance between two steps, used for both drawing and dragging so ticks follow the finger. */
    private val stepPx: Float
        get() = resources.displayMetrics.density * if (maxProgress <= 60) 18f else 6f

    var onProgressChanged: ((progress: Int, fromUser: Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var lastTouchX = 0f
    private var dragRemainder = 0f

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 255, 255, 255)
        strokeWidth = 1.4f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val activeIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2001A")
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                dragRemainder = 0f
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                val pixelsPerUnit = stepPx
                if (pixelsPerUnit > 0f) {
                    // Keep the fraction, so slow drags still move short dials
                    dragRemainder -= dx / pixelsPerUnit
                    val steps = dragRemainder.toInt()
                    dragRemainder -= steps
                    val newVal = (progress + steps).coerceIn(0, maxProgress)
                    if (newVal != progress) {
                        progress = newVal
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onProgressChanged?.invoke(progress, true)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        if (w <= 0f || h <= 0f) return

        val alphaScale = if (isEnabled) 1f else 0.35f
        val tickY = h * 0.66f

        for (i in 0..maxProgress) {
            val x = cx + (i - progress) * stepPx
            if (x < 0f || x > w) continue

            val fade = (1f - kotlin.math.abs(x - cx) / cx * 0.9f).coerceIn(0.12f, 1f) * alphaScale
            val isMajor = i % (if (maxProgress <= 60) 3 else 10) == 0
            val halfLen = if (isMajor) 9f * density else 5f * density

            val paint = if (isMajor) majorTickPaint else tickPaint
            paint.alpha = (fade * 255).toInt()
            canvas.drawLine(x, tickY - halfLen, x, tickY + halfLen, paint)
        }
        canvas.drawText(label, cx, 15f * density, labelPaint)

        // Fixed glowing red center indicator needle
        activeIndicatorPaint.alpha = (alphaScale * 255).toInt()
        canvas.drawLine(cx, tickY - 12f * density, cx, tickY + 12f * density, activeIndicatorPaint)
    }
}
