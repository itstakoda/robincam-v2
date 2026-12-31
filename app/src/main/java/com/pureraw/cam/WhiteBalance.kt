package com.pureraw.cam

/**
 * Kelvin to RGB channel gains, using the sensor's own colour matrix (the same model DNG uses:
 * the camera's response to a white of that temperature, inverted). No Android types, so the
 * maths can be checked off the device.
 */
object WhiteBalance {
    const val MIN_KELVIN = 2300
    const val MAX_KELVIN = 10000
    const val STEP_KELVIN = 100

    /** CIE XYZ (Y = 1) of a black body at [kelvin], Kim et al. cubic fit (1667 to 25000 K). */
    fun whiteXyz(kelvin: Double): DoubleArray {
        val t = kelvin
        val x = if (t <= 4000.0) {
            -0.2661239e9 / (t * t * t) - 0.2343589e6 / (t * t) + 0.8776956e3 / t + 0.179910
        } else {
            -3.0258469e9 / (t * t * t) + 2.1070379e6 / (t * t) + 0.2226347e3 / t + 0.240390
        }
        val y = when {
            t <= 2222.0 -> -1.1063814 * x * x * x - 1.34811020 * x * x + 2.18555832 * x - 0.20219683
            t <= 4000.0 -> -0.9549476 * x * x * x - 1.37418593 * x * x + 2.09137015 * x - 0.16748867
            else -> 3.0817580 * x * x * x - 5.87338670 * x * x + 3.75112997 * x - 0.37001483
        }
        return doubleArrayOf(x / y, 1.0, (1.0 - x - y) / y)
    }

    /** Blends two 3x3 matrices (row major) calibrated at [t1] and [t2] kelvin, linear in 1/T. */
    fun interpolate(m1: DoubleArray, t1: Double, m2: DoubleArray, t2: Double, kelvin: Double): DoubleArray {
        if (t1 == t2) return m1
        val w = ((1.0 / kelvin - 1.0 / t2) / (1.0 / t1 - 1.0 / t2)).coerceIn(0.0, 1.0)
        return DoubleArray(9) { m1[it] * w + m2[it] * (1.0 - w) }
    }

    /** Red and blue gains relative to green that turn a [kelvin] white into neutral grey. */
    fun gains(xyzToCamera: DoubleArray, kelvin: Double): Pair<Float, Float> {
        val xyz = whiteXyz(kelvin)
        val camera = DoubleArray(3) { row ->
            (0..2).sumOf { col -> xyzToCamera[row * 3 + col] * xyz[col] }
        }
        val red = (camera[1] / camera[0].coerceAtLeast(1e-6)).coerceIn(1.0, 8.0)
        val blue = (camera[1] / camera[2].coerceAtLeast(1e-6)).coerceIn(1.0, 8.0)
        return red.toFloat() to blue.toFloat()
    }
}
