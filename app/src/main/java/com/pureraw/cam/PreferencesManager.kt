package com.pureraw.cam

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

enum class GridMode(val label: String) {
    OFF("Off"),
    THIRDS("3×3"),
    GOLDEN("Golden"),
    CROSSHAIR("Crosshair");

    companion object {
        fun fromOrdinal(ordinal: Int): GridMode = values().getOrElse(ordinal) { THIRDS }
    }
}

enum class AebMode(val label: String, val offsetsEv: FloatArray) {
    OFF("Off", floatArrayOf(0f)),
    BRACKET_3_1EV("3× ±1", floatArrayOf(-1f, 0f, 1f)),
    BRACKET_3_2EV("3× ±2", floatArrayOf(-2f, 0f, 2f)),
    BRACKET_5_1EV("5× ±1", floatArrayOf(-2f, -1f, 0f, 1f, 2f));

    companion object {
        fun fromOrdinal(ordinal: Int): AebMode = values().getOrElse(ordinal) { OFF }
    }
}

enum class CaptureFormat(val label: String, val raw: Boolean, val jpeg: Boolean) {
    RAW_JPEG("RAW+JPEG", true, true),
    RAW("RAW", true, false),
    JPEG("JPEG", false, true);

    companion object {
        fun fromOrdinal(ordinal: Int): CaptureFormat = values().getOrElse(ordinal) { RAW_JPEG }
    }
}

class PreferencesManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("purerawcam_prefs", Context.MODE_PRIVATE)

    // Setters use commit = true so a setting survives an immediate Recents swipe-kill.

    var lastLensId: String?
        get() = prefs.getString("last_lens_id", null)
        set(value) = prefs.edit(commit = true) { putString("last_lens_id", value) }

    // FN button assignments (long-press runs the assigned function).
    var fn1Function: String
        get() = prefs.getString("fn1_function", null) ?: "format"
        set(value) = prefs.edit(commit = true) { putString("fn1_function", value) }

    var fn2Function: String
        get() = prefs.getString("fn2_function", null) ?: "grid"
        set(value) = prefs.edit(commit = true) { putString("fn2_function", value) }

    var captureFormat: CaptureFormat
        get() = CaptureFormat.fromOrdinal(prefs.getInt("capture_format", CaptureFormat.RAW_JPEG.ordinal))
        set(value) = prefs.edit(commit = true) { putInt("capture_format", value.ordinal) }

    var lookId: String
        get() = Looks.byId(prefs.getString("look", null) ?: "std").id
        set(value) = prefs.edit(commit = true) { putString("look", value) }

    var apertureMode: Boolean
        get() = prefs.getBoolean("aperture_mode", false)
        set(value) = prefs.edit(commit = true) { putBoolean("aperture_mode", value) }

    var lensPresetId: String
        get() = LensPresets.byId(prefs.getString("lens_preset", null) ?: "slx35").id
        set(value) = prefs.edit(commit = true) { putString("lens_preset", value) }

    var virtualAperture: Float
        get() = prefs.getFloat("virtual_aperture", 1.4f)
        set(value) = prefs.edit(commit = true) { putFloat("virtual_aperture", value) }

    var gridMode: GridMode
        get() = GridMode.fromOrdinal(prefs.getInt("grid_mode", GridMode.THIRDS.ordinal))
        set(value) = prefs.edit(commit = true) { putInt("grid_mode", value.ordinal) }

    var showLevel: Boolean
        get() = prefs.getBoolean("show_level", true)
        set(value) = prefs.edit(commit = true) { putBoolean("show_level", value) }

    var showPeaking: Boolean
        get() = prefs.getBoolean("show_peaking", false)
        set(value) = prefs.edit(commit = true) { putBoolean("show_peaking", value) }

    var showHistogram: Boolean
        get() = prefs.getBoolean("show_histogram", true)
        set(value) = prefs.edit(commit = true) { putBoolean("show_histogram", value) }

    var selfTimerSec: Int
        get() = prefs.getInt("self_timer", 0)
        set(value) = prefs.edit(commit = true) { putInt("self_timer", value) }

    var aebMode: AebMode
        get() = AebMode.fromOrdinal(prefs.getInt("aeb_mode", AebMode.OFF.ordinal))
        set(value) = prefs.edit(commit = true) { putInt("aeb_mode", value.ordinal) }

    var enableOis: Boolean
        get() = prefs.getBoolean("enable_ois", true)
        set(value) = prefs.edit(commit = true) { putBoolean("enable_ois", value) }

    var volumeShutter: Boolean
        get() = prefs.getBoolean("volume_shutter", true)
        set(value) = prefs.edit(commit = true) { putBoolean("volume_shutter", value) }

    var embedLensShadingMap: Boolean
        get() = prefs.getBoolean("embed_lens_shading_map", true)
        set(value) = prefs.edit(commit = true) { putBoolean("embed_lens_shading_map", value) }

    var embedThumbnail: Boolean
        get() = prefs.getBoolean("embed_thumbnail", true)
        set(value) = prefs.edit(commit = true) { putBoolean("embed_thumbnail", value) }

    var forceShadingOff: Boolean
        get() = prefs.getBoolean("force_shading_off", true)
        set(value) = prefs.edit(commit = true) { putBoolean("force_shading_off", value) }
}
