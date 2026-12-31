package com.pureraw.cam

import android.graphics.Bitmap
import kotlin.math.abs

/** Marks sharp edges of a small preview snapshot in red. Preview only, never touches captures. */
object FocusPeaking {
    private const val EDGE_COLOR = 0xFFE2001A.toInt()
    private const val THRESHOLD = 36

    fun mask(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val luma = IntArray(w * h) {
            val p = pixels[it]
            (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
        val out = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                // Laplacian: responds to fine detail, much less to soft out-of-focus gradients
                val detail = abs(4 * luma[i] - luma[i - 1] - luma[i + 1] - luma[i - w] - luma[i + w])
                if (detail > THRESHOLD) out[i] = EDGE_COLOR
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
