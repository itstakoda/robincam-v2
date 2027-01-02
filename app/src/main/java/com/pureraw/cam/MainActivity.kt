package com.pureraw.cam

import android.Manifest
import android.graphics.Paint
import android.graphics.ColorMatrixColorFilter
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.os.BatteryManager
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.TextureView
import android.view.View
import android.view.WindowInsetsController
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), RawCameraCallbacks, SensorEventListener {

    private enum class Dial { SHUTTER, ISO, EV, FOCUS, WB }
    private enum class FocusState { IDLE, SCANNING, DONE }

    private lateinit var prefs: PreferencesManager
    private lateinit var cameraManager: CameraManager
    private lateinit var controller: RawCameraController
    private lateinit var sensorManager: SensorManager
    private var gravitySensor: Sensor? = null
    private var orientationListener: OrientationEventListener? = null

    // UI references
    private lateinit var viewfinder: TextureView
    private lateinit var overlayView: OverlayView
    private lateinit var histogramView: HistogramView
    private lateinit var tvStatus: TextView
    private lateinit var tvModeIndicator: TextView
    private lateinit var tvExposureMode: TextView
    private lateinit var btnLookBadge: TextView
    private lateinit var lookScroll: HorizontalScrollView
    private lateinit var lookBar: LinearLayout
    private lateinit var tvLookCard: TextView
    private lateinit var focusDot: View
    private lateinit var btnModeToggle: TextView
    private lateinit var apertureScroll: HorizontalScrollView
    private lateinit var apertureBar: LinearLayout
    private lateinit var depthEstimator: DepthEstimatorHelper
    private lateinit var photoLensPill: View
    private lateinit var lensCodeLayout: View
    private lateinit var tvLensCode: TextView
    private lateinit var lensCard: View
    private lateinit var shutterFlash: View
    private lateinit var btnShutter: ShutterButtonView
    private lateinit var btnGallery: ImageButton

    private lateinit var paramStrip: View
    private lateinit var btnResetAuto: TextView
    private lateinit var rulerSlider: RulerSliderView
    private lateinit var wbChipScroll: View
    private lateinit var wbChipRow: LinearLayout
    private lateinit var dialLabels: Map<Dial, TextView>
    private lateinit var dialValues: Map<Dial, TextView>

    private val rawCameras = mutableListOf<RawCameraInfo>()
    private var activeCam: RawCameraInfo? = null
    private var params = CaptureParams()
    private var activeDial: Dial? = Dial.EV // EV drives the ruler until another is picked
    private var telemetry: LiveTelemetry? = null

    // Two-stage shutter button state
    private var halfPressed = false
    private var focusState = FocusState.IDLE
    private var shotPending = false
    private var releaseAfterShot = false
    private val focusTimeout = Runnable { onFocusSettled(false) }

    private var selfTimer: CountDownTimer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var histogramActive = false

    private val statusHideRunnable = Runnable {
        val cam = activeCam
        if (cam != null) {
            tvStatus.text = "${cam.label} · ${cam.megaPixels}"
        }
    }

    private val histogramRunnable = object : Runnable {
        override fun run() {
            if (!histogramActive || !prefs.showHistogram) return
            if (viewfinder.isAvailable) {
                try {
                    val sample = viewfinder.getBitmap(128, 96)
                    if (sample != null) {
                        analysisExecutor.execute {
                            try {
                                histogramView.updateFromBitmap(sample)
                            } finally {
                                sample.recycle()
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            mainHandler.postDelayed(this, 220L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        enableImmersiveBars()

        prefs = PreferencesManager(this)
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        controller = RawCameraController(this, prefs, this)
        depthEstimator = DepthEstimatorHelper(applicationContext) { buffer, w, h ->
            controller.updateDepthTexture(buffer, w, h)
        }
        depthEstimator.start()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        bindViews()
        setupListeners()
        setupOrientationListener()
        discoverCameras()
        applyOverlayPrefs()
        buildWbChips()
        updateModeBadge()
        loadLatestThumbnail()
    }

    private fun enableImmersiveBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
    }

    private fun bindViews() {
        viewfinder = findViewById(R.id.texturePreview)
        overlayView = findViewById(R.id.overlayView)
        histogramView = findViewById(R.id.histogramView)
        tvStatus = findViewById(R.id.tvStatus)
        tvModeIndicator = findViewById(R.id.tvModeIndicator)
        tvExposureMode = findViewById(R.id.tvExposureMode)
        btnLookBadge = findViewById(R.id.btnLookBadge)
        lookScroll = findViewById(R.id.lookBrowserScroll)
        lookBar = findViewById(R.id.lookBrowserContainer)
        tvLookCard = findViewById(R.id.tvLookDescriptionCard)
        focusDot = findViewById(R.id.statusDotGreen)
        btnModeToggle = findViewById(R.id.btnModeToggle)
        apertureScroll = findViewById(R.id.apertureDialScroll)
        apertureBar = findViewById(R.id.apertureDialContainer)
        photoLensPill = findViewById(R.id.photoLensPill)
        lensCodeLayout = findViewById(R.id.apertureLensCodeLayout)
        tvLensCode = findViewById(R.id.tvApertureLensCode)
        lensCard = findViewById(R.id.lensSimulationCard)
        shutterFlash = findViewById(R.id.shutterFlashOverlay)
        btnShutter = findViewById(R.id.btnShutter)
        btnGallery = findViewById(R.id.btnGallery)
        btnGallery.clipToOutline = true

        paramStrip = findViewById(R.id.paramStrip)
        btnResetAuto = findViewById(R.id.btnResetAuto)
        rulerSlider = findViewById(R.id.rulerSlider)
        wbChipScroll = findViewById(R.id.wbChipScroll)
        wbChipRow = findViewById(R.id.wbChipRow)
        setFocusDot(R.color.stroke_subtle)

        dialLabels = mapOf(
            Dial.SHUTTER to findViewById(R.id.labelShutter),
            Dial.ISO to findViewById(R.id.labelIso),
            Dial.EV to findViewById(R.id.labelEv),
            Dial.FOCUS to findViewById(R.id.labelFocus),
            Dial.WB to findViewById(R.id.labelWb)
        )
        dialValues = mapOf(
            Dial.SHUTTER to findViewById(R.id.valueShutter),
            Dial.ISO to findViewById(R.id.valueIso),
            Dial.EV to findViewById(R.id.valueEv),
            Dial.FOCUS to findViewById(R.id.valueFocus),
            Dial.WB to findViewById(R.id.valueWb)
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupListeners() {
        findViewById<View>(R.id.btnFn1).apply {
            setOnClickListener { showFunctionSheet(1) }
            setOnLongClickListener {
                val function = prefs.fn1Function
                runFunction(function)
                Toast.makeText(context, "${functionName(function)}: ${functionValue(function)}", Toast.LENGTH_SHORT).show()
                true
            }
        }
        findViewById<View>(R.id.btnFn2).apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showAdvancedSheet()
            }
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showModeSheet()
                true
            }
        }
        tvExposureMode.setOnClickListener { toggleExposureMode() }
        btnLookBadge.setOnClickListener { toggleLookBar() }
        buildLookBar()
        findViewById<View>(R.id.btnGrid).setOnClickListener { toggleParamStrip() }
        btnModeToggle.setOnClickListener { showModeSheet() }
        lensCodeLayout.setOnClickListener { nextLensPreset() }
        applyApertureMode()
        applyLookToPreview()
        btnShutter.setOnClickListener { onShutterRequested() }
        btnGallery.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java))
        }

        // Tap-to-focus on viewfinder
        viewfinder.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP && !halfPressed) {
                val nx = (event.x / v.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                val ny = (event.y / v.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                overlayView.showFocusReticle(event.x, event.y, locked = false)
                controller.triggerTapFocus(nx, ny)
                setBokehFocus(nx, ny)
            }
            true
        }

        findViewById<View>(R.id.dialShutter).setOnClickListener { selectDial(Dial.SHUTTER) }
        findViewById<View>(R.id.dialIso).setOnClickListener { selectDial(Dial.ISO) }
        findViewById<View>(R.id.dialEv).setOnClickListener { selectDial(Dial.EV) }
        findViewById<View>(R.id.dialFocus).setOnClickListener { selectDial(Dial.FOCUS) }
        findViewById<View>(R.id.dialWb).setOnClickListener { selectDial(Dial.WB) }

        btnResetAuto.setOnClickListener {
            resetDialToAuto()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        rulerSlider.onProgressChanged = { progress, fromUser ->
            if (fromUser) applyRulerValue(progress)
        }
        renderDials()
    }

    private fun setCaptureFormat(format: CaptureFormat) {
        if (controller.isCapturing) return
        prefs.captureFormat = format
        applyLookToPreview()
        // Reopen so ISP settings from the previous format do not linger in the preview request
        val cam = activeCam ?: return
        if (viewfinder.isAvailable) controller.openCamera(cam, viewfinder)
    }

    private fun buildLookBar() {
        for (look in Looks.ALL) {
            val chip = TextView(this).apply {
                text = look.code
                contentDescription = look.title
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setPadding(32, 24, 32, 24)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    prefs.lookId = look.id
                    controller.setLook(look)
                    applyLookToPreview()
                }
            }
            lookBar.addView(chip)
        }
    }

    // Preview frames for the depth mask, only while Aperture Mode is on
    private val depthRunnable = object : Runnable {
        override fun run() {
            val cam = activeCam
            if (!prefs.apertureMode || cam == null) return
            if (viewfinder.isAvailable && viewfinder.alpha > 0f) {
                try {
                    viewfinder.getBitmap(240, 320)?.let { frame ->
                        // Turn to sensor orientation, the space GlRenderer expects
                        val turn = Matrix().apply { postRotate((360 - cam.sensorOrientation) % 360f) }
                        val sensorFrame = Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, turn, true)
                        depthEstimator.submitFrame(sensorFrame)
                        if (sensorFrame !== frame) sensorFrame.recycle()
                        frame.recycle()
                    }
                } catch (_: Exception) {
                }
            }
            mainHandler.postDelayed(this, 250L)
        }
    }

    private fun startDepthLoop() {
        mainHandler.removeCallbacks(depthRunnable)
        if (prefs.apertureMode) mainHandler.postDelayed(depthRunnable, 300L)
    }

    private fun setBokehFocus(nx: Float, ny: Float) {
        when (activeCam?.sensorOrientation) {
            90 -> controller.setBokehFocus(ny, 1f - nx)
            270 -> controller.setBokehFocus(1f - ny, nx)
            180 -> controller.setBokehFocus(1f - nx, 1f - ny)
            else -> controller.setBokehFocus(nx, ny)
        }
    }

    private fun applyApertureMode() {
        val on = prefs.apertureMode
        depthEstimator.enabled = on
        btnModeToggle.text = if (on) "FX\nMODE" else "P\nMODE"
        if (on) buildApertureBar() else {
            controller.clearDepth()
            hideLensCard.run()
        }
        updateLensRow()
        updateControlRow()
        startDepthLoop()
    }

    /** The f-stops that the selected lens preset allows. */
    private fun buildApertureBar() {
        apertureBar.removeAllViews()
        val preset = LensPresets.byId(prefs.lensPresetId)
        val stops = LensPresets.APERTURE_STOPS.filter { it >= preset.maxAperture }
        if (prefs.virtualAperture !in stops) prefs.virtualAperture = preset.defaultAperture
        tvLensCode.text = preset.code.replace(" ", "\n")

        for (stop in stops) {
            val label = if (stop % 1f == 0f) stop.toInt().toString() else stop.toString()
            val selected = stop == prefs.virtualAperture
            val chip = TextView(this).apply {
                text = label
                contentDescription = "Simulated aperture f/$label"
                textSize = 13f
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                setPadding(28, 20, 28, 20)
                isClickable = true
                isFocusable = true
                setTextColor(ContextCompat.getColor(context, if (selected) R.color.accent else R.color.text_primary))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    prefs.virtualAperture = stop
                    buildApertureBar()
                }
            }
            apertureBar.addView(chip)
            if (selected) {
                chip.post { apertureScroll.smoothScrollTo(chip.left - (apertureScroll.width - chip.width) / 2, 0) }
            }
        }
    }

    private fun smoothShow(view: View, shiftDp: Float = 8f, duration: Long = 190L) {
        view.animate().cancel()
        if (view.visibility == View.VISIBLE && view.alpha >= 0.99f) return
        val dy = shiftDp * resources.displayMetrics.density
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.translationY = dy
            view.visibility = View.VISIBLE
        }
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(duration)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun smoothHide(view: View, shiftDp: Float = 6f, duration: Long = 150L) {
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) return
        val dy = shiftDp * resources.displayMetrics.density
        view.animate()
            .alpha(0f)
            .translationY(dy)
            .setDuration(duration)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                view.visibility = View.GONE
                view.translationY = 0f
            }
            .start()
    }

    private val hideLensCard = Runnable { smoothHide(lensCard, shiftDp = 10f, duration = 220L) }

    private fun nextLensPreset() {
        val current = LensPresets.byId(prefs.lensPresetId)
        val next = LensPresets.ALL[(LensPresets.ALL.indexOf(current) + 1) % LensPresets.ALL.size]
        prefs.lensPresetId = next.id
        prefs.virtualAperture = next.defaultAperture
        lensCodeLayout.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        buildApertureBar()
        findViewById<TextView>(R.id.tvLensCardBrand).text = next.name.substringBefore(' ')
        findViewById<TextView>(R.id.tvLensCardSpec).text = next.name.substringAfter(' ')
        smoothShow(lensCard, shiftDp = 12f, duration = 220L)
        mainHandler.removeCallbacks(hideLensCard)
        mainHandler.postDelayed(hideLensCard, 2200L)
    }

    private fun toggleLookBar() {
        val opening = lookScroll.visibility != View.VISIBLE || lookScroll.alpha < 0.5f
        if (opening) {
            smoothShow(lookScroll, shiftDp = 6f, duration = 190L)
        } else {
            smoothHide(lookScroll, shiftDp = 4f, duration = 140L)
        }
        updateLensRow(looksOpen = opening)
    }

    /** The row above the shutter shows one of: look strip, focal pill (P) or lens code (A). */
    private fun updateLensRow(looksOpen: Boolean = lookScroll.visibility == View.VISIBLE && lookScroll.alpha > 0.5f) {
        val aperture = prefs.apertureMode
        if (looksOpen) {
            smoothShow(tvLookCard, shiftDp = 10f, duration = 200L)
            mainHandler.removeCallbacks(hideLensCard)
            smoothHide(lensCard, shiftDp = 8f, duration = 140L)
            smoothHide(photoLensPill, shiftDp = 4f, duration = 120L)
            smoothHide(lensCodeLayout, shiftDp = 4f, duration = 120L)
        } else {
            smoothHide(tvLookCard, shiftDp = 6f, duration = 150L)
            if (aperture) {
                smoothHide(photoLensPill, shiftDp = 4f, duration = 120L)
                smoothShow(lensCodeLayout, shiftDp = 6f, duration = 180L)
            } else {
                smoothHide(lensCodeLayout, shiftDp = 4f, duration = 120L)
                smoothShow(photoLensPill, shiftDp = 6f, duration = 180L)
            }
        }
    }

    /** The middle strip holds the ruler, the f-stop dial or the white balance chips. */
    private fun updateControlRow(manualOpen: Boolean = paramStrip.visibility == View.VISIBLE && paramStrip.alpha > 0.5f) {
        val stops = prefs.apertureMode && !manualOpen
        val wbChips = manualOpen && activeDial == Dial.WB && params.wbKelvin == null // kelvin uses the ruler
        if (stops) smoothShow(apertureScroll, shiftDp = 4f, duration = 170L) else smoothHide(apertureScroll, shiftDp = 4f, duration = 120L)
        if (wbChips) smoothShow(wbChipScroll, shiftDp = 4f, duration = 170L) else smoothHide(wbChipScroll, shiftDp = 4f, duration = 120L)
        if (!stops && !wbChips) smoothShow(rulerSlider, shiftDp = 4f, duration = 170L) else smoothHide(rulerSlider, shiftDp = 4f, duration = 120L)
    }

    private fun toggleParamStrip() {
        val opening = paramStrip.visibility != View.VISIBLE || paramStrip.alpha < 0.5f
        if (opening) {
            smoothShow(paramStrip, shiftDp = 6f, duration = 190L)
        } else {
            smoothHide(paramStrip, shiftDp = 6f, duration = 150L)
        }
        activeDial = Dial.EV
        updateControlRow(manualOpen = opening)
        refreshControls()
    }

    private fun applyLookToPreview() {
        val look = Looks.byId(prefs.lookId)
        btnLookBadge.text = look.code.replaceFirst(" ", "\n")
        tvLookCard.text = look.description
        for (i in 0 until lookBar.childCount) {
            val child = lookBar.getChildAt(i) as TextView
            val selected = Looks.ALL[i].id == look.id
            child.setTextColor(
                ContextCompat.getColor(this, if (selected) R.color.accent else R.color.text_primary)
            )
            if (selected) {
                child.post {
                    lookScroll.smoothScrollTo(child.left - (lookScroll.width - child.width) / 2, 0)
                }
            }
        }
        val matrix = if (prefs.captureFormat.jpeg) look.previewMatrix() else null
        viewfinder.setLayerPaint(matrix?.let { Paint().apply { colorFilter = ColorMatrixColorFilter(it) } })
    }

    private fun debugReport(cam: RawCameraInfo): String = buildString {
        appendLine("Robcam ${packageManager.getPackageInfo(packageName, 0).versionName}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("Format ${prefs.captureFormat.label}, look ${Looks.byId(prefs.lookId).code}, OIS ${prefs.enableOis}")
        appendLine("Viewfinder ${viewfinder.width}x${viewfinder.height}, transform ${viewfinder.getTransform(null)}")
        appendLine("Manual $params")
        appendLine("Last shot: ${controller.lastShot}")
        appendLine("Status: ${tvStatus.text}")
        appendLine()
        for (lens in rawCameras) {
            appendLine("--- ${lens.label}" + if (lens.cameraId == cam.cameraId) " (active)" else "")
            appendLine(lens.buildDiagnostics())
        }
    }

    private fun toggleExposureMode() {
        params = if (params.manualExposure) {
            params.copy(manualExposure = false)
        } else {
            params.copy(
                manualExposure = true,
                manualIso = controller.lastAutoIso,
                manualShutterNs = controller.lastAutoShutterNs
            )
        }
        controller.updateParams(params)
        refreshControls()
    }

    private fun setupOrientationListener() {
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val snapped = ((orientation + 45) / 90 * 90) % 360
                controller.deviceRotationDegrees = snapped
            }
        }
    }

    private fun discoverCameras() {
        rawCameras.clear()
        rawCameras.addAll(CameraDiscovery.discoverRearRawCameras(cameraManager))
        if (rawCameras.isEmpty()) {
            tvStatus.text = getString(R.string.no_raw_cam)
            updateLensPillStyles()
            return
        }

        // Default to the 24mm main lens (or ~20-30mm range)
        activeCam = rawCameras.firstOrNull { it.cameraId == prefs.lastLensId }
            ?: rawCameras.firstOrNull { it.eqFocalMm in 20..30 }
            ?: rawCameras.first()

        for ((viewId, cam) in pillCameras()) {
            findViewById<View>(viewId).setOnClickListener {
                if (cam != null && activeCam?.cameraId != cam.cameraId) {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    switchCamera(cam)
                }
            }
        }
        updateLensPillStyles()
    }

    /** SOG02 lens IDs (3 = 16mm, 2 = 24mm, 4 = 70mm), matched by focal length on other phones. */
    private fun pillCameras(): List<Pair<Int, RawCameraInfo?>> {
        fun find(id: String, focal: IntRange) =
            rawCameras.firstOrNull { it.cameraId == id && it.eqFocalMm in focal }
                ?: rawCameras.firstOrNull { it.eqFocalMm in focal }
        return listOf(
            R.id.pillLens16 to find("3", 10..19),
            R.id.pillLens24 to find("2", 20..35),
            R.id.pillLens70 to find("4", 50..100)
        )
    }

    private fun updateLensPillStyles() {
        for ((viewId, cam) in pillCameras()) {
            val tv = findViewById<TextView>(viewId)
            tv.visibility = if (cam == null) View.GONE else View.VISIBLE
            val selected = cam != null && cam.cameraId == activeCam?.cameraId
            if (selected) tv.setBackgroundResource(R.drawable.bg_lens_active_red) else tv.background = null
            tv.setTextColor(if (selected) Color.WHITE else Color.parseColor("#8E8E93"))
            tv.setTypeface(Typeface.MONOSPACE, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun switchCamera(info: RawCameraInfo) {
        activeCam = info
        prefs.lastLensId = info.cameraId
        controller.clearDepth() // the old lens framed a different scene
        controller.setBokehFocus(0.5f, 0.5f)
        viewfinder.alpha = 0f // hide the old lens frame while the new one starts
        if (params.manualExposure) {
            params = params.copy(
                manualIso = params.manualIso.coerceIn(info.isoRange.lower, info.isoRange.upper),
                manualShutterNs = params.manualShutterNs.coerceIn(info.shutterRangeNs.lower, info.shutterRangeNs.upper)
            )
        }
        // Reset lens-specific manual focus & torch if unsupported
        params = params.copy(
            manualFocus = if (info.minFocusDistance > 0f) params.manualFocus else false,
            focusDistance = params.focusDistance.coerceIn(0f, info.minFocusDistance),
            torchOn = if (info.hasFlash) params.torchOn else false,
            wbKelvin = if (controller.supportsKelvin(info)) params.wbKelvin else null
        )
        updateLensPillStyles()
        controller.updateParams(params)
        tvStatus.text = "Switching to ${info.label}..."
        if (viewfinder.isAvailable) {
            configureTransform(viewfinder.width, viewfinder.height, info)
            controller.openCamera(info, viewfinder)
        }
        overlayView.resetFocusPoint()
        overlayView.setPeaking(null)
        telemetry = null
        refreshControls()
    }

    override fun onResume() {
        super.onResume()
        orientationListener?.enable()
        gravitySensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        if (viewfinder.isAvailable) {
            ensurePermissionAndOpen()
        } else {
            viewfinder.surfaceTextureListener = surfaceListener
        }
        startHistogramLoop()
        startDepthLoop()
        startPeakingLoop()
        loadLatestThumbnail()
    }

    override fun onPause() {
        cancelSelfTimer()
        resetShutterButtonState()
        viewfinder.alpha = 0f // no stale, stretched frame on return
        histogramActive = false
        mainHandler.removeCallbacks(histogramRunnable)
        mainHandler.removeCallbacks(depthRunnable)
        mainHandler.removeCallbacks(peakingRunnable)
        overlayView.setPeaking(null)
        controller.clearDepth()
        orientationListener?.disable()
        sensorManager.unregisterListener(this)
        controller.closeCamera()
        super.onPause()
    }

    override fun onDestroy() {
        depthEstimator.release()
        controller.shutdown()
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            activeCam?.let { configureTransform(width, height, it) }
            ensurePermissionAndOpen()
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            activeCam?.let {
                // TextureView resets the buffer to the view size on resize, which distorts the image
                surface.setDefaultBufferSize(it.previewSize.width, it.previewSize.height)
                configureTransform(width, height, it)
            }
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    /**
     * Prevents preview stretching on Sony Xperia 5 II's tall 21:9 CinemaWide OLED screen
     * by applying a proper aspect-ratio fit matrix onto the TextureView.
     */
    private fun configureTransform(viewWidth: Int, viewHeight: Int, info: RawCameraInfo) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())

        // In portrait UI, sensor preview width/height are swapped for 90° / 270° sensors
        val isRotated = info.sensorOrientation == 90 || info.sensorOrientation == 270
        val bufferW = (if (isRotated) info.previewSize.height else info.previewSize.width).toFloat()
        val bufferH = (if (isRotated) info.previewSize.width else info.previewSize.height).toFloat()

        // Scale the preview so it fits cleanly inside the viewfinder card without distortion (letterboxed on OLED black)
        val scale = minOf(viewWidth / bufferW, viewHeight / bufferH)
        val scaledW = bufferW * scale
        val scaledH = bufferH * scale
        val scaleX = scaledW / viewWidth
        val scaleY = scaledH / viewHeight
        matrix.setScale(scaleX, scaleY, viewRect.centerX(), viewRect.centerY())
        viewfinder.setTransform(matrix)
    }

    private fun ensurePermissionAndOpen() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        if (needed.contains(Manifest.permission.CAMERA)) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 2001)
            return
        }

        val cam = activeCam ?: rawCameras.firstOrNull()
        if (cam != null) {
            configureTransform(viewfinder.width, viewfinder.height, cam)
            controller.openCamera(cam, viewfinder)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2001 && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            ensurePermissionAndOpen()
            loadLatestThumbnail()
        } else {
            Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
        }
    }

    // Sony Xperia 5 II two-stage shutter button, plus optional volume key shutter
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_FOCUS -> {
                if (event.repeatCount == 0) onHalfPress()
                true
            }
            KeyEvent.KEYCODE_CAMERA -> {
                if (event.repeatCount == 0) onFullPress()
                true
            }
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (prefs.volumeShutter) {
                    if (event.repeatCount == 0) onShutterRequested()
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_FOCUS -> {
                onHalfRelease()
                true
            }
            KeyEvent.KEYCODE_CAMERA -> true
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN ->
                prefs.volumeShutter || super.onKeyUp(keyCode, event)
            else -> super.onKeyUp(keyCode, event)
        }
    }

    private fun onHalfPress() {
        halfPressed = true
        releaseAfterShot = false
        viewfinder.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val scanning = controller.halfPress()
        focusState = if (scanning) FocusState.SCANNING else FocusState.DONE
        overlayView.showHalfPress(if (scanning) null else true)
        setFocusDot(if (scanning) R.color.signal_red else R.color.accent_green)
        mainHandler.removeCallbacks(focusTimeout)
        if (scanning) mainHandler.postDelayed(focusTimeout, 900L)
    }

    /** Full press waits for a running focus scan, so the frame is not taken mid-hunt. */
    private fun onFullPress() {
        if (halfPressed && focusState == FocusState.SCANNING) {
            shotPending = true
        } else {
            onShutterRequested()
        }
    }

    private fun onFocusSettled(focused: Boolean) {
        if (focusState != FocusState.SCANNING) return
        mainHandler.removeCallbacks(focusTimeout)
        focusState = FocusState.DONE
        overlayView.showHalfPress(focused)
        setFocusDot(if (focused) R.color.accent_green else R.color.signal_red)
        if (shotPending) {
            shotPending = false
            onShutterRequested()
        }
        if (releaseAfterShot) finishHalfPress()
    }

    private fun onHalfRelease() {
        // A quick full press can be let go before focus settles: take the shot first
        if (shotPending) releaseAfterShot = true else finishHalfPress()
    }

    private fun finishHalfPress() {
        resetShutterButtonState()
        controller.releaseHalfPress()
        overlayView.hideFocus()
    }

    private fun resetShutterButtonState() {
        mainHandler.removeCallbacks(focusTimeout)
        halfPressed = false
        shotPending = false
        releaseAfterShot = false
        focusState = FocusState.IDLE
        setFocusDot(R.color.stroke_subtle)
    }

    /** Top-bar dot: grey idle, red while focusing or if focus failed, green when locked. */
    private fun setFocusDot(colorRes: Int) {
        focusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun onShutterRequested() {
        if (controller.isCapturing) return
        if (selfTimer != null) {
            cancelSelfTimer()
            return
        }
        val delaySec = prefs.selfTimerSec
        if (delaySec <= 0) {
            fireCaptureNow()
        } else {
            btnShutter.setCountdown(delaySec)
            selfTimer = object : CountDownTimer(delaySec * 1000L, 1000L) {
                override fun onTick(millisUntilFinished: Long) {
                    val left = ((millisUntilFinished + 400L) / 1000L).toInt().coerceAtLeast(1)
                    btnShutter.setCountdown(left)
                    btnShutter.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }

                override fun onFinish() {
                    selfTimer = null
                    btnShutter.setCountdown(null)
                    fireCaptureNow()
                }
            }.start()
        }
    }

    private fun cancelSelfTimer() {
        selfTimer?.cancel()
        selfTimer = null
        btnShutter.setCountdown(null)
    }

    private fun fireCaptureNow() {
        btnShutter.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        shutterFlash.alpha = 1f
        mainHandler.postDelayed({ shutterFlash.alpha = 0f }, 60L)
        controller.capture()
    }

    private fun toggleTorch() {
        val cam = activeCam ?: return
        if (!cam.hasFlash) {
            Toast.makeText(this, "The ${cam.label} lens has no flash", Toast.LENGTH_SHORT).show()
            return
        }
        params = params.copy(torchOn = !params.torchOn)
        controller.updateParams(params)
    }

    private fun selectDial(dial: Dial) {
        activeDial = dial
        updateControlRow()
        refreshControls()
    }

    /** Standard third-stop shutter times inside what this sensor supports. */
    private fun shutterStops(info: RawCameraInfo): List<Long> {
        val seconds = doubleArrayOf(
            8000.0, 6400.0, 5000.0, 4000.0, 3200.0, 2500.0, 2000.0, 1600.0, 1250.0, 1000.0, 800.0, 640.0,
            500.0, 400.0, 320.0, 250.0, 200.0, 160.0, 125.0, 100.0, 80.0, 60.0, 50.0, 40.0, 30.0, 25.0,
            20.0, 15.0, 13.0, 10.0, 8.0, 6.0, 5.0, 4.0
        ).map { 1.0 / it } + listOf(
            0.3, 0.4, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0,
            10.0, 13.0, 15.0, 20.0, 25.0, 30.0
        )
        val range = info.shutterRangeNs
        return seconds.map { (it * 1_000_000_000.0).toLong() }
            .filter { it in range.lower..range.upper }
            .ifEmpty { listOf(range.lower, range.upper) }
    }

    private fun isoStops(info: RawCameraInfo): List<Int> {
        val range = info.isoRange
        val standard = listOf(
            25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
            1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800
        )
        return (standard.filter { it in range.lower..range.upper } + range.lower + range.upper)
            .distinct().sorted()
    }

    private fun refreshControls() {
        renderDials()
        val info = activeCam ?: return
        when (activeDial) {
            Dial.SHUTTER -> {
                val stops = shutterStops(info)
                val ns = if (params.manualExposure) params.manualShutterNs else controller.lastAutoShutterNs
                rulerSlider.isEnabled = true
                rulerSlider.maxProgress = stops.size - 1
                rulerSlider.progress = stops.indices.minByOrNull { abs(ln(stops[it].toDouble() / ns)) } ?: 0
            }
            Dial.ISO -> {
                val stops = isoStops(info)
                val iso = if (params.manualExposure) params.manualIso else controller.lastAutoIso
                rulerSlider.isEnabled = true
                rulerSlider.maxProgress = stops.size - 1
                rulerSlider.progress = stops.indices.minByOrNull { abs(stops[it] - iso) } ?: 0
            }
            Dial.EV -> {
                val range = controller.getEvRange(info)
                rulerSlider.isEnabled = !params.manualExposure
                rulerSlider.maxProgress = (range.upper - range.lower).coerceAtLeast(1)
                rulerSlider.progress = (params.evIndex - range.lower).coerceIn(0, rulerSlider.maxProgress)
            }
            Dial.FOCUS -> {
                val d = if (params.manualFocus) params.focusDistance else controller.lastAutoFocusDist
                rulerSlider.isEnabled = info.minFocusDistance > 0f
                rulerSlider.maxProgress = 100
                rulerSlider.progress = if (info.minFocusDistance > 0f) {
                    ((d / info.minFocusDistance) * 100f).roundToInt().coerceIn(0, 100)
                } else 0
            }
            Dial.WB -> {
                val kelvin = params.wbKelvin
                updateControlRow()
                if (kelvin != null) {
                    rulerSlider.isEnabled = true
                    rulerSlider.maxProgress =
                        (WhiteBalance.MAX_KELVIN - WhiteBalance.MIN_KELVIN) / WhiteBalance.STEP_KELVIN
                    rulerSlider.progress = (kelvin - WhiteBalance.MIN_KELVIN) / WhiteBalance.STEP_KELVIN
                }
                updateWbChipStyles()
            }
            null -> Unit
        }
        rulerSlider.label = when (activeDial) {
            Dial.SHUTTER -> dialValues.getValue(Dial.SHUTTER).text.toString()
            Dial.ISO -> "ISO " + dialValues.getValue(Dial.ISO).text
            Dial.EV -> "EV " + dialValues.getValue(Dial.EV).text
            Dial.FOCUS -> dialValues.getValue(Dial.FOCUS).text.toString()
            Dial.WB -> params.wbKelvin?.let { "${it}K" } ?: ""
            else -> ""
        }
        rulerSlider.invalidate()
    }

    /** White values are set by hand, grey values are chosen by the camera. */
    private fun renderDials() {
        val info = activeCam ?: return
        val live = telemetry
        val manual = params.manualExposure

        fun show(dial: Dial, text: String, byHand: Boolean) {
            dialValues.getValue(dial).apply {
                this.text = text
                setTextColor(ContextCompat.getColor(context, if (byHand) R.color.text_primary else R.color.text_secondary))
            }
            dialLabels.getValue(dial).setTextColor(
                ContextCompat.getColor(this, if (activeDial == dial) R.color.accent else R.color.text_muted)
            )
        }

        val ns = if (manual) params.manualShutterNs else live?.shutterNs
        show(Dial.SHUTTER, ns?.let { RawCameraInfo.formatShutterStatic(it) } ?: "—", manual)
        val iso = if (manual) params.manualIso else live?.iso
        show(Dial.ISO, iso?.toString() ?: "—", manual)
        val ev = params.evIndex * controller.getEvStep(info)
        show(Dial.EV, if (manual) "—" else String.format(Locale.US, "%+.1f", ev), !manual && params.evIndex != 0)

        val focus = when {
            info.minFocusDistance <= 0f -> "Fixed"
            !params.manualFocus -> "AF"
            params.focusDistance < 0.05f -> "∞"
            else -> String.format(Locale.US, "%.2fm", 1f / params.focusDistance)
        }
        show(Dial.FOCUS, focus, params.manualFocus)
        show(
            Dial.WB,
            params.wbKelvin?.let { "${it}K" } ?: params.wbPreset.label,
            params.wbKelvin != null || params.wbPreset != WbPreset.AUTO
        )

        tvExposureMode.text = if (manual) "M" else "P"
    }

    private fun applyRulerValue(progress: Int) {
        val info = activeCam ?: return
        when (activeDial) {
            Dial.SHUTTER -> {
                val stops = shutterStops(info)
                val iso = if (params.manualExposure) params.manualIso else controller.lastAutoIso
                params = params.copy(
                    manualExposure = true,
                    manualIso = iso,
                    manualShutterNs = stops[progress.coerceIn(0, stops.lastIndex)]
                )
            }
            Dial.ISO -> {
                val stops = isoStops(info)
                val ns = if (params.manualExposure) params.manualShutterNs else controller.lastAutoShutterNs
                params = params.copy(
                    manualExposure = true,
                    manualShutterNs = ns,
                    manualIso = stops[progress.coerceIn(0, stops.lastIndex)]
                )
            }
            Dial.EV -> {
                val range = controller.getEvRange(info)
                params = params.copy(evIndex = (range.lower + progress).coerceIn(range.lower, range.upper))
            }
            Dial.FOCUS -> {
                if (info.minFocusDistance <= 0f) return
                params = params.copy(manualFocus = true, focusDistance = (progress / 100f) * info.minFocusDistance)
            }
            Dial.WB -> {
                if (params.wbKelvin == null) return
                params = params.copy(wbKelvin = WhiteBalance.MIN_KELVIN + progress * WhiteBalance.STEP_KELVIN)
            }
            null -> return
        }
        controller.updateParams(params)
        refreshControls()
    }

    private fun resetDialToAuto() {
        params = when (activeDial) {
            Dial.SHUTTER, Dial.ISO -> params.copy(manualExposure = false)
            Dial.EV -> params.copy(evIndex = 0)
            Dial.FOCUS -> params.copy(manualFocus = false)
            Dial.WB -> params.copy(wbPreset = WbPreset.AUTO, wbKelvin = null)
            null -> return
        }
        controller.updateParams(params)
        refreshControls()
    }

    private fun buildWbChips() {
        wbChipRow.removeAllViews()
        for (wb in WbPreset.values()) {
            val chip = TextView(this).apply {
                text = wb.label
                textSize = 12f
                setPadding(28, 16, 28, 16)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    params = params.copy(wbPreset = wb, wbKelvin = null)
                    controller.updateParams(params)
                    refreshControls()
                }
            }
            wbChipRow.addView(chip)
        }
        // Last chip: white balance in kelvin, shown only on lenses that allow manual gains
        wbChipRow.addView(TextView(this).apply {
            text = "Kelvin"
            textSize = 12f
            setPadding(28, 16, 28, 16)
            isClickable = true
            isFocusable = true
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                params = params.copy(wbPreset = WbPreset.AUTO, wbKelvin = 5500)
                controller.updateParams(params)
                refreshControls()
            }
        })
        updateWbChipStyles()
    }

    private fun updateWbChipStyles() {
        wbChipRow.getChildAt(WbPreset.values().size)?.visibility =
            if (activeCam?.let { controller.supportsKelvin(it) } == true) View.VISIBLE else View.GONE
        for (i in 0 until wbChipRow.childCount) {
            val tv = wbChipRow.getChildAt(i) as? TextView ?: continue
            val selected = WbPreset.values().getOrNull(i) == params.wbPreset
            tv.setTextColor(ContextCompat.getColor(this, if (selected) R.color.accent else R.color.text_primary))
        }
    }

    private fun applyOverlayPrefs() {
        overlayView.setGridMode(prefs.gridMode)
        overlayView.setShowLevel(prefs.showLevel)
        histogramView.visibility = if (prefs.showHistogram) View.VISIBLE else View.GONE
        if (!prefs.showPeaking) overlayView.setPeaking(null)
        updateModeBadge()
    }

    private fun updateModeBadge() {
        val parts = mutableListOf<String>()
        if (prefs.selfTimerSec > 0) parts.add("${prefs.selfTimerSec}s")
        if (prefs.aebMode != AebMode.OFF) parts.add("AEB ${prefs.aebMode.label}")
        if (parts.isEmpty()) {
            tvModeIndicator.visibility = View.GONE
        } else {
            tvModeIndicator.visibility = View.VISIBLE
            tvModeIndicator.text = parts.joinToString(" · ")
        }
    }

    private fun startHistogramLoop() {
        histogramActive = true
        mainHandler.removeCallbacks(histogramRunnable)
        if (prefs.showHistogram) {
            mainHandler.postDelayed(histogramRunnable, 300L)
        }
    }

    private val peakingRunnable = object : Runnable {
        override fun run() {
            if (!prefs.showPeaking) return
            if (viewfinder.isAvailable && viewfinder.alpha > 0f) {
                try {
                    viewfinder.getBitmap(270, 360)?.let { sample ->
                        analysisExecutor.execute {
                            val mask = FocusPeaking.mask(sample)
                            sample.recycle()
                            runOnUiThread { if (prefs.showPeaking) overlayView.setPeaking(mask) }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            mainHandler.postDelayed(this, 160L)
        }
    }

    private fun startPeakingLoop() {
        mainHandler.removeCallbacks(peakingRunnable)
        if (prefs.showPeaking) mainHandler.postDelayed(peakingRunnable, 300L)
    }

    // Quick functions shared by the FN buttons and the mode sheet tiles
    private val functionRows = listOf(
        "format" to R.id.fnOptFileFormat,
        "grid" to R.id.fnOptGrid,
        "timer" to R.id.fnOptTimer,
        "flash" to R.id.fnOptFlash,
        "level" to R.id.fnOptLevel,
        "histogram" to R.id.fnOptHistogram,
        "peaking" to R.id.fnOptFocusPeaking
    )

    private fun functionName(id: String) = when (id) {
        "format" -> "File Format"
        "grid" -> "Grid"
        "timer" -> "Timer"
        "flash" -> "Flash"
        "level" -> "Level Indicator"
        "histogram" -> "Histogram"
        else -> "Focus Peaking"
    }

    private fun functionValue(id: String): String {
        fun onOff(on: Boolean) = if (on) "On" else "Off"
        return when (id) {
            "format" -> prefs.captureFormat.label
            "grid" -> prefs.gridMode.label
            "timer" -> if (prefs.selfTimerSec == 0) "Off" else "${prefs.selfTimerSec}s"
            "flash" -> onOff(params.torchOn)
            "level" -> onOff(prefs.showLevel)
            "histogram" -> onOff(prefs.showHistogram)
            else -> onOff(prefs.showPeaking)
        }
    }

    /** Steps a function to its next value. */
    private fun runFunction(id: String) {
        when (id) {
            "format" -> {
                val all = CaptureFormat.values()
                setCaptureFormat(all[(prefs.captureFormat.ordinal + 1) % all.size])
            }
            "grid" -> {
                val all = GridMode.values()
                prefs.gridMode = all[(prefs.gridMode.ordinal + 1) % all.size]
            }
            "timer" -> prefs.selfTimerSec = when (prefs.selfTimerSec) {
                0 -> 3
                3 -> 10
                else -> 0
            }
            "flash" -> toggleTorch()
            "level" -> prefs.showLevel = !prefs.showLevel
            "histogram" -> {
                prefs.showHistogram = !prefs.showHistogram
                startHistogramLoop()
            }
            "peaking" -> {
                prefs.showPeaking = !prefs.showPeaking
                startPeakingLoop()
            }
        }
        applyOverlayPrefs()
    }

    private fun showSheet(dialog: BottomSheetDialog, view: View) {
        dialog.setContentView(view)
        // The layout draws its own rounded background
        (view.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)

        val glass = FrostedGlassDrawable(viewfinder, 28f * resources.displayMetrics.density)
        glass.refresh()
        view.background = glass
        dialog.window?.setDimAmount(0.1f) // keep the scene visible around the panel
        val update = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                glass.refresh()
                mainHandler.postDelayed(this, 120L)
            }
        }
        dialog.show()
        mainHandler.post(update)
    }

    private fun showFunctionSheet(slot: Int) {
        val dialog = BottomSheetDialog(this, R.style.PureRawSheetDialog)
        val view = layoutInflater.inflate(R.layout.sheet_choose_function, null)

        fun render() {
            val assigned = if (slot == 1) prefs.fn1Function else prefs.fn2Function
            for ((id, rowId) in functionRows) {
                view.findViewById<TextView>(rowId).apply {
                    text = "${functionName(id)}  ·  ${functionValue(id)}"
                    setTextColor(
                        if (id == assigned) ContextCompat.getColor(context, R.color.accent)
                        else Color.parseColor("#8E8E93")
                    )
                }
            }
        }
        // Picking a row assigns it to this FN button and steps its value
        for ((id, rowId) in functionRows) {
            view.findViewById<View>(rowId).setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (slot == 1) prefs.fn1Function = id else prefs.fn2Function = id
                runFunction(id)
                render()
            }
        }
        view.findViewById<View>(R.id.btnDoneChooseFunction).setOnClickListener { dialog.dismiss() }
        render()
        showSheet(dialog, view)
    }

    private fun showModeSheet() {
        val dialog = BottomSheetDialog(this, R.style.PureRawSheetDialog)
        val view = layoutInflater.inflate(R.layout.sheet_settings, null)

        fun tileFace(tileId: Int) = view.findViewById<android.view.ViewGroup>(tileId).getChildAt(0)

        fun render() {
            val aperture = prefs.apertureMode
            view.findViewById<TextView>(R.id.tvTabPhoto)
                .setTextColor(Color.parseColor(if (aperture) "#8E8E93" else "#FFFFFF"))
            view.findViewById<TextView>(R.id.tvTabAperture)
                .setTextColor(Color.parseColor(if (aperture) "#FFFFFF" else "#8E8E93"))
            view.findViewById<View>(R.id.indicatorTabPhoto).visibility = if (aperture) View.INVISIBLE else View.VISIBLE
            view.findViewById<View>(R.id.indicatorTabAperture).visibility = if (aperture) View.VISIBLE else View.INVISIBLE

            view.findViewById<TextView>(R.id.tvTileFormat).text = prefs.captureFormat.label.replace("JPEG", "JPG")
            view.findViewById<TextView>(R.id.tvTileLooks).text = Looks.byId(prefs.lookId).code
            view.findViewById<ImageView>(R.id.ivTileFlash)
                .setImageResource(if (params.torchOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
            view.findViewById<TextView>(R.id.tvTileTimer).text = functionValue("timer").uppercase(Locale.US)

            // Switched-off tiles are dimmed
            tileFace(R.id.tileGrid).alpha = if (prefs.gridMode == GridMode.OFF) 0.4f else 1f
            tileFace(R.id.tileLevel).alpha = if (prefs.showLevel) 1f else 0.4f
            tileFace(R.id.tileFocusPeaking).alpha = if (prefs.showPeaking) 1f else 0.4f
            tileFace(R.id.tileHistogram).alpha = if (prefs.showHistogram) 1f else 0.4f
        }

        for ((tabId, aperture) in listOf(R.id.tabSheetPhoto to false, R.id.tabSheetAperture to true)) {
            view.findViewById<View>(tabId).setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                prefs.apertureMode = aperture
                applyApertureMode()
                render()
            }
        }
        val tiles = listOf(
            R.id.tileFormat to "format",
            R.id.tileFlash to "flash",
            R.id.tileTimer to "timer",
            R.id.tileGrid to "grid",
            R.id.tileLevel to "level",
            R.id.tileFocusPeaking to "peaking",
            R.id.tileHistogram to "histogram"
        )
        for ((tileId, function) in tiles) {
            view.findViewById<View>(tileId).setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                runFunction(function)
                render()
            }
        }
        view.findViewById<View>(R.id.tileLooks).setOnClickListener {
            dialog.dismiss()
            if (lookScroll.visibility != View.VISIBLE) toggleLookBar()
        }

        val battery = (getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        view.findViewById<TextView>(R.id.tvBatteryPercent).text = "$battery%"
        view.findViewById<View>(R.id.btnOpenFullSettings).setOnClickListener {
            dialog.dismiss()
            showAdvancedSheet()
        }
        render()
        showSheet(dialog, view)
    }

    private fun showAdvancedSheet() {
        val dialog = BottomSheetDialog(this, R.style.PureRawSheetDialog)
        val view = layoutInflater.inflate(R.layout.sheet_advanced, null)

        val formatRow = view.findViewById<LinearLayout>(R.id.sheetFormatRow)
        view.findViewById<View>(R.id.btnCameraInfo).setOnClickListener { showDiagnosticsDialog() }
        val gridRow = view.findViewById<LinearLayout>(R.id.sheetGridRow)
        val timerRow = view.findViewById<LinearLayout>(R.id.sheetTimerRow)
        val aebRow = view.findViewById<LinearLayout>(R.id.sheetAebRow)

        fun populateChips(
            row: LinearLayout,
            items: List<Pair<String, Boolean>>,
            onClick: (Int) -> Unit
        ) {
            row.removeAllViews()
            items.forEachIndexed { idx, (label, selected) ->
                val tv = TextView(this).apply {
                    text = label
                    textSize = 11f
                    gravity = android.view.Gravity.CENTER
                    setPadding(24, 14, 24, 14)
                    background = GradientDrawable().apply {
                        cornerRadius = 6f
                        setColor(if (selected) Color.parseColor("#F2F2F0") else Color.parseColor("#1F1F1F"))
                    }
                    setTextColor(if (selected) Color.BLACK else Color.WHITE)
                    setOnClickListener { onClick(idx) }
                }
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(4, 0, 4, 0)
                }
                row.addView(tv, lp)
            }
        }

        fun refreshGridChips() {
            populateChips(gridRow, GridMode.values().map { it.label to (prefs.gridMode == it) }) { idx ->
                prefs.gridMode = GridMode.values()[idx]
                applyOverlayPrefs()
                refreshGridChips()
            }
        }

        val timerChoices = listOf(0, 3, 10)
        fun refreshTimerChips() {
            populateChips(
                timerRow,
                timerChoices.map { (if (it == 0) "Off" else "${it}s") to (prefs.selfTimerSec == it) }
            ) { idx ->
                prefs.selfTimerSec = timerChoices[idx]
                updateModeBadge()
                refreshTimerChips()
            }
        }

        fun refreshAebChips() {
            populateChips(aebRow, AebMode.values().map { it.label to (prefs.aebMode == it) }) { idx ->
                prefs.aebMode = AebMode.values()[idx]
                updateModeBadge()
                refreshAebChips()
            }
        }

        fun refreshFormatChips() {
            populateChips(formatRow, CaptureFormat.values().map { it.label to (prefs.captureFormat == it) }) { idx ->
                setCaptureFormat(CaptureFormat.values()[idx])
                refreshFormatChips()
            }
        }

        refreshFormatChips()
        refreshGridChips()
        refreshTimerChips()
        refreshAebChips()

        view.findViewById<SwitchCompat>(R.id.swLevel).apply {
            isChecked = prefs.showLevel
            setOnCheckedChangeListener { _, checked ->
                prefs.showLevel = checked
                applyOverlayPrefs()
            }
        }
        view.findViewById<SwitchCompat>(R.id.swHistogram).apply {
            isChecked = prefs.showHistogram
            setOnCheckedChangeListener { _, checked ->
                prefs.showHistogram = checked
                applyOverlayPrefs()
                if (checked) startHistogramLoop()
            }
        }
        view.findViewById<SwitchCompat>(R.id.swOis).apply {
            isChecked = prefs.enableOis
            setOnCheckedChangeListener { _, checked ->
                prefs.enableOis = checked
                controller.applyPreviewSettings()
            }
        }
        view.findViewById<SwitchCompat>(R.id.swVolumeShutter).apply {
            isChecked = prefs.volumeShutter
            setOnCheckedChangeListener { _, checked ->
                prefs.volumeShutter = checked
            }
        }
        view.findViewById<SwitchCompat>(R.id.swShadingOff).apply {
            isChecked = prefs.forceShadingOff
            setOnCheckedChangeListener { _, checked ->
                prefs.forceShadingOff = checked
                controller.applyPreviewSettings()
            }
        }
        view.findViewById<SwitchCompat>(R.id.swLensShadingMap).apply {
            isChecked = prefs.embedLensShadingMap
            setOnCheckedChangeListener { _, checked ->
                prefs.embedLensShadingMap = checked
            }
        }
        view.findViewById<SwitchCompat>(R.id.swEmbedThumb).apply {
            isChecked = prefs.embedThumbnail
            setOnCheckedChangeListener { _, checked ->
                prefs.embedThumbnail = checked
            }
        }

        showSheet(dialog, view)
    }

    private fun showDiagnosticsDialog() {
        val cam = activeCam ?: return
        AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Camera information")
            .setMessage(cam.buildDiagnostics())
            .setNeutralButton("Share report") { _, _ ->
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, debugReport(cam))
                startActivity(Intent.createChooser(send, "Share debug report"))
            }
            .setPositiveButton("OK", null)
            .show()
    }

    private fun loadLatestThumbnail() {
        analysisExecutor.execute {
            try {
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.MediaColumns.RELATIVE_PATH
                )
                val selection = List(3) { "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" }.joinToString(" OR ")
                val selectionArgs = arrayOf("%Robcam%", "%PureRawCam%", "%ROBIN Camera%") // old folders too
                val sort = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sort
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                        val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                        val bm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            contentResolver.loadThumbnail(uri, android.util.Size(160, 160), null)
                        } else null
                        if (bm != null) {
                            runOnUiThread {
                                btnGallery.imageTintList = null
                                btnGallery.setPadding(0, 0, 0, 0)
                                btnGallery.scaleType = ImageView.ScaleType.CENTER_CROP
                                btnGallery.setImageBitmap(bm)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    // RawCameraCallbacks
    override fun onCameraReady(info: RawCameraInfo) {
        runOnUiThread {
            btnShutter.setBusy(false, 0f)
            tvStatus.text = "${info.label} · ${info.megaPixels}"
            configureTransform(viewfinder.width, viewfinder.height, info)
            viewfinder.animate().cancel()
            viewfinder.animate().alpha(1f).setStartDelay(250L).setDuration(120L).start()
            refreshControls()
        }
    }

    override fun onCameraError(message: String) {
        runOnUiThread {
            tvStatus.text = message
        }
    }

    override fun onTelemetry(telemetry: LiveTelemetry) {
        runOnUiThread {
            this.telemetry = telemetry
            renderDials()
        }
    }

    override fun onFocusResult(focused: Boolean) {
        runOnUiThread { onFocusSettled(focused) }
    }

    override fun onExposureClamped(requestedNs: Long, actualNs: Long) {
        runOnUiThread {
            val asked = RawCameraInfo.formatShutterStatic(requestedNs)
            val got = RawCameraInfo.formatShutterStatic(actualNs)
            Toast.makeText(this, "Camera limited the exposure to $got (asked $asked)", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCaptureStarted(totalFrames: Int) {
        runOnUiThread {
            btnShutter.setBusy(true, 0.08f)
            mainHandler.removeCallbacks(statusHideRunnable)
            tvStatus.text = if (totalFrames > 1) "Bracketing 0/$totalFrames" else if (params.manualExposure && params.manualShutterNs >= 500_000_000L) {
                "Exposing ${RawCameraInfo.formatShutterStatic(params.manualShutterNs)}, hold still"
            } else "Capturing"
        }
    }

    override fun onCaptureProgress(completed: Int, total: Int) {
        runOnUiThread {
            val frac = completed.toFloat() / total.coerceAtLeast(1).toFloat()
            btnShutter.setBusy(completed < total, frac)
            if (completed < total) tvStatus.text = "Saving $completed/$total"
        }
    }

    override fun onShotSaved(uri: Uri, fileName: String) {
        runOnUiThread {
            tvStatus.text = "Saved ${fileName.substringAfterLast('.').uppercase(Locale.US)}"
            mainHandler.removeCallbacks(statusHideRunnable)
            mainHandler.postDelayed(statusHideRunnable, 2600L)
        }
    }

    override fun onCaptureFinished() {
        runOnUiThread {
            btnShutter.setBusy(false, 0f)
            loadLatestThumbnail()
        }
    }

    override fun onCaptureFailed(message: String) {
        runOnUiThread {
            if (!controller.isCapturing) btnShutter.setBusy(false, 0f)
            tvStatus.text = message
            mainHandler.removeCallbacks(statusHideRunnable)
            mainHandler.postDelayed(statusHideRunnable, 3000L)
        }
    }

    // Horizon Level SensorListener
    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val norm = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
        if (norm < 1f) return
        val rollDeg = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        val pitchDeg = Math.toDegrees(atan2(z.toDouble(), sqrt((x * x + y * y).toDouble()))).toFloat()
        overlayView.updateHorizon(rollDeg, pitchDeg)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
