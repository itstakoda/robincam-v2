package com.pureraw.cam

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.Looper
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Range
import android.view.Surface
import android.view.TextureView
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow
import kotlin.math.roundToInt

enum class WbPreset(val label: String, val mode: Int) {
    AUTO("AWB", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Daylight", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Cloudy", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    SHADE("Shade", CaptureRequest.CONTROL_AWB_MODE_SHADE),
    FLUORESCENT("Fluorescent", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
    TUNGSTEN("Tungsten", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT)
}

data class CaptureParams(
    val manualExposure: Boolean = false,
    val manualIso: Int = 100,
    val manualShutterNs: Long = 16_666_667L,
    val evIndex: Int = 0,
    val manualFocus: Boolean = false,
    val focusDistance: Float = 0f,
    val wbPreset: WbPreset = WbPreset.AUTO,
    val torchOn: Boolean = false,
    val wbKelvin: Int? = null // manual white balance; only on lenses with MANUAL_POST_PROCESSING
)

data class LiveTelemetry(
    val iso: Int,
    val shutterNs: Long,
    val focusDistance: Float,
    val afState: Int
)

interface RawCameraCallbacks {
    fun onCameraReady(info: RawCameraInfo)
    fun onCameraError(message: String)
    fun onTelemetry(telemetry: LiveTelemetry)
    fun onCaptureStarted(totalFrames: Int)
    fun onCaptureProgress(completed: Int, total: Int)
    fun onShotSaved(uri: Uri, fileName: String)
    fun onCaptureFinished()
    fun onFocusResult(focused: Boolean)
    fun onExposureClamped(requestedNs: Long, actualNs: Long)
    fun onCaptureFailed(message: String)
}

class RawCameraController(
    private val context: Context,
    private val prefs: PreferencesManager,
    private val callbacks: RawCameraCallbacks
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()

    // Grades the JPEG only. Started on the first JPEG; RAW frames never reach it.
    private val glRenderer = GlRenderer(context.applicationContext)

    private var cameraDevice: CameraDevice? = null
    // Bumped on every close, so a late onOpened/onConfigured for an old lens is ignored
    private var generation = 0
    // Last auto colour transform per camera ID, reused when white balance is set in kelvin
    private val autoColorTransforms = HashMap<String, ColorSpaceTransform>()
    @Volatile private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var rawImageReader: ImageReader? = null
    private var viewfinderRef: TextureView? = null

    @Volatile var activeInfo: RawCameraInfo? = null
        private set

    @Volatile var params: CaptureParams = CaptureParams()
        private set

    @Volatile var deviceRotationDegrees: Int = 0

    // Live auto values learned from preview frames (used as baseline for manual switches & AEB)
    @Volatile var lastAutoIso: Int = 100
        private set
    @Volatile var lastAutoShutterNs: Long = 16_666_667L
        private set
    @Volatile var lastAutoFocusDist: Float = 0f
        private set

    private var jpegImageReader: ImageReader? = null

    /** One exposure: may produce a RAW frame, a JPEG, or both. */
    private class Shot(
        val info: RawCameraInfo,
        val baseName: String,
        val orientationDeg: Int,
        val thumb: Bitmap?,
        val wantRaw: Boolean,
        val wantJpeg: Boolean
    ) {
        var result: TotalCaptureResult? = null
        var finished = false
    }

    // All three maps are keyed by sensor timestamp and touched only on the camera thread
    private val shotsByTime = ConcurrentHashMap<Long, Shot>()
    private val rawByTime = ConcurrentHashMap<Long, Image>()
    private val jpegByTime = ConcurrentHashMap<Long, Image>()

    private val totalFramesExpected = AtomicInteger(0)
    private val completedFramesCount = AtomicInteger(0)

    // Focus hold: half-press of the shutter button, or a recent tap on the viewfinder
    @Volatile private var halfPressed = false
    @Volatile private var tapHeld = false
    @Volatile private var afTriggerFrame = Long.MAX_VALUE
    @Volatile private var awaitingFocus = false
    private val releaseTapHold = Runnable {
        tapHeld = false
        if (!halfPressed) cancelFocus()
    }
    private val captureWatchdog = Runnable {
        if (isCapturing) {
            discardPending()
            isCapturing = false
            callbacks.onCaptureFailed("Capture timed out")
        }
    }
    @Volatile var isCapturing: Boolean = false
        private set

    private var lastTelemetryPostMs = 0L
    @Volatile var lastShot: String = "none"
        private set

    fun startThread() {
        if (bgThread != null) return
        bgThread = HandlerThread("CameraBackground").also {
            it.start()
            bgHandler = Handler(it.looper)
        }
    }

    fun stopThread() {
        bgThread?.quitSafely()
        try {
            bgThread?.join(500)
        } catch (_: InterruptedException) {
        }
        bgThread = null
        bgHandler = null
    }

    /** All Camera2 session and capture work goes through here, never the UI thread. */
    private fun onCamera(block: () -> Unit) {
        startThread()
        val handler = bgHandler ?: return
        if (handler.looper == Looper.myLooper()) block() else handler.post(block)
    }

    fun setLook(look: LookProfile) = glRenderer.setLook(look)

    fun updateDepthTexture(buffer: ByteBuffer, width: Int, height: Int) =
        glRenderer.updateDepthTexture(buffer, width, height)

    fun clearDepth() = glRenderer.clearDepth()

    /** Tap point in sensor orientation, used as the in-focus depth in Aperture Mode. */
    fun setBokehFocus(x: Float, y: Float) = glRenderer.setFocusTarget(x, y)

    fun shutdown() {
        closeCamera()
        // Queued behind the close on the camera thread, so the reader close is submitted first.
        onCamera {
            ioExecutor.execute { glRenderer.release() } // after any JPEG still being saved
            ioExecutor.shutdown()
        }
        stopThread() // quitSafely still runs the queued work
    }

    fun openCamera(requested: RawCameraInfo, textureView: TextureView) =
        onCamera { openOnCameraThread(requested, textureView) }

    @SuppressLint("MissingPermission")
    private fun openOnCameraThread(requested: RawCameraInfo, textureView: TextureView) {
        closeCamera()
        val opening = generation
        // Re-read now that permission is granted: without it Android omits the colour
        // calibration keys that DngCreator requires.
        val info = try {
            requested.copy(characteristics = cameraManager.getCameraCharacteristics(requested.cameraId))
        } catch (_: Exception) {
            requested
        }
        activeInfo = info
        viewfinderRef = textureView

        rawImageReader = ImageReader.newInstance(
            info.rawSize.width,
            info.rawSize.height,
            ImageFormat.RAW_SENSOR,
            6 // Room for 5-shot AEB bracket without dropping frames
        ).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                rawByTime[img.timestamp] = img
                tryComplete(img.timestamp)
            }, bgHandler)
        }
        jpegImageReader = ImageReader.newInstance(
            info.jpegSize.width,
            info.jpegSize.height,
            ImageFormat.JPEG,
            6
        ).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                jpegByTime[img.timestamp] = img
                tryComplete(img.timestamp)
            }, bgHandler)
        }

        // openCamera can throw CAMERA_DISABLED synchronously on a background or keyguard relaunch
        runCatching {
            cameraManager.openCamera(info.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (opening != generation) {
                        device.close()
                        return
                    }
                    cameraDevice = device
                    createSession(info, textureView)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (opening == generation) cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (opening != generation) return
                    cameraDevice = null
                    callbacks.onCameraError("Camera error code $error")
                }
            }, bgHandler)
        }.onFailure { callbacks.onCameraError("Cannot open camera: ${it.message}") }
    }

    private fun createSession(info: RawCameraInfo, textureView: TextureView) {
        val device = cameraDevice ?: return
        val opening = generation
        val texture = textureView.surfaceTexture ?: return
        texture.setDefaultBufferSize(info.previewSize.width, info.previewSize.height)
        val previewSurface = Surface(texture)
        val rawSurface = rawImageReader?.surface ?: return
        val jpegSurface = jpegImageReader?.surface ?: return

        try {
            previewBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewSurface)
            }

            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(previewSurface, rawSurface, jpegSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (opening != generation) return
                        captureSession = session
                        applyPreviewSettings()
                        callbacks.onCameraReady(info)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        callbacks.onCameraError("Failed to configure RAW + JPEG capture session")
                    }
                },
                bgHandler
            )
        } catch (e: Exception) {
            callbacks.onCameraError("Session error: ${e.message}")
        }
    }

    fun updateParams(newParams: CaptureParams) {
        params = newParams
        applyPreviewSettings()
    }

    fun applyPreviewSettings() = onCamera { pushPreviewRequest() }

    private fun pushPreviewRequest() {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val info = activeInfo ?: return

        applyProcessingFlags(builder, info, isCapture = false)
        applyCaptureParams(builder, info)
        if (params.manualExposure) keepPreviewFluid(builder, info)
        try {
            session.setRepeatingRequest(builder.build(), previewCallback, bgHandler)
        } catch (_: Exception) {
        }
    }

    /** Long manual shutter speeds would freeze the viewfinder, so preview trades time for ISO. */
    private fun keepPreviewFluid(builder: CaptureRequest.Builder, info: RawCameraInfo) {
        val limit = 66_666_667L
        if (params.manualShutterNs <= limit) return
        val gain = params.manualShutterNs.toDouble() / limit
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, limit)
        builder.set(CaptureRequest.SENSOR_FRAME_DURATION, limit)
        builder.set(
            CaptureRequest.SENSOR_SENSITIVITY,
            (params.manualIso * gain).coerceAtMost(info.isoRange.upper.toDouble()).toInt()
                .coerceAtLeast(info.isoRange.lower)
        )
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
            val shutter = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
            val focus = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
            val afState = result.get(CaptureResult.CONTROL_AF_STATE) ?: CaptureResult.CONTROL_AF_STATE_INACTIVE

            if (!params.manualExposure) {
                lastAutoIso = iso
                lastAutoShutterNs = shutter
            }
            if (!params.manualFocus) {
                lastAutoFocusDist = focus
            }
            if (result.get(CaptureResult.CONTROL_AWB_MODE) == CaptureResult.CONTROL_AWB_MODE_AUTO) {
                result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let {
                    autoColorTransforms[session.device.id] = it
                }
            }

            if (awaitingFocus && result.frameNumber >= afTriggerFrame &&
                (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)
            ) {
                awaitingFocus = false
                callbacks.onFocusResult(afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)
            }

            val now = System.currentTimeMillis()
            if (now - lastTelemetryPostMs >= 120) {
                lastTelemetryPostMs = now
                callbacks.onTelemetry(LiveTelemetry(iso, shutter, focus, afState))
            }
        }
    }

    /**
     * Strictly disables ISP post-processing flags so RAW_SENSOR output stays untouched.
     * Note: STATISTICS_LENS_SHADING_MAP_MODE_ON does NOT alter RAW pixels — it only records
     * the optical vignetting gain map metadata in the DNG so Lightroom/Capture One can use it.
     */
    private fun applyProcessingFlags(
        builder: CaptureRequest.Builder,
        info: RawCameraInfo,
        isCapture: Boolean
    ) {
        val chars = info.characteristics
        fun supports(key: CameraCharacteristics.Key<IntArray>, value: Int): Boolean {
            return chars.get(key)?.contains(value) == true
        }

        // RAW-only shooting switches the ISP off. When a JPEG is wanted the ISP keeps its
        // defaults, otherwise the JPEG would come out noisy, soft and vignetted.
        if (!prefs.captureFormat.jpeg) {
            if (supports(
                    CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE_OFF
                )
            ) {
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
            }
            if (supports(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CaptureRequest.EDGE_MODE_OFF)) {
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            }
            if (supports(
                    CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES,
                    CaptureRequest.HOT_PIXEL_MODE_OFF
                )
            ) {
                builder.set(CaptureRequest.HOT_PIXEL_MODE, CaptureRequest.HOT_PIXEL_MODE_OFF)
            }
            if (supports(
                    CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF
                )
            ) {
                builder.set(
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF
                )
            }
            if (supports(
                    CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS,
                    CaptureRequest.CONTROL_EFFECT_MODE_OFF
                )
            ) {
                builder.set(CaptureRequest.CONTROL_EFFECT_MODE, CaptureRequest.CONTROL_EFFECT_MODE_OFF)
            }
            if (prefs.forceShadingOff &&
                supports(CameraCharacteristics.SHADING_AVAILABLE_MODES, CaptureRequest.SHADING_MODE_OFF)
            ) {
                builder.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_OFF)
            }
        }
        builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)

        if (isCapture && prefs.embedLensShadingMap &&
            supports(
                CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES,
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
            )
        ) {
            builder.set(
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
            )
        }

        // Hardware Optical Image Stabilization (purely mechanical lens stabilization, no pixel filtering)
        if (info.hasOis) {
            val oisMode = if (prefs.enableOis) {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            }
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, oisMode)
        }
    }

    private fun pickAutoAeFpsRange(info: RawCameraInfo): Range<Int>? {
        val ranges = info.characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null
        return AeFpsRange.pick(ranges.map { it.lower to it.upper })?.let { Range(it.first, it.second) }
    }

    private fun applyCaptureParams(builder: CaptureRequest.Builder, info: RawCameraInfo) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        if (params.manualExposure) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(
                CaptureRequest.SENSOR_SENSITIVITY,
                params.manualIso.coerceIn(info.isoRange.lower, info.isoRange.upper)
            )
            builder.set(
                CaptureRequest.SENSOR_EXPOSURE_TIME,
                params.manualShutterNs.coerceIn(info.shutterRangeNs.lower, info.shutterRangeNs.upper)
            )
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(params.manualShutterNs, 33_333_333L))
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            pickAutoAeFpsRange(info)?.let {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }
            val compRange = info.characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (compRange != null) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    params.evIndex.coerceIn(compRange.lower, compRange.upper)
                )
            }
        }

        if (params.manualFocus && info.minFocusDistance > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                params.focusDistance.coerceIn(0f, info.minFocusDistance)
            )
        } else {
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (halfPressed || tapHeld) CaptureRequest.CONTROL_AF_MODE_AUTO
                else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }
        builder.set(CaptureRequest.CONTROL_AE_LOCK, halfPressed && !params.manualExposure)
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)

        // Sets preview white balance and DNG AsShotNeutral metadata only (does not alter RAW Bayer pixels)
        applyWhiteBalance(builder, info)

        if (info.hasFlash) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (params.torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )
        }
    }

    fun supportsKelvin(info: RawCameraInfo): Boolean =
        info.characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING
        ) == true

    private fun applyWhiteBalance(builder: CaptureRequest.Builder, info: RawCameraInfo) {
        val manualCapable = supportsKelvin(info)
        val kelvin = params.wbKelvin
        if (kelvin != null && manualCapable) {
            val transform = autoColorTransforms[info.cameraId]
            val gains = kelvinGains(info, kelvin)
            if (transform != null && gains != null) {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, gains)
                builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, transform)
                return
            }
        }
        // The preview builder is reused, so hand colour correction back to the camera
        if (manualCapable) {
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
        }
        val awbModes = info.characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
        if (awbModes?.contains(params.wbPreset.mode) == true) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, params.wbPreset.mode)
        }
    }

    private fun kelvinGains(info: RawCameraInfo, kelvin: Int): RggbChannelVector? {
        val chars = info.characteristics
        fun matrix(t: ColorSpaceTransform) =
            DoubleArray(9) { t.getElement(it % 3, it / 3).toDouble() } // getElement(column, row)
        // XYZ to this particular sensor: factory calibration times the reference colour matrix
        fun toCamera(color: ColorSpaceTransform, calibration: ColorSpaceTransform?): DoubleArray {
            val cm = matrix(color)
            val cc = calibration?.let { matrix(it) } ?: return cm
            return DoubleArray(9) { i -> (0..2).sumOf { k -> cc[i / 3 * 3 + k] * cm[k * 3 + i % 3] } }
        }
        fun illuminantKelvin(code: Int) = when (code) {
            3, 17 -> 2856.0 // tungsten, standard light A
            2 -> 4150.0
            23 -> 5003.0 // D50
            1, 20 -> 5503.0 // daylight, D55
            22 -> 7504.0 // D75
            else -> 6504.0 // D65
        }
        val first = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) ?: return null
        var m = toCamera(first, chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1))
        val second = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)
        val illuminant1 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)
        val illuminant2 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)
        if (second != null && illuminant1 != null && illuminant2 != null) {
            m = WhiteBalance.interpolate(
                m, illuminantKelvin(illuminant1),
                toCamera(second, chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)),
                illuminantKelvin(illuminant2.toInt()), kelvin.toDouble()
            )
        }
        val (red, blue) = WhiteBalance.gains(m, kelvin.toDouble())
        return RggbChannelVector(red, 1f, 1f, blue)
    }

    /**
     * Pixel-style tap-to-focus & AE metering rectangle mapped onto the sensor active array.
     */
    fun triggerTapFocus(normX: Float, normY: Float) = onCamera { tapFocusOnCameraThread(normX, normY) }

    private fun tapFocusOnCameraThread(normX: Float, normY: Float) {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val info = activeInfo ?: return
        val activeArray = info.characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: return

        // Map portrait view coordinates (0..1) into sensor coordinates respecting orientation
        val sensorNormX: Float
        val sensorNormY: Float
        when (info.sensorOrientation) {
            90 -> {
                sensorNormX = normY
                sensorNormY = 1f - normX
            }
            270 -> {
                sensorNormX = 1f - normY
                sensorNormY = normX
            }
            180 -> {
                sensorNormX = 1f - normX
                sensorNormY = 1f - normY
            }
            else -> {
                sensorNormX = normX
                sensorNormY = normY
            }
        }

        val cx = (activeArray.left + sensorNormX * activeArray.width()).roundToInt()
        val cy = (activeArray.top + sensorNormY * activeArray.height()).roundToInt()
        val halfW = (activeArray.width() * 0.08f).roundToInt().coerceAtLeast(100)
        val halfH = (activeArray.height() * 0.08f).roundToInt().coerceAtLeast(100)
        val aeHalfW = (activeArray.width() * 0.18f).roundToInt().coerceAtLeast(220)
        val aeHalfH = (activeArray.height() * 0.18f).roundToInt().coerceAtLeast(220)

        val focusRect = Rect(
            (cx - halfW).coerceIn(activeArray.left, activeArray.right - 1),
            (cy - halfH).coerceIn(activeArray.top, activeArray.bottom - 1),
            (cx + halfW).coerceIn(activeArray.left + 1, activeArray.right),
            (cy + halfH).coerceIn(activeArray.top + 1, activeArray.bottom)
        )
        val aeRect = Rect(
            (cx - aeHalfW).coerceIn(activeArray.left, activeArray.right - 1),
            (cy - aeHalfH).coerceIn(activeArray.top, activeArray.bottom - 1),
            (cx + aeHalfW).coerceIn(activeArray.left + 1, activeArray.right),
            (cy + aeHalfH).coerceIn(activeArray.top + 1, activeArray.bottom)
        )
        val afMetering = arrayOf(MeteringRectangle(focusRect, MeteringRectangle.METERING_WEIGHT_MAX))
        val aeMetering = arrayOf(MeteringRectangle(aeRect, MeteringRectangle.METERING_WEIGHT_MAX))

        try {
            // Also in manual focus, so a metering tap never stays active indefinitely
            bgHandler?.removeCallbacks(releaseTapHold)
            bgHandler?.postDelayed(releaseTapHold, 5000L)
            if (!params.manualFocus && info.minFocusDistance > 0f) {
                tapHeld = true
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, afMetering)
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            }
            if (!params.manualExposure) {
                // Wider AE region lets exposure adapt smoothly without dark-spot stalling.
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeMetering)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            }
            session.capture(builder.build(), previewCallback, bgHandler)
            // Reset trigger immediately on the repeating request
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), previewCallback, bgHandler)
        } catch (_: Exception) {
        }
    }

    /**
     * Half-press of the Xperia shutter button: lock exposure, and focus too unless in manual focus.
     * Returns true when an autofocus scan was started and onFocusResult will follow.
     */
    fun halfPress(): Boolean {
        val info = activeInfo ?: return false
        if (captureSession == null) return false
        // Manual focus is kept: half-press then only locks exposure.
        val scan = !params.manualFocus && info.minFocusDistance > 0f
        onCamera { halfPressOnCameraThread(scan) }
        return scan
    }

    private fun halfPressOnCameraThread(scan: Boolean) {
        val session = captureSession ?: run {
            if (scan) callbacks.onFocusResult(false)
            return
        }
        val builder = previewBuilder ?: run {
            if (scan) callbacks.onFocusResult(false)
            return
        }
        val info = activeInfo ?: run {
            if (scan) callbacks.onFocusResult(false)
            return
        }
        halfPressed = true
        bgHandler?.removeCallbacks(releaseTapHold)
        // Configure builder directly once so AF_MODE_AUTO + AF_TRIGGER_START go out in the very
        // next frame with no redundant repeating request stalling the HAL queue.
        applyProcessingFlags(builder, info, isCapture = false)
        applyCaptureParams(builder, info)
        if (params.manualExposure) keepPreviewFluid(builder, info)
        if (!scan) {
            try {
                session.setRepeatingRequest(builder.build(), previewCallback, bgHandler)
            } catch (_: Exception) {
            }
            return
        }
        try {
            afTriggerFrame = Long.MAX_VALUE
            awaitingFocus = true
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    timestamp: Long,
                    frameNumber: Long
                ) {
                    afTriggerFrame = frameNumber
                }
            }, bgHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), previewCallback, bgHandler)
        } catch (_: Exception) {
            awaitingFocus = false
            callbacks.onFocusResult(false)
        }
    }

    fun releaseHalfPress() = onCamera { releaseOnCameraThread() }

    private fun releaseOnCameraThread() {
        if (!halfPressed) return
        halfPressed = false
        tapHeld = false
        awaitingFocus = false
        cancelFocus()
    }

    private fun cancelFocus() {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val info = activeInfo ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, null)
            applyProcessingFlags(builder, info, isCapture = false)
            applyCaptureParams(builder, info)
            if (params.manualExposure) keepPreviewFluid(builder, info)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            session.capture(builder.build(), previewCallback, bgHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), previewCallback, bgHandler)
        } catch (_: Exception) {
        }
    }

    fun getEvStep(info: RawCameraInfo): Float {
        return info.characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: (1f / 3f)
    }

    fun getEvRange(info: RawCameraInfo): Range<Int> {
        return info.characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-6, 6)
    }

    /**
     * Captures one frame, or an AEB bracket, in the selected format (RAW, JPEG or both).
     */
    fun capture() {
        if (captureSession == null) return
        val info = activeInfo ?: return
        if (isCapturing) return

        val format = prefs.captureFormat
        val offsets = prefs.aebMode.offsetsEv
        isCapturing = true
        totalFramesExpected.set(offsets.size)
        completedFramesCount.set(0)
        callbacks.onCaptureStarted(offsets.size)

        // Small DNG preview, grabbed once from the viewfinder and turned to sensor orientation
        val thumb: Bitmap? = if (format.raw && prefs.embedThumbnail) {
            try {
                viewfinderRef?.getBitmap(180, 240)?.let {
                    rotateThumbIfNeeded(it, (360 - info.sensorOrientation) % 360)
                }
            } catch (_: Exception) {
                null
            }
        } else null

        val orientationDeg = (info.sensorOrientation + deviceRotationDegrees) % 360
        onCamera { captureOnCameraThread(info, format, offsets, thumb, orientationDeg) }
    }

    private fun captureOnCameraThread(
        info: RawCameraInfo,
        format: CaptureFormat,
        offsets: FloatArray,
        thumb: Bitmap?,
        orientationDeg: Int
    ) {
        val device = cameraDevice
        val session = captureSession
        val rawSurface = rawImageReader?.surface
        val jpegSurface = jpegImageReader?.surface
        if (device == null || session == null || rawSurface == null || jpegSurface == null) {
            isCapturing = false
            callbacks.onCaptureFailed("Camera not ready")
            return
        }
        val baseIso = if (params.manualExposure) params.manualIso else lastAutoIso
        val baseShutter = if (params.manualExposure) params.manualShutterNs else lastAutoShutterNs
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

        try {
            var totalExposureNs = 0L
            val requests = offsets.map { evOffset ->
                val suffix = if (offsets.size > 1) {
                    String.format(Locale.US, "_EV%+.1f", evOffset)
                } else ""
                val shutter = if (offsets.size > 1) {
                    (baseShutter * 2.0.pow(evOffset.toDouble())).toLong()
                        .coerceIn(info.shutterRangeNs.lower, info.shutterRangeNs.upper)
                } else baseShutter
                totalExposureNs += shutter

                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    if (format.raw) addTarget(rawSurface)
                    if (format.jpeg) {
                        addTarget(jpegSurface)
                        set(CaptureRequest.JPEG_ORIENTATION, orientationDeg)
                        set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                    }
                    applyProcessingFlags(this, info, isCapture = true)
                    applyCaptureParams(this, info)
                    // Meter the photo where the viewfinder is metering (set by tapping)
                    previewBuilder?.get(CaptureRequest.CONTROL_AE_REGIONS)?.let {
                        set(CaptureRequest.CONTROL_AE_REGIONS, it)
                    }

                    // Bracketing shifts shutter time only, with ISO held constant
                    if (offsets.size > 1) {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_SENSITIVITY, baseIso.coerceIn(info.isoRange.lower, info.isoRange.upper))
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter)
                        set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(shutter, 33_333_333L))
                    }
                    setTag(
                        Shot(info, "PRC_${stamp}_${info.label}$suffix", orientationDeg, thumb, format.raw, format.jpeg)
                    )
                }.build()
            }

            val captureCb = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    timestamp: Long,
                    frameNumber: Long
                ) {
                    shotsByTime[timestamp] = request.tag as Shot
                    tryComplete(timestamp)
                }

                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                    (request.tag as Shot).result = result
                    val asked = request.get(CaptureRequest.SENSOR_EXPOSURE_TIME)
                    val got = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                    if (request.get(CaptureRequest.CONTROL_AE_MODE) == CaptureRequest.CONTROL_AE_MODE_OFF &&
                        asked != null && got != null && got < asked * 0.9
                    ) {
                        callbacks.onExposureClamped(asked, got)
                    }
                    lastShot = "asked ${asked ?: "auto"} ns, got $got ns, ISO ${result.get(CaptureResult.SENSOR_SENSITIVITY)}"
                    tryComplete(ts)
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    finishShot(request.tag as Shot)
                    callbacks.onCaptureFailed("Capture failed (reason ${failure.reason})")
                }
            }

            bgHandler?.postDelayed(captureWatchdog, totalExposureNs * 2 / 1_000_000L + 20_000L)
            if (requests.size == 1) {
                session.capture(requests.first(), captureCb, bgHandler)
            } else {
                session.captureBurst(requests, captureCb, bgHandler)
            }
        } catch (e: Exception) {
            bgHandler?.removeCallbacks(captureWatchdog)
            isCapturing = false
            callbacks.onCaptureFailed("Capture error: ${e.message}")
        }
    }

    private fun tryComplete(timestamp: Long) {
        val shot = shotsByTime[timestamp] ?: return
        val result = shot.result ?: return
        if (shot.wantRaw && !rawByTime.containsKey(timestamp)) return
        if (shot.wantJpeg && !jpegByTime.containsKey(timestamp)) return

        shotsByTime.remove(timestamp)
        val raw = rawByTime.remove(timestamp)
        val jpeg = jpegByTime.remove(timestamp)

        ioExecutor.execute {
            // The DNG is the original capture: save it first, and never let one file's failure skip the other.
            val failures = mutableListOf<String>()
            try {
                if (raw != null) {
                    try {
                        writeDng(raw, result, shot)
                    } catch (e: Throwable) {
                        failures += "DNG: ${e.message}"
                    }
                }
                if (jpeg != null) {
                    try {
                        writeJpeg(jpeg, shot)
                    } catch (e: Throwable) {
                        failures += "JPEG: ${e.message}"
                    }
                }
                // Reported after both writes, so a later "Saved" status cannot hide the error.
                if (failures.isNotEmpty()) {
                    callbacks.onCaptureFailed("Save failed. ${failures.joinToString("; ")}")
                }
            } finally {
                raw?.closeQuietly()
                jpeg?.closeQuietly()
                finishShot(shot)
            }
        }
    }

    @Synchronized
    private fun finishShot(shot: Shot) {
        if (shot.finished) return
        shot.finished = true
        val done = completedFramesCount.incrementAndGet()
        val total = totalFramesExpected.get().coerceAtLeast(1)
        callbacks.onCaptureProgress(done, total)
        if (done >= total) {
            bgHandler?.removeCallbacks(captureWatchdog)
            isCapturing = false
            callbacks.onCaptureFinished()
        }
    }

    private fun saveToMediaStore(fileName: String, mime: String, write: (java.io.OutputStream) -> Unit) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                if (mime == "image/jpeg") "${Environment.DIRECTORY_PICTURES}/Robcam"
                else "${Environment.DIRECTORY_DCIM}/Robcam"
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert returned null")
        try {
            resolver.openOutputStream(uri)?.use(write)
                ?: throw IllegalStateException("Unable to open output stream")
        } catch (e: Exception) {
            resolver.delete(uri, null, null) // never leave a half-written file behind
            throw e
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        callbacks.onShotSaved(uri, fileName)
    }

    private fun writeJpeg(image: Image, shot: Shot) {
        val buffer = image.planes[0].buffer
        var bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        try {
            // "Original" writes the camera's JPEG byte for byte, EXIF included
            if (prefs.lookId != Looks.ORIGINAL_ID) bytes = applyLook(bytes, shot.orientationDeg)
        } catch (e: Throwable) { // includes OutOfMemoryError: keep the unfiltered JPEG
            callbacks.onCaptureFailed("Look not applied: ${e.message}")
        }
        saveToMediaStore("${shot.baseName}.jpg", "image/jpeg") { it.write(bytes) }
    }

    private fun applyLook(jpeg: ByteArray, orientationDeg: Int): ByteArray {
        glRenderer.start()
        glRenderer.setLook(Looks.byId(prefs.lookId))
        val bokeh = prefs.apertureMode
        glRenderer.setApertureMode(bokeh)
        glRenderer.setLensPreset(LensPresets.byId(prefs.lensPresetId))
        glRenderer.setVirtualAperture(prefs.virtualAperture)
        if (bokeh && !glRenderer.hasDepth) callbacks.onCaptureFailed("No depth map yet, saved without bokeh")
        val source = File.createTempFile("src", ".jpg", context.cacheDir)
        val output = File.createTempFile("out", ".jpg", context.cacheDir)
        try {
            source.writeBytes(jpeg)
            val bitmap = BitmapFactory.decodeByteArray(
                jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inMutable = true }
            ) ?: return jpeg
            // The camera either rotates the pixels itself or leaves that to EXIF
            val exifDegrees = ExifInterface(source).rotationDegrees
            val depthTurns = ((orientationDeg - exifDegrees + 360) % 360) / 90
            val graded = glRenderer.processStillBitmap(bitmap, depthTurns)
            output.outputStream().use { graded.compress(Bitmap.CompressFormat.JPEG, 97, it) }
            if (graded !== bitmap) graded.recycle()
            bitmap.recycle()

            // Re-encoding drops EXIF, so carry the important tags over
            val from = ExifInterface(source)
            val to = ExifInterface(output)
            listOf(
                ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH
            ).forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
            to.saveAttributes()
            return output.readBytes()
        } finally {
            source.delete()
            output.delete()
        }
    }

    private fun writeDng(image: Image, result: TotalCaptureResult, shot: Shot) {
        saveToMediaStore("${shot.baseName}.dng", "image/x-adobe-dng") { out ->
            DngCreator(shot.info.characteristics, result).use { dng ->
                dng.setOrientation(exifOrientation(shot.orientationDeg))
                shot.thumb?.let {
                    try {
                        dng.setThumbnail(it)
                    } catch (_: Exception) {
                    }
                }
                dng.setDescription("Robcam RAW_SENSOR • ${shot.info.label} • ${shot.info.cfaName}")
                dng.writeImage(out, image)
            }
        }
    }

    private fun Image.closeQuietly() {
        try {
            close()
        } catch (_: Exception) {
        }
    }

    private fun discardPending() {
        rawByTime.values.forEach { it.closeQuietly() }
        jpegByTime.values.forEach { it.closeQuietly() }
        rawByTime.clear()
        jpegByTime.clear()
        shotsByTime.clear()
    }

    private fun rotateThumbIfNeeded(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }

    private fun exifOrientation(degrees: Int): Int = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    fun closeCamera() = onCamera { closeOnCameraThread() }

    private fun closeOnCameraThread() {
        generation++
        bgHandler?.removeCallbacks(captureWatchdog)
        bgHandler?.removeCallbacks(releaseTapHold)
        halfPressed = false
        tapHeld = false
        awaitingFocus = false
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
        discardPending()
        // A save in progress may still hold an Image, and closing its reader would invalidate it.
        // The save executor is single-threaded, so this close runs after every queued save.
        val readers = listOfNotNull(rawImageReader, jpegImageReader)
        readers.forEach { it.setOnImageAvailableListener(null, null) }
        rawImageReader = null
        jpegImageReader = null
        val closeReaders = Runnable { readers.forEach { runCatching { it.close() } } }
        try {
            ioExecutor.execute(closeReaders)
        } catch (_: RejectedExecutionException) {
            closeReaders.run()
        }
        isCapturing = false
    }
}
