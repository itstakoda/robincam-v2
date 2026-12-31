package com.pureraw.cam

import android.graphics.ColorMatrix

/**
 * Rough viewfinder stand-in for each Look (saturation, contrast, tint). The saved JPEG is graded
 * by GlRenderer; a live GL preview is not built yet. RAW/DNG is never affected.
 */
fun LookProfile.previewMatrix(): ColorMatrix {
    val (saturation, contrast) = when (id) {
        // Original 9 looks (unmodified)
        "viv" -> 1.24f to 1.12f
        "nat" -> 0.90f to 1.00f
        "cls" -> 0.88f to 1.10f
        "cnt" -> 0.82f to 1.07f
        "etn" -> 0.85f to 0.93f
        "bw_nat" -> 0f to 1.06f
        "bw_hc" -> 0f to 1.35f
        "blu" -> 0f to 1.10f
        // Added calibrated Leica Looks
        "leica_classic_vivid" -> 1.12f to 1.08f
        "leica_contemporary" -> 0.90f to 1.07f
        "leica_desert_blue" -> 0.95f to 1.06f
        "leica_alpine_doc" -> 0.92f to 1.04f
        "leica_velvet_jewel" -> 1.10f to 1.10f
        "leica_bw_natural" -> 0f to 1.22f
        "leica_bw_hc_grain" -> 0f to 1.35f
        else -> 1.00f to 1.04f
    }
    val (r, g, b) = when (id) {
        // Original 9 looks
        "cls" -> Triple(1.04f, 1.00f, 0.92f)
        "cnt" -> Triple(1.00f, 0.98f, 1.03f)
        "etn" -> Triple(1.03f, 1.01f, 0.97f)
        "blu" -> Triple(0.62f, 0.84f, 1.16f)
        // Added calibrated Leica Looks
        "leica_classic_vivid" -> Triple(1.035f, 1.005f, 0.955f)
        "leica_contemporary" -> Triple(1.00f, 0.995f, 1.025f)
        "leica_desert_blue" -> Triple(1.015f, 0.995f, 1.02f)
        "leica_alpine_doc" -> Triple(0.985f, 0.985f, 0.99f)
        "leica_velvet_jewel" -> Triple(1.03f, 0.97f, 0.97f)
        else -> Triple(1f, 1f, 1f)
    }
    val t = 128f * (1f - contrast)
    return ColorMatrix().apply {
        setSaturation(saturation)
        postConcat(
            ColorMatrix(
                floatArrayOf(
                    contrast * r, 0f, 0f, 0f, t * r,
                    0f, contrast * g, 0f, 0f, t * g,
                    0f, 0f, contrast * b, 0f, t * b,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
}
