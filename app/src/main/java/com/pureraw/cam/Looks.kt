package com.pureraw.cam

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

data class LookProfile(
    val id: String,
    val code: String,
    val title: String,
    val description: String,
    val lutAssetPath: String? = null,
    val defaultIntensity: Float = 1.0f,
    val clarityStrength: Float = 0.25f,
    val grainStrength: Float = 0.01f,
    val vignetteStrength: Float = 0.15f,
    val notes: String = "",
    val isMonochrome: Boolean = false
) {
    // Compatibility aliases for callers referencing the previous field names.
    val displayName: String get() = title
    val defaultGrain: Float get() = grainStrength
    val defaultVignette: Float get() = vignetteStrength
}

data class LensPreset(
    val id: String,
    val code: String,          // Short dial code
    val name: String,          // Full optical name
    val focalLengthMm: Float,  // Passed to uFocalLength
    val maxAperture: Float,    // Wide-open f-stop
    val defaultAperture: Float,
    val catEyeStrength: Float  // Optical mechanical vignetting
)

object LensPresets {
    val ALL: List<LensPreset> = listOf(
        LensPreset(
            id = "slx28",
            code = "28 SLX",
            name = "Summilux-M 28 f/1.4 ASPH.",
            focalLengthMm = 28f,
            maxAperture = 1.4f,
            defaultAperture = 1.4f,
            catEyeStrength = 0.28f
        ),
        LensPreset(
            id = "slx35",
            code = "35 SLX",
            name = "Summilux-M 35 f/1.4 ASPH.",
            focalLengthMm = 35f,
            maxAperture = 1.4f,
            defaultAperture = 1.4f,
            catEyeStrength = 0.30f
        ),
        LensPreset(
            id = "ntx50",
            code = "50 NTX",
            name = "Noctilux-M 50 f/1.2 ASPH.",
            focalLengthMm = 50f,
            maxAperture = 1.2f,
            defaultAperture = 1.2f,
            catEyeStrength = 0.45f
        ),
        LensPreset(
            id = "tly135",
            code = "135 TLY",
            name = "APO-Telyt-M 135 f/3.4",
            focalLengthMm = 135f,
            maxAperture = 3.4f,
            defaultAperture = 3.4f,
            catEyeStrength = 0.18f
        )
    )

    val APERTURE_STOPS: List<Float> = listOf(1.2f, 1.4f, 2.0f, 2.8f, 3.4f, 4.0f, 5.6f, 8.0f, 11.0f, 16.0f)

    fun byId(id: String): LensPreset = ALL.firstOrNull { it.id == id } ?: ALL.first()
}

object Looks {
    const val LUT_SIZE = 32 // 32x32x32 procedural cube; swap to 64 for .cube assets

    val CLASSIC_VIVID = LookProfile(
        id = "leica_classic_vivid",
        code = "LEICA CLS",
        title = "Leica Classic",
        description = "M10 Summilux 35mm f/1.4 warm color with gentle highlight roll-off.",
        lutAssetPath = "luts/leica_classic_vivid.cube",
        defaultIntensity = 0.85f,
        clarityStrength = 0.25f,
        grainStrength = 0.008f,
        vignetteStrength = 0.15f,
        notes = "M10 Summilux 35mm f/1.4 reference: toe -0.04, knee 0.82, sat +1.12, warm WB"
    )

    val CONTEMPORARY = LookProfile(
        id = "leica_contemporary",
        code = "LEICA CNT",
        title = "Leica Contemp",
        description = "SL3-P muted environment with crisp red purity and cool shadows.",
        lutAssetPath = "luts/leica_contemporary.cube",
        defaultIntensity = 0.85f,
        clarityStrength = 0.25f,
        grainStrength = 0.012f,
        vignetteStrength = 0.22f,
        notes = "SL3-P 24-90mm reference: env sat 0.90, red purity +1.15, cool shadow tint"
    )

    val DESERT_BLUE = LookProfile(
        id = "leica_desert_blue",
        code = "DESERT BLU",
        title = "Desert Blue",
        description = "Rich cyan/blue separation paired with warm amber skin tones.",
        lutAssetPath = "luts/leica_desert_blue.cube",
        defaultIntensity = 0.90f,
        clarityStrength = 0.28f,
        grainStrength = 0.005f,
        vignetteStrength = 0.14f,
        notes = "Teal turban daylight portrait: sat 0.95, cyan/blue sat +0.12 / luma -0.04"
    )

