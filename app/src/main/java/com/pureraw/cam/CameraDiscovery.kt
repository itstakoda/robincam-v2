package com.pureraw.cam

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Range
import android.util.Size
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RawCameraInfo(
    val cameraId: String,
    val physicalCameraId: String?, // Non-null only when accessed via a logical camera
    val eqFocalMm: Int,
    val actualFocalMm: Float,
    val aperture: Float,
    val label: String,
    val zoomBadge: String,
    val rawSize: Size,
    val previewSize: Size,
    val jpegSize: Size,
    val sensorOrientation: Int,
    val hardwareLevel: Int,
    val hardwareLevelName: String,
    val cfaName: String,
    val whiteLevel: Int,
    val blackLevelPattern: String,
    val isoRange: Range<Int>,
    val shutterRangeNs: Range<Long>,
    val androidMaxShutterNs: Long,
    val minFocusDistance: Float,
    val hasOis: Boolean,
    val hasFlash: Boolean,
    val characteristics: CameraCharacteristics
) {
    val megaPixels: String
        get() = String.format("%.1f MP", (rawSize.width.toLong() * rawSize.height.toLong()) / 1_000_000.0)

    val apertureText: String
        get() = if (aperture > 0f) String.format("f/%.1f", aperture) else "f/—"

    fun buildDiagnostics(): String = buildString {
        appendLine("Camera ID: $cameraId" + if (physicalCameraId != null) " (phys: $physicalCameraId)" else "")
        appendLine("Lens: ${eqFocalMm}mm eq (${String.format("%.2f", actualFocalMm)}mm) $apertureText")
        appendLine("Hardware Level: $hardwareLevelName")
        appendLine("RAW Output: ${rawSize.width}×${rawSize.height} ($megaPixels)")
        appendLine("JPEG Output: ${jpegSize.width}×${jpegSize.height}")
        appendLine("Preview Output: ${previewSize.width}×${previewSize.height}")
        appendLine("Color Filter Array: $cfaName")
        appendLine("White Level: $whiteLevel")
        appendLine("Black Level: $blackLevelPattern")
        appendLine("ISO Range: ${isoRange.lower} – ${isoRange.upper}")
        appendLine("Android shutter limit: ${formatShutterStatic(androidMaxShutterNs)}")
        appendLine("Shutter Range: ${formatShutterStatic(shutterRangeNs.lower)} – ${formatShutterStatic(shutterRangeNs.upper)}")
        appendLine("Min Focus Dist: " + if (minFocusDistance > 0f) String.format("%.2f diopters", minFocusDistance) else "Fixed focus")
        appendLine("Sensor Orientation: ${sensorOrientation}°")
        appendLine("Optical Stabilization: " + if (hasOis) "Supported" else "None")
        appendLine("Flash Unit: " + if (hasFlash) "Available" else "None")
        appendLine()
        appendLine("ISP switches available in RAW-only mode:")
        appendFlag(this, "NR OFF", characteristics, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, 0)
        appendFlag(this, "EDGE OFF", characteristics, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, 0)
        appendFlag(this, "HOT PIXEL OFF", characteristics, CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES, 0)
        appendFlag(this, "ABERRATION OFF", characteristics, CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES, 0)
        appendFlag(this, "EFFECT OFF", characteristics, CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS, 0)
        appendFlag(this, "SHADING OFF", characteristics, CameraCharacteristics.SHADING_AVAILABLE_MODES, 0)
        appendFlag(this, "LENS SHADING MAP", characteristics, CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES, 1)
    }

    private fun appendFlag(
        sb: StringBuilder,
        name: String,
        chars: CameraCharacteristics,
        key: CameraCharacteristics.Key<IntArray>,
        requiredValue: Int
    ) {
        val supported = chars.get(key)?.contains(requiredValue) == true
        sb.appendLine("• $name: " + if (supported) "Yes" else "No")
    }

    companion object {
        fun formatShutterStatic(ns: Long): String {
            val sec = ns / 1_000_000_000.0
            return if (sec >= 0.5) {
                String.format("%.1fs", sec)
            } else {
                val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
                "1/${denom}s"
            }
        }
    }
}

object CameraDiscovery {

    /**
     * Discovers every unique rear camera supporting ImageFormat.RAW_SENSOR.
     * Handles the Sony Xperia 1 II / 5 II quirk where Camera 0 and Camera 2 can report
     * duplicate main-lens entries by deduplicating on (35mm focal eq, raw dimensions)
     * and preferring higher Camera2 hardware levels (LEVEL_3 > FULL > LIMITED).
     */
    fun discoverRearRawCameras(cameraManager: CameraManager): List<RawCameraInfo> {
        val candidates = mutableListOf<RawCameraInfo>()
        val seenIds = mutableSetOf<String>()

        for (id in cameraManager.cameraIdList) {
            if (!seenIds.add(id)) continue
            val chars = try {
                cameraManager.getCameraCharacteristics(id)
            } catch (_: Exception) {
                continue
            }
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            buildInfo(id, null, chars)?.let { candidates.add(it) }

            // Also inspect physical sub-cameras inside logical multi-cameras (Android 9+)
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: continue
            if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
                val physIds = chars.physicalCameraIds
                for (physId in physIds) {
                    if (!seenIds.add(physId)) continue
                    val physChars = try {
                        cameraManager.getCameraCharacteristics(physId)
                    } catch (_: Exception) {
                        continue
                    }
                    // Try opening directly if standalone ID is listed; otherwise skip unopenable sub-ids
                    if (cameraManager.cameraIdList.contains(physId)) {
                        buildInfo(physId, null, physChars)?.let { candidates.add(it) }
                    }
                }
            }
        }

