package com.pureraw.cam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Non-blocking background helper that converts camera preview frames into a
 * single-channel depth/subject mask (0 = near/subject, 255 = far/background)
 * for Pass 2's uDepthTexture.
 *
 * Swap in your bundled LiteRT `.tflite` model (e.g. selfie_multiclass.tflite or
 * midas_v2_1_small.tflite) inside runLiteRtInference() without changing GlRenderer.
 */
class DepthEstimatorHelper(
    private val context: Context,
    private val onDepthReady: (ByteBuffer, Int, Int) -> Unit
) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val isBusy = AtomicBoolean(false)

    @Volatile var enabled: Boolean = false

    fun start() {
        if (thread != null) return
        thread = HandlerThread("DepthEstimatorThread").apply { start() }
        handler = Handler(thread!!.looper)
    }

    /**
     * Submits a downscaled preview frame asynchronously. Drops the frame if
     * the previous inference is still running so the camera never lags.
     */
    fun submitFrame(frame: Bitmap, targetWidth: Int = 160, targetHeight: Int = 120) {
        if (!enabled || handler == null || !isBusy.compareAndSet(false, true)) return

        val scaled = Bitmap.createScaledBitmap(frame, targetWidth, targetHeight, true)
        handler?.post {
            try {
                val depthBuffer = runLiteRtInference(scaled, targetWidth, targetHeight)
                onDepthReady(depthBuffer, targetWidth, targetHeight)
            } finally {
                scaled.recycle()
                isBusy.set(false)
            }
        }
    }

    /**
     * Placeholder fallback gradient (centered subject heuristic) so Aperture Mode
     * compiles and renders immediately before a .tflite model is placed in assets/.
     */
    private fun runLiteRtInference(bitmap: Bitmap, w: Int, h: Int): ByteBuffer {
        val out = ByteBuffer.allocateDirect(w * h)
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        for (y in 0 until h) {
            val ny = y.toFloat() / (h - 1)
            for (x in 0 until w) {
                val nx = x.toFloat() / (w - 1)
                val dx = (nx - 0.5f) * 1.4f
                val dy = (ny - 0.45f) * 1.2f
                val radial = sqrt(dx * dx + dy * dy).coerceIn(0f, 1f)

                val p = pixels[y * w + x]
                val luma = (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f
                val depth = (radial * 0.85f + (1f - luma) * 0.15f).coerceIn(0.05f, 1.0f)
                out.put((depth * 255f).toInt().toByte())
            }
        }
        out.flip()
        return out
    }

    fun release() {
        enabled = false
        thread?.quitSafely()
        thread = null
        handler = null
    }
}