    val ALPINE_DOC = LookProfile(
        id = "leica_alpine_doc",
        code = "ALPINE DOC",
        title = "Alpine Doc",
        description = "Cool olive greens and soft highlight knee for outdoor documentary.",
        lutAssetPath = "luts/leica_alpine_doc.cube",
        defaultIntensity = 0.90f,
        clarityStrength = 0.30f,
        grainStrength = 0.010f,
        vignetteStrength = 0.16f,
        notes = "Outdoor documentary: greens shifted cool olive (sat -0.12, luma -0.05), knee 0.78"
    )

    val VELVET_JEWEL = LookProfile(
        id = "leica_velvet_jewel",
        code = "VELVET JWL",
        title = "Velvet Jewel",
        description = "Deep crimson velvet tones with rich, warm shadow depth.",
        lutAssetPath = "luts/leica_velvet_jewel.cube",
        defaultIntensity = 0.90f,
        clarityStrength = 0.28f,
        grainStrength = 0.012f,
        vignetteStrength = 0.24f,
        notes = "Indoor red velvet portrait: red luma -0.07 / sat +1.14, shadow floor -0.035"
    )

    val BW_NATURAL = LookProfile(
        id = "leica_bw_natural",
        code = "LEICA BW NAT",
        title = "Leica BW Nat",
        description = "SL2 balanced monochrome with rich midtone separation.",
        lutAssetPath = "luts/leica_bw_natural.cube",
        defaultIntensity = 1.0f,
        clarityStrength = 0.35f,
        grainStrength = 0.020f,
        vignetteStrength = 0.12f,
        notes = "SL2 24-90mm reference: slope 1.22 (pivot 0.45), luma vec3(0.32, 0.56, 0.12)",
        isMonochrome = true
    )

    val BW_HIGH_CONTRAST = LookProfile(
        id = "leica_bw_hc_grain",
        code = "LEICA BW HC",
        title = "Leica BW HC",
        description = "High-contrast pushed 35mm monochrome with tactile film grain.",
        lutAssetPath = "luts/leica_bw_hc_grain.cube",
        defaultIntensity = 1.0f,
        clarityStrength = 0.52f,
        grainStrength = 0.055f,
        vignetteStrength = 0.20f,
        notes = "High-contrast B&W portrait: S-curve 1.35, red-heavy luma vec3(0.42, 0.48, 0.10)",
        isMonochrome = true
    )

    val ALL: List<LookProfile> = listOf(
        CLASSIC_VIVID,
        CONTEMPORARY,
        DESERT_BLUE,
        ALPINE_DOC,
        VELVET_JEWEL,
        BW_NATURAL,
        BW_HIGH_CONTRAST
    )

    private val LEGACY_IDS = mapOf(
        "cls" to CLASSIC_VIVID.id,
        "std" to CLASSIC_VIVID.id,
        "viv" to VELVET_JEWEL.id,
        "nat" to ALPINE_DOC.id,
        "cnt" to CONTEMPORARY.id,
        "etn" to ALPINE_DOC.id,
        "blu" to DESERT_BLUE.id,
        "bw_nat" to BW_NATURAL.id,
        "bw_hc" to BW_HIGH_CONTRAST.id
    )

    fun byId(id: String): LookProfile {
        val canonical = LEGACY_IDS[id] ?: id
        return ALL.firstOrNull { it.id == canonical } ?: ALL.first()
    }

    fun buildProceduralLutBuffer(look: LookProfile, size: Int = LUT_SIZE): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(size * size * size * 3)
            .order(ByteOrder.nativeOrder())

