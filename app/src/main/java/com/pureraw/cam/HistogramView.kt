package com.pureraw.cam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Compact live RGB + Luminance histogram for ETTR (Expose To The Right) RAW shooting.
 * Derived strictly from a tiny preview TextureView snapshot (zero Camera2 RAW pipeline impact).
 */
class HistogramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val bins = 64
    private val rBins = FloatArray(bins)
    private val gBins = FloatArray(bins)
    private val bBins = FloatArray(bins)
    private val lBins = FloatArray(bins)
    private var clipPct: Float = 0f

    private val density = resources.displayMetrics.density
    private val bgRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 12, 13, 16)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 255, 255, 255)
        strokeWidth = 0.8f * density
        style = Paint.Style.STROKE
    }
    private val rPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 255, 82, 82)
        style = Paint.Style.FILL
    }
    private val gPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 76, 175, 80)
        style = Paint.Style.FILL
    }
    private val bPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 68, 138, 255)
        style = Paint.Style.FILL
    }
    private val lLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 245, 245, 247)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val clipDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5252")
        style = Paint.Style.FILL
    }
    private val path = Path()

    fun updateFromBitmap(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        if (count <= 0) return

        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val rRaw = IntArray(bins)
        val gRaw = IntArray(bins)
        val bRaw = IntArray(bins)
        val lRaw = IntArray(bins)
        var clipped = 0

        for (p in pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val l = (r * 77 + g * 150 + b * 29) shr 8

            if (r >= 253 || g >= 253 || b >= 253) clipped++
            rRaw[r shr 2]++
            gRaw[g shr 2]++
            bRaw[b shr 2]++
            lRaw[l shr 2]++
        }

        var maxVal = 1f
        for (i in 0 until bins) {
            if (rRaw[i] > maxVal) maxVal = rRaw[i].toFloat()
            if (gRaw[i] > maxVal) maxVal = gRaw[i].toFloat()
            if (bRaw[i] > maxVal) maxVal = bRaw[i].toFloat()
            if (lRaw[i] > maxVal) maxVal = lRaw[i].toFloat()
        }

        // Gentle clamp so one huge spike doesn't flatten the entire curve
        val norm = maxVal * 0.92f
        for (i in 0 until bins) {
            rBins[i] = (rRaw[i] / norm).coerceIn(0f, 1f)
            gBins[i] = (gRaw[i] / norm).coerceIn(0f, 1f)
            bBins[i] = (bRaw[i] / norm).coerceIn(0f, 1f)
            lBins[i] = (lRaw[i] / norm).coerceIn(0f, 1f)
        }
        clipPct = (clipped.toFloat() / count.toFloat()) * 100f
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 4f * density
        val radius = 2f * density
        bgRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(bgRect, radius, radius, bgPaint)
        canvas.drawRoundRect(bgRect, radius, radius, borderPaint)

        val graphW = w - pad * 2
        val graphH = h - pad * 2
        val step = graphW / (bins - 1)

        drawChannel(canvas, rBins, rPaint, pad, graphH, step, close = true)
        drawChannel(canvas, gBins, gPaint, pad, graphH, step, close = true)
        drawChannel(canvas, bBins, bPaint, pad, graphH, step, close = true)
        drawChannel(canvas, lBins, lLinePaint, pad, graphH, step, close = false)

        // Highlight clipping indicator dot (red when > 1.5% pixels clipped near 253+)
        if (clipPct > 1.5f) {
            canvas.drawCircle(w - 8f * density, 8f * density, 3.2f * density, clipDotPaint)
        }
    }

    private fun drawChannel(
        canvas: Canvas,
        data: FloatArray,
        paint: Paint,
        pad: Float,
        graphH: Float,
        step: Float,
        close: Boolean
    ) {
        path.reset()
        val baseY = pad + graphH
        if (close) path.moveTo(pad, baseY)
        for (i in 0 until bins) {
            val x = pad + i * step
            val y = baseY - data[i] * graphH
            if (i == 0 && !close) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (close) {
            path.lineTo(pad + (bins - 1) * step, baseY)
            path.close()
        }
        canvas.drawPath(path, paint)
    }
}
