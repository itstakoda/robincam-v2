package com.pureraw.cam

import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.TextureView

/**
 * Matte glass panel background: a heavily blurred copy of the live viewfinder under a dark tint.
 * Done in the app because window blur is not available on every phone.
 */
class FrostedGlassDrawable(
    private val viewfinder: TextureView,
    private val cornerRadius: Float
) : Drawable() {

    private var blurred: Bitmap? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val basePaint = Paint().apply { color = Color.parseColor("#E61C1C1F") }
    private val tintPaint = Paint().apply { color = Color.parseColor("#99121214") }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#40FFFFFF")
    }
    private val path = Path()
    private val area = RectF()

    /** Takes a new viewfinder frame. Keeps the last one if none is available. */
    fun refresh() {
        val frame = if (viewfinder.isAvailable) viewfinder.getBitmap(WIDTH, HEIGHT) else null
        if (frame != null) {
            blurred = blur(frame)
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        area.set(bounds)
        path.reset()
        val r = cornerRadius
        path.addRoundRect(area, floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipPath(path)
        val frame = blurred
        if (frame == null) {
            canvas.drawRect(area, basePaint)
        } else {
            canvas.drawBitmap(frame, null, area, bitmapPaint)
            canvas.drawRect(area, tintPaint)
        }
        canvas.restore()
        canvas.drawPath(path, edgePaint)
    }

    // Box blur, three passes over a tiny frame
    private fun blur(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        var input = IntArray(w * h)
        var output = IntArray(w * h)
        source.getPixels(input, 0, w, 0, 0, w, h)
        repeat(3) {
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var r = 0
                    var g = 0
                    var b = 0
                    var n = 0
                    for (dy in -RADIUS..RADIUS) {
                        for (dx in -RADIUS..RADIUS) {
                            val c = input[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                            r += Color.red(c)
                            g += Color.green(c)
                            b += Color.blue(c)
                            n++
                        }
                    }
                    output[y * w + x] = Color.rgb(r / n, g / n, b / n)
                }
            }
            val swap = input
            input = output
            output = swap
        }
        return Bitmap.createBitmap(input, w, h, Bitmap.Config.ARGB_8888)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val WIDTH = 30
        const val HEIGHT = 40
        const val RADIUS = 2
    }
}
