package com.pureraw.cam

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class LookProfile(
    val id: String,
    val code: String,
    val title: String,
    val description: String,
    val lutAssetPath: String? = null,
    val defaultIntensity: Float = 1.0f,
    val defaultGrain: Float = 0.03f,
    val defaultVignette: Float = 0.15f,
    val isMonochrome: Boolean = false,
    val clarityStrength: Float = 0.0f,
    val fineGrain: Boolean = false,
    val notes: String = ""
) {
    val displayName: String get() = title
    val grainStrength: Float get() = defaultGrain
    val vignetteStrength: Float get() = defaultVignette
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
            id = "sim28",
            code = "28 SIM",
            name = "Simulated 28 style f/1.4",
            focalLengthMm = 28f,
            maxAperture = 1.4f,
            defaultAperture = 1.4f,
            catEyeStrength = 0.28f
        ),
        LensPreset(
            id = "sim35",
            code = "35 SIM",
            name = "Simulated 35 style f/1.4",
            focalLengthMm = 35f,
            maxAperture = 1.4f,
            defaultAperture = 1.4f,
            catEyeStrength = 0.30f
        ),
        LensPreset(
            id = "sim50",
            code = "50 SIM",
            name = "Simulated 50 style f/1.2",
            focalLengthMm = 50f,
            maxAperture = 1.2f,
            defaultAperture = 1.2f,
            catEyeStrength = 0.45f
        ),
        LensPreset(
            id = "sim135",
            code = "135 SIM",
            name = "Simulated 135 style f/3.4",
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

    // --- Original 9 Looks (kept unmodified) ---
    val ORIGINAL_ALL: List<LookProfile> = listOf(
        LookProfile(
            id = "std",
            code = "STD",
            title = "Standard",
            description = "Balanced neutral tone curve with faithful natural color rendition.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.01f,
            defaultVignette = 0.10f
        ),
        LookProfile(
            id = "viv",
            code = "VIV",
            title = "Vivid",
            description = "Rich saturation, crisp micro-contrast, and punchy primary colors.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.01f,
            defaultVignette = 0.14f
        ),
        LookProfile(
            id = "nat",
            code = "NAT",
            title = "Natural",
            description = "Soft highlight roll-off, understated saturation, and honest skin tones.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.02f,
            defaultVignette = 0.12f
        ),
        LookProfile(
            id = "cls",
            code = "CLS",
            title = "Classic",
            description = "Warm analog-inspired tones with deep shadows and gentle highlights.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.045f,
            defaultVignette = 0.24f
        ),
        LookProfile(
            id = "cnt",
            code = "CNT",
            title = "Contemporary",
            description = "Modern muted greens and cool shadows with crisp editorial clarity.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.025f,
            defaultVignette = 0.18f
        ),
        LookProfile(
            id = "etn",
            code = "ETN",
            title = "Eternal",
            description = "Cinematic faded blacks, teal shadows, and warm golden highlights.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.04f,
            defaultVignette = 0.22f
        ),
        LookProfile(
            id = "bw_nat",
            code = "BW NAT",
            title = "B&W Natural",
            description = "Balanced silver-gelatin monochrome with rich midtone separation.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.04f,
            defaultVignette = 0.20f,
            isMonochrome = true
        ),
        LookProfile(
            id = "bw_hc",
            code = "BW HC",
            title = "B&W High Contrast",
            description = "Dramatic deep blacks, bright crisp whites, and gritty reportage edge.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.06f,
            defaultVignette = 0.28f,
            isMonochrome = true
        ),
        LookProfile(
            id = "blu",
            code = "BLU",
            title = "Blue / Cyanotype",
            description = "Cool Prussian-blue toned monochrome inspired by classic cyanotype prints.",
            defaultIntensity = 1.0f,
            defaultGrain = 0.05f,
            defaultVignette = 0.26f,
            isMonochrome = true
        )
    )

    // --- Added look profiles ---
    val CLASSIC_VIVID = LookProfile(
        id = "warm_classic",
        code = "WARM CLS",
        title = "Warm Classic",
        description = "Warm color with gentle highlight roll-off.",
        defaultIntensity = 0.85f,
        defaultGrain = 0.008f,
        defaultVignette = 0.15f,
        clarityStrength = 0.25f,
        fineGrain = true,
        notes = "toe -0.04, knee 0.82, sat +1.12, warm WB"
    )

    val CONTEMPORARY = LookProfile(
        id = "cool_contemporary",
        code = "CRISP CNT",
        title = "Cool Contemporary",
        description = "Muted environment with crisp red purity and cool shadows.",
        defaultIntensity = 0.85f,
        defaultGrain = 0.012f,
        defaultVignette = 0.22f,
        clarityStrength = 0.25f,
        fineGrain = true,
        notes = "env sat 0.90, red purity +1.15, cool shadow tint"
    )

    val DESERT_BLUE = LookProfile(
        id = "desert_blue",
        code = "DESERT BLU",
        title = "Desert Blue",
        description = "Rich cyan/blue separation paired with warm amber skin tones.",
        defaultIntensity = 0.90f,
        defaultGrain = 0.005f,
        defaultVignette = 0.14f,
        clarityStrength = 0.28f,
        fineGrain = true,
        notes = "Teal turban daylight portrait: sat 0.95, cyan/blue sat +0.12 / luma -0.04"
    )

    val ALPINE_DOC = LookProfile(
        id = "alpine_doc",
        code = "ALPINE DOC",
        title = "Alpine Doc",
        description = "Cool olive greens and soft highlight knee for outdoor documentary.",
        defaultIntensity = 0.90f,
        defaultGrain = 0.010f,
        defaultVignette = 0.16f,
        clarityStrength = 0.30f,
        fineGrain = true,
        notes = "Outdoor documentary: greens shifted cool olive (sat -0.12, luma -0.05), knee 0.78"
    )

    val VELVET_JEWEL = LookProfile(
        id = "velvet_jewel",
        code = "VELVET JWL",
        title = "Velvet Jewel",
        description = "Deep crimson velvet tones with rich, warm shadow depth.",
        defaultIntensity = 0.90f,
        defaultGrain = 0.012f,
        defaultVignette = 0.24f,
        clarityStrength = 0.28f,
        fineGrain = true,
        notes = "Indoor red velvet portrait: red luma -0.07 / sat +1.14, shadow floor -0.035"
    )

    val BW_NATURAL = LookProfile(
        id = "deep_bw",
        code = "DEEP BW",
        title = "Deep B&W",
        description = "Balanced monochrome with rich midtone separation.",
        defaultIntensity = 1.0f,
        defaultGrain = 0.020f,
        defaultVignette = 0.12f,
        isMonochrome = true,
        clarityStrength = 0.35f,
        fineGrain = true,
        notes = "slope 1.22 (pivot 0.45), luma vec3(0.32, 0.56, 0.12)"
    )

    val BW_HIGH_CONTRAST = LookProfile(
        id = "grain_bw",
        code = "GRAIN BW",
        title = "Grain B&W",
        description = "High-contrast pushed 35mm monochrome with tactile film grain.",
        defaultIntensity = 1.0f,
        defaultGrain = 0.055f,
        defaultVignette = 0.20f,
        isMonochrome = true,
        clarityStrength = 0.52f,
        fineGrain = true,
        notes = "High-contrast B&W portrait: S-curve 1.35, red-heavy luma vec3(0.42, 0.48, 0.10)"
    )

    val CALIBRATED_ADDITIONS: List<LookProfile> = listOf(
        CLASSIC_VIVID,
        CONTEMPORARY,
        DESERT_BLUE,
        ALPINE_DOC,
        VELVET_JEWEL,
        BW_NATURAL,
        BW_HIGH_CONTRAST
    )

    const val ORIGINAL_ID = "orig"

    // No processing at all: the camera's own JPEG is saved unchanged
    private val UNPROCESSED = LookProfile(
        id = ORIGINAL_ID,
        code = "ORIG",
        title = "Original",
        description = "Camera JPEG saved unchanged: no look, grain, vignette or simulated blur.",
        defaultIntensity = 0f,
        defaultGrain = 0f,
        defaultVignette = 0f
    )

    val ALL: List<LookProfile> = ORIGINAL_ALL + CALIBRATED_ADDITIONS + UNPROCESSED

    fun byId(id: String): LookProfile = ALL.firstOrNull { it.id == id } ?: ALL.first()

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

    private fun sCurve(x: Float, strength: Float): Float {
        val c = x.coerceIn(0f, 1f)
        val curved = c * c * (3f - 2f * c)
        return c + (curved - c) * strength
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

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun saturate(r: Float, g: Float, b: Float, amount: Float): Triple<Float, Float, Float> {
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        return Triple(
            luma + (r - luma) * amount,
            luma + (g - luma) * amount,
            luma + (b - luma) * amount
        )
    }

    private fun applyLookMath(id: String, r0: Float, g0: Float, b0: Float): Triple<Float, Float, Float> {
        return when (id) {
            // --- Original 9 looks (exact original math) ---
            "viv" -> {
                val r = sCurve(r0, 0.45f)
                val g = sCurve(g0, 0.45f)
                val b = sCurve(b0, 0.45f)
                saturate(r, g, b, 1.24f)
            }
            "nat" -> {
                val r = r0.pow(0.97f)
                val g = g0.pow(0.98f)
                val b = b0.pow(0.99f)
                saturate(r, g, b, 0.90f)
            }
            "cls" -> {
                val (sr, sg, sb) = saturate(
                    sCurve(r0, 0.40f) * 1.04f,
                    sCurve(g0, 0.35f) * 1.00f,
                    sCurve(b0, 0.35f) * 0.92f,
                    0.88f
                )
                Triple(sr + 0.02f * (1f - sr), sg + 0.01f * (1f - sg), sb)
            }
            "cnt" -> {
                val (sr, sg, sb) = saturate(
                    sCurve(r0, 0.30f),
                    sCurve(g0, 0.30f) * 0.98f,
                    sCurve(b0, 0.32f) * 1.03f,
                    0.82f
                )
                Triple(sr, sg, sb + 0.025f * (1f - sb))
            }
            "etn" -> {
                val r = 0.04f + sCurve(r0, 0.28f) * 0.94f
                val g = 0.04f + sCurve(g0, 0.26f) * 0.94f
                val b = 0.05f + sCurve(b0, 0.24f) * 0.90f
                val (sr, sg, sb) = saturate(r * 1.03f, g * 1.01f, b * 0.97f, 0.85f)
                Triple(sr, sg, sb)
            }
            "bw_nat" -> {
                val luma = sCurve(0.299f * r0 + 0.587f * g0 + 0.114f * b0, 0.25f)
                Triple(luma, luma, luma)
            }
            "bw_hc" -> {
                val luma = sCurve(0.25f * r0 + 0.65f * g0 + 0.10f * b0, 0.82f)
                Triple(luma, luma, luma)
            }
            "blu" -> {
                val luma = sCurve(0.25f * r0 + 0.55f * g0 + 0.20f * b0, 0.45f)
                Triple(luma * 0.62f, luma * 0.84f, (luma * 1.16f + 0.04f).coerceAtMost(1f))
            }
            // --- Added looks ---
            "warm_classic" -> {
                val r = softToeKnee(r0, -0.04f, 0.82f) * 1.035f
                val g = softToeKnee(g0, -0.04f, 0.82f) * 1.005f
                val b = softToeKnee(b0, -0.04f, 0.82f) * 0.955f
                saturate(r, g, b, 1.12f)
            }
            "cool_contemporary" -> {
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
            "desert_blue" -> {
                val cyanBlueMask = smoothstep(0.03f, 0.28f, min(g0, b0) - r0 + (b0 - g0) * 0.5f)
                val sat = 0.95f + 0.12f * cyanBlueMask
                val lumaShift = -0.04f * cyanBlueMask
                val (sr, sg, sb) = saturate(r0 * 1.02f, g0, b0 * 0.99f, sat)
                Triple(sr + lumaShift, sg + lumaShift, sb + lumaShift)
            }
            "alpine_doc" -> {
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
            "velvet_jewel" -> {
                val redMask = smoothstep(0.06f, 0.34f, r0 - max(g0, b0))
                val r = softToeKnee(r0, -0.035f, 0.85f)
                val g = softToeKnee(g0, -0.035f, 0.85f)
                val b = softToeKnee(b0, -0.035f, 0.85f)
                val (sr, sg, sb) = saturate(r, g, b, 1.0f + 0.14f * redMask)
                val lumaDrop = -0.07f * redMask
                Triple(sr + lumaDrop * 0.6f, sg + lumaDrop, sb + lumaDrop)
            }
            "deep_bw" -> {
                val rawLuma = 0.32f * r0 + 0.56f * g0 + 0.12f * b0
                val luma = slopePivot(rawLuma, 1.22f, 0.45f)
                Triple(luma, luma, luma)
            }
            "grain_bw" -> {
                val rawLuma = 0.42f * r0 + 0.48f * g0 + 0.10f * b0
                val luma = slopePivot(sCurve(rawLuma, 0.78f), 1.35f, 0.48f)
                Triple(luma, luma, luma)
            }
            else -> { // std
                Triple(sCurve(r0, 0.15f), sCurve(g0, 0.15f), sCurve(b0, 0.15f))
            }
        }
    }
}