        // SOG02: ID 0 is a logical camera over IDs 2 and 3. Bind the lens buttons to the
        // physical cameras (2, 3, 4) and drop a logical one whose main lens is listed itself.
        candidates.removeAll { candidate ->
            val logical = candidate.characteristics.physicalCameraIds
            logical.isNotEmpty() && candidates.any { it.cameraId in logical && it.rawSize == candidate.rawSize }
        }

        // Deduplicate Xperia duplicate entries (e.g. Camera 0 vs Camera 2 with identical lens/size)
        val deduped = candidates
            .groupBy { "${it.eqFocalMm}_${it.rawSize.width}x${it.rawSize.height}" }
            .values
            .map { group ->
                group.maxByOrNull { levelRank(it.hardwareLevel) * 100 - (it.cameraId.toIntOrNull() ?: 50) }!!
            }
            .sortedBy { if (it.eqFocalMm > 0) it.eqFocalMm else 999 }

        // Assign clean Pixel-style zoom badges relative to the 24mm main lens (or ~20-30mm lens)
        val mainEq = deduped.firstOrNull { it.eqFocalMm in 20..30 }?.eqFocalMm
            ?: deduped.firstOrNull()?.eqFocalMm
            ?: 24

        return deduped.map { info ->
            val ratio = if (info.eqFocalMm > 0 && mainEq > 0) info.eqFocalMm.toFloat() / mainEq.toFloat() else 1f
            val badge = when {
                info.eqFocalMm == mainEq -> "1×"
                ratio < 1f -> String.format("%.1f×", ratio)
                ratio % 1f < 0.15f || ratio % 1f > 0.85f -> "${ratio.roundToInt()}×"
                else -> String.format("%.1f×", ratio)
            }
            info.copy(zoomBadge = badge)
        }
    }

    private fun buildInfo(
        cameraId: String,
        physicalCameraId: String?,
        chars: CameraCharacteristics
    ): RawCameraInfo? {
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
        if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) return null

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR) ?: return null
        val largestRaw = rawSizes.maxByOrNull { it.width * it.height } ?: return null

        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val targetAspect = if (active != null) {
            active.width().toDouble() / active.height().toDouble()
        } else 4.0 / 3.0
        val previewSizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return null
        val previewSize = previewSizes
            .filter { it.width <= 1920 && it.height <= 1440 }
            .filter { kotlin.math.abs((it.width.toDouble() / it.height.toDouble()) - targetAspect) < 0.05 }
            .maxByOrNull { it.width * it.height }
            ?: previewSizes.filter { it.width <= 1920 && it.height <= 1440 }.maxByOrNull { it.width * it.height }
            ?: previewSizes.first()

        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG) ?: return null
        val jpegSize = jpegSizes
            .filter { kotlin.math.abs((it.width.toDouble() / it.height.toDouble()) - targetAspect) < 0.05 }
            .maxByOrNull { it.width * it.height }
            ?: jpegSizes.maxByOrNull { it.width * it.height }
            ?: return null

        val actualFocal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
        val eqMm = compute35mmEquivalent(chars)
        val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f
        val label = if (eqMm > 0) "${eqMm}mm" else "Cam $cameraId"

        val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ?: 0
        val hwName = when (hwLevel) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "LEGACY"
        }

        val cfaName = when (chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> "RGGB"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> "GRBG"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> "GBRG"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> "BGGR"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGB -> "RGB"
            else -> "BAYER"
        }

        val whiteLevel = chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 0
        val blackPattern = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
            val arr = IntArray(4)
            p.copyTo(arr, 0)
            arr.joinToString(", ", "[", "]")
        } ?: "Unknown"

        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(64, 3200)
        val shutterRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?: Range(100_000L, 1_000_000_000L)
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        val hasOis = oisModes?.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

        return RawCameraInfo(
            cameraId = cameraId,
            physicalCameraId = physicalCameraId,
            eqFocalMm = eqMm,
            actualFocalMm = actualFocal,
            aperture = aperture,
            label = label,
            zoomBadge = label,
            rawSize = largestRaw,
            previewSize = previewSize,
            jpegSize = jpegSize,
            sensorOrientation = orientation,
            hardwareLevel = hwLevel,
            hardwareLevelName = hwName,
            cfaName = cfaName,
            whiteLevel = whiteLevel,
            blackLevelPattern = blackPattern,
            isoRange = isoRange,
            shutterRangeNs = Range(shutterRange.lower, maxOf(shutterRange.upper, sonyMaxShutter(chars))),
            androidMaxShutterNs = shutterRange.upper,
            minFocusDistance = minFocus,
            hasOis = hasOis,
            hasFlash = hasFlash,
            characteristics = chars
        )
    }

    /** Sony lists a longer exposure limit (30 s on the Xperia 5 II) in a private field. */
    private fun sonyMaxShutter(chars: CameraCharacteristics): Long = try {
        val key = chars.keys.firstOrNull { it.name == "com.sonymobile.sensor.info.exposureTimeRange" }
        val value: Any? = key?.let { chars.get(it) }
        (value as? LongArray)?.getOrNull(1)?.coerceAtMost(30_000_000_000L) ?: 0L
    } catch (_: Exception) {
        0L
    }

    private fun levelRank(level: Int): Int = when (level) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> 4
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> 3
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> 2
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> 1
        else -> 0
    }

    private fun compute35mmEquivalent(chars: CameraCharacteristics): Int {
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            ?: return 0
        val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return 0
        val sensorDiag = sqrt((physical.width * physical.width + physical.height * physical.height).toDouble())
        if (sensorDiag <= 0.0) return 0
        val cropFactor = 43.2666153 / sensorDiag
        return (focal * cropFactor).roundToInt()
    }
}