        for (bIdx in 0 until size) {
            val b0 = bIdx.toFloat() / (size - 1)
            for (gIdx in 0 until size) {
                val g0 = gIdx.toFloat() / (size - 1)
                for (rIdx in 0 until size) {
                    val r0 = rIdx.toFloat() / (size - 1)
                    val (r, g, b) = applyLookMath(look.id, r0, g0, b0)
                    buffer.put((r.coerceIn(0f, 1f) * 255f).toInt().toByte())
                    buffer.put((g.coerceIn(0f, 1f) * 255f).toInt().toByte())
                    buffer.put((b.coerceIn(0f, 1f) * 255f).toInt().toByte())
                }
            }
        }
        buffer.flip()
        return buffer
    }

    private fun softToeKnee(x: Float, toe: Float, knee: Float): Float {
        var v = (x + toe * (1f - x) * (1f - x)).coerceIn(0f, 1f)
        if (v > knee) {
            val over = (v - knee) / max(1f - knee, 0.001f)
            v = knee + (1f - knee) * (1f - (1f - over) * (1f - over))
        }
        return v.coerceIn(0f, 1f)
    }

    private fun slopePivot(x: Float, slope: Float, pivot: Float = 0.45f): Float {
        return ((x - pivot) * slope + pivot).coerceIn(0f, 1f)
    }

    private fun sCurve(x: Float, strength: Float): Float {
        val c = x.coerceIn(0f, 1f)
        val curved = c * c * (3f - 2f * c)
        return (c + (curved - c) * strength).coerceIn(0f, 1f)
    }

    private fun saturate(r: Float, g: Float, b: Float, amount: Float): Triple<Float, Float, Float> {
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        return Triple(
            luma + (r - luma) * amount,
            luma + (g - luma) * amount,
            luma + (b - luma) * amount
        )
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun applyLookMath(id: String, r0: Float, g0: Float, b0: Float): Triple<Float, Float, Float> {
        return when (id) {
            "leica_classic_vivid" -> {
                // M10 Summilux 35mm f/1.4 reference: toe -0.04, knee 0.82, sat +1.12, warm WB
                val r = softToeKnee(r0, -0.04f, 0.82f) * 1.035f
                val g = softToeKnee(g0, -0.04f, 0.82f) * 1.005f
                val b = softToeKnee(b0, -0.04f, 0.82f) * 0.955f
                saturate(r, g, b, 1.12f)
            }
            "leica_contemporary" -> {
                // SL3-P 24-90mm reference: env sat 0.90, red purity +1.15, cool shadow tint
                val redMask = smoothstep(0.08f, 0.35f, r0 - max(g0, b0))
                val sat = 0.90f + 0.25f * redMask
                val shadowMask = (1f - (0.299f * r0 + 0.587f * g0 + 0.114f * b0)).coerceIn(0f, 1f)
                val (sr, sg, sb) = saturate(
                    sCurve(r0, 0.28f),
                    sCurve(g0, 0.28f),
                    sCurve(b0, 0.28f),
                    sat
                )
                Triple(sr, sg + 0.006f * shadowMask, sb + 0.022f * shadowMask)
            }
            "leica_desert_blue" -> {
                // Teal turban daylight portrait: sat 0.95, cyan/blue sat +0.12 / luma -0.04
                val cyanBlueMask = smoothstep(0.03f, 0.28f, min(g0, b0) - r0 + (b0 - g0) * 0.5f)
                val sat = 0.95f + 0.12f * cyanBlueMask
                val lumaShift = -0.04f * cyanBlueMask
                val (sr, sg, sb) = saturate(r0 * 1.02f, g0, b0 * 0.99f, sat)
                Triple(sr + lumaShift, sg + lumaShift, sb + lumaShift)
            }
            "leica_alpine_doc" -> {
                // Outdoor documentary: greens shifted cool olive (sat -0.12, luma -0.05), knee 0.78
                val greenMask = smoothstep(0.03f, 0.26f, g0 - max(r0, b0))
                val r = softToeKnee(r0, -0.02f, 0.78f)
                val g = softToeKnee(g0, -0.02f, 0.78f)
                val b = softToeKnee(b0, -0.02f, 0.78f)
                val (sr, sg, sb) = saturate(r, g, b, 1.0f - 0.12f * greenMask)
                Triple(
                    sr - 0.035f * greenMask,
                    sg - 0.05f * greenMask,
                    sb - 0.025f * greenMask
                )
            }
            "leica_velvet_jewel" -> {
                // Indoor red velvet portrait: red luma -0.07 / sat +1.14, shadow floor -0.035
                val redMask = smoothstep(0.06f, 0.34f, r0 - max(g0, b0))
                val r = softToeKnee(r0, -0.035f, 0.85f)
                val g = softToeKnee(g0, -0.035f, 0.85f)
                val b = softToeKnee(b0, -0.035f, 0.85f)
                val (sr, sg, sb) = saturate(r, g, b, 1.0f + 0.14f * redMask)
                val lumaDrop = -0.07f * redMask
                Triple(sr + lumaDrop * 0.6f, sg + lumaDrop, sb + lumaDrop)
            }
            "leica_bw_natural" -> {
                // SL2 24-90mm reference: slope 1.22 (pivot 0.45), luma vec3(0.32, 0.56, 0.12)
                val rawLuma = 0.32f * r0 + 0.56f * g0 + 0.12f * b0
                val luma = slopePivot(rawLuma, 1.22f, 0.45f)
                Triple(luma, luma, luma)
            }
            "leica_bw_hc_grain" -> {
                // High-contrast B&W portrait: S-curve 1.35, red-heavy luma vec3(0.42, 0.48, 0.10)
                val rawLuma = 0.42f * r0 + 0.48f * g0 + 0.10f * b0
                val luma = slopePivot(sCurve(rawLuma, 0.78f), 1.35f, 0.48f)
                Triple(luma, luma, luma)
            }
            else -> {
                Triple(r0, g0, b0)
            }
        }
    }
}
