package com.pureraw.cam

import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Isolated EGL / OpenGL ES 3.0 rendering pipeline for ROBIN Camera.
 * - Pass 1: 3D LUT (trilinear) + procedural film grain + radial vignette
 * - Pass 2: Depth-aware Circle of Confusion (CoC) bokeh + cat-eye vignetting
 *
 * RAW_SENSOR / DNG capture bypasses this entire renderer.
 */
class GlRenderer(private val context: Context) {

    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var offscreenSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // Programs & Geometry
    private var pass1ProgramId = 0
    private var pass2ProgramId = 0
    private var vaoId = 0
    private var vboId = 0

    // Textures & FBO
    private var inputTextureId = 0
    private var lutTextureId = 0
    private var fboId = 0
    private var pass1OutputTexId = 0
    private var depthTextureId = 0
    private var fboWidth = 0
    private var fboHeight = 0

    // Pass 1 uniforms
    private var p1InputTexLoc = -1
    private var p1Lut3DLoc = -1
    private var p1TexelSizeLoc = -1
    private var p1LutIntensityLoc = -1
    private var p1ClarityLoc = -1
    private var p1GrainLoc = -1
    private var p1VignetteLoc = -1
    private var p1TimeSeedLoc = -1
    private var p1IsMonoLoc = -1
    private var p1UseLinearLutLoc = -1
    private var p1FlipYLoc = -1

    // Pass 2 uniforms
    private var p2ColorTexLoc = -1
    private var p2DepthTexLoc = -1
    private var p2ResolutionLoc = -1
    private var p2FocusDepthLoc = -1
    private var p2ApertureNormLoc = -1
    private var p2MaxBlurRadiusLoc = -1
    private var p2CatEyeLoc = -1
    private var p2EnabledLoc = -1
    private var p2FlipYLoc = -1
    private var p2BlurScaleLoc = -1
    private var p2DepthTurnsLoc = -1

    // Pass 1 state
    @Volatile private var currentLook: LookProfile = Looks.ALL.first()
    @Volatile private var lutIntensity: Float = Looks.ALL.first().defaultIntensity
    @Volatile private var clarityStrength: Float = Looks.ALL.first().clarityStrength
    @Volatile private var grainStrength: Float = Looks.ALL.first().grainStrength
    @Volatile private var vignetteStrength: Float = Looks.ALL.first().vignetteStrength
    @Volatile private var useLinearLut: Boolean = Looks.ALL.first().useLinearLut
    private var frameCounter = 0f

    // Pass 2 state (Virtual Aperture)
    @Volatile private var apertureModeEnabled: Boolean = false
    @Volatile private var currentLens: LensPreset = LensPresets.ALL.first()
    @Volatile private var virtualAperture: Float = 1.4f
    @Volatile private var focusTargetX: Float = 0.5f
    @Volatile private var focusTargetY: Float = 0.5f

    private class Depth(val buffer: ByteBuffer, val width: Int, val height: Int)
    // Kept here so frames that arrive before the GL thread starts are not lost
    @Volatile private var latestDepth: Depth? = null

    val hasDepth: Boolean get() = latestDepth != null

    fun start(outputSurface: Surface? = null, width: Int = 1, height: Int = 1) {
        if (renderThread != null) return
        val thread = HandlerThread("GlRenderThread").apply { start() }
        renderThread = thread
        renderHandler = Handler(thread.looper)
        try {
            runOnGl {
                initEgl(outputSurface, width, height)
                initGlResources()
                uploadLookLut(currentLook)
                uploadDefaultDepthTexture()
            }
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    /** Runs [block] on the GL thread and rethrows its failure here, so a caller never hangs. */
    private fun <T> runOnGl(block: () -> T): T {
        val handler = checkNotNull(renderHandler) { "GlRenderer is not started" }
        val task = FutureTask(Callable { block() })
        check(handler.post(task)) { "GL thread has stopped" }
        return try {
            task.get(30, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    fun setLook(look: LookProfile, intensity: Float = look.defaultIntensity) {
        currentLook = look
        lutIntensity = intensity.coerceIn(0f, 1f)
        clarityStrength = look.clarityStrength
        grainStrength = look.grainStrength
        vignetteStrength = look.vignetteStrength
        useLinearLut = look.useLinearLut
        renderHandler?.post { uploadLookLut(look) }
    }

    fun setIntensity(intensity: Float) {
        lutIntensity = intensity.coerceIn(0f, 1f)
    }

    fun setApertureMode(enabled: Boolean) {
        apertureModeEnabled = enabled
    }

    fun setLensPreset(lens: LensPreset) {
        currentLens = lens
        virtualAperture = lens.defaultAperture.coerceAtLeast(lens.maxAperture)
    }

    fun setVirtualAperture(fStop: Float) {
        virtualAperture = fStop.coerceIn(currentLens.maxAperture, 16.0f)
    }

    fun setFocusTarget(nx: Float, ny: Float) {
        focusTargetX = nx.coerceIn(0f, 1f)
        focusTargetY = ny.coerceIn(0f, 1f)
    }

    /**
     * Called by DepthEstimatorHelper on completion. The newest buffer is uploaded
     * to uDepthTexture on the GL thread just before it is needed.
     */
    fun updateDepthTexture(depthBuffer: ByteBuffer, width: Int, height: Int) {
        latestDepth = Depth(depthBuffer, width, height)
    }

    /** Drops the depth map, for example after a lens switch. */
    fun clearDepth() {
        latestDepth = null
    }

    private fun uploadLatestDepth() {
        val depth = latestDepth ?: return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8,
            depth.width, depth.height, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, depth.buffer.duplicate()
        )
    }

    fun renderPreviewFrame(frame: Bitmap) {
        renderHandler?.post {
            if (windowSurface == EGL14.EGL_NO_SURFACE) return@post
            EGL14.eglMakeCurrent(eglDisplay, windowSurface, windowSurface, eglContext)
            drawPipeline(frame, outputFbo = 0, flipY = false, depthTurns = 0)
            EGL14.eglSwapBuffers(eglDisplay, windowSurface)
        }
    }

    /**
     * Synchronously processes a JPEG-bound Bitmap through Pass 1 + Pass 2 on the isolated
     * GL thread and returns it. A mutable [source] is overwritten in place to save one copy.
     * [depthTurns] is how far the JPEG pixels are rotated from sensor orientation.
     * RAW_SENSOR / DNG never enters this method.
     */
    fun processStillBitmap(source: Bitmap, depthTurns: Int = 0): Bitmap = runOnGl {
        check(EGL14.eglMakeCurrent(eglDisplay, offscreenSurface, offscreenSurface, eglContext)) {
            "eglMakeCurrent failed"
        }
        val width = source.width
        val height = source.height
        // Render into a framebuffer the size of the photo, not the size of the EGL surface
        val fbo = IntArray(1)
        val color = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glGenRenderbuffers(1, color, 0)
        try {
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, color[0])
            GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, width, height)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glFramebufferRenderbuffer(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, color[0]
            )
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "Framebuffer incomplete for ${width}x$height"
            }
            drawPipeline(source, outputFbo = fbo[0], flipY = true, depthTurns = depthTurns)

            val pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            val error = GLES30.glGetError()
            check(error == GLES30.GL_NO_ERROR) { "GL error 0x${Integer.toHexString(error)}" }
            pixels.rewind()
            val result = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) source
                else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            result.copyPixelsFromBuffer(pixels)
            result
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, fbo, 0)
            GLES30.glDeleteRenderbuffers(1, color, 0)
            releasePass1Target() // full-size photo buffers are too large to keep around
        }
    }

    private fun drawPipeline(bitmap: Bitmap, outputFbo: Int, flipY: Boolean, depthTurns: Int) {
        val w = bitmap.width
        val h = bitmap.height

        // Aperture mode off: Pass 1 goes straight to the output
        if (!apertureModeEnabled || latestDepth == null) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFbo)
            GLES30.glViewport(0, 0, w, h)
            drawPass1(bitmap, flipY)
            return
        }

        // --- PASS 1: Render 3D LUT + grain + vignette into intermediate FBO ---
        ensurePass1Fbo(w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glViewport(0, 0, w, h)
        // Always flipped here, so texture row 0 is the top of the picture
        drawPass1(bitmap, flipY = true)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pass1OutputTexId)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        // --- PASS 2: Render CoC Bokeh + cat-eye vignette to the output ---
        uploadLatestDepth()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFbo)
        GLES30.glViewport(0, 0, w, h)
        drawPass2(w, h, flipY, depthTurns)
    }

    private fun sampleFocusDepth(): Float {
        val depth = latestDepth ?: return 0.5f
        if (depth.width <= 0 || depth.height <= 0) return 0.5f
        val buf = depth.buffer.duplicate()
        val cx = (focusTargetX.coerceIn(0f, 1f) * (depth.width - 1)).toInt()
        val cy = (focusTargetY.coerceIn(0f, 1f) * (depth.height - 1)).toInt()
        // 3x3 average stabilizes focus depth against single-pixel sensor/model noise.
        var sum = 0
        var count = 0
        for (dy in -1..1) {
            val y = (cy + dy).coerceIn(0, depth.height - 1)
            for (dx in -1..1) {
                val x = (cx + dx).coerceIn(0, depth.width - 1)
                val idx = y * depth.width + x
                if (idx < buf.limit()) {
                    sum += buf.get(idx).toInt() and 0xFF
                    count += 1
                }
            }
        }
        return if (count > 0) (sum / count) / 255f else 0.5f
    }

    private fun drawPass1(bitmap: Bitmap, flipY: Boolean) {
        frameCounter += 1f
        GLES30.glUseProgram(pass1ProgramId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glUniform1i(p1InputTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(p1Lut3DLoc, 1)

        GLES30.glUniform2f(
            p1TexelSizeLoc,
            1f / bitmap.width.coerceAtLeast(1),
            1f / bitmap.height.coerceAtLeast(1)
        )
        GLES30.glUniform1f(p1LutIntensityLoc, lutIntensity)
        GLES30.glUniform1f(p1ClarityLoc, clarityStrength)
        GLES30.glUniform1f(p1GrainLoc, grainStrength)
        GLES30.glUniform1f(p1VignetteLoc, vignetteStrength)
        GLES30.glUniform1f(p1TimeSeedLoc, frameCounter)
        GLES30.glUniform1f(p1IsMonoLoc, if (currentLook.isMonochrome) 1f else 0f)
        GLES30.glUniform1f(p1UseLinearLutLoc, if (useLinearLut) 1f else 0f)
        GLES30.glUniform1f(p1FlipYLoc, if (flipY) 1f else 0f)

        GLES30.glBindVertexArray(vaoId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    private fun drawPass2(width: Int, height: Int, flipY: Boolean, depthTurns: Int) {
        GLES30.glUseProgram(pass2ProgramId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pass1OutputTexId)
        GLES30.glUniform1i(p2ColorTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTextureId)
        GLES30.glUniform1i(p2DepthTexLoc, 1)

        // Normalize aperture into 0.0 (f/1.2 wide open) .. 1.0 (f/5.6+ stopped down).
        val apertureNormalized = ((virtualAperture - 1.2f) / (5.6f - 1.2f)).coerceIn(0f, 1f)
        GLES30.glUniform2f(p2ResolutionLoc, width.coerceAtLeast(1).toFloat(), height.coerceAtLeast(1).toFloat())
        GLES30.glUniform1f(p2FocusDepthLoc, sampleFocusDepth())
        GLES30.glUniform1f(p2ApertureNormLoc, apertureNormalized)
        GLES30.glUniform1f(p2MaxBlurRadiusLoc, 18.0f)
        GLES30.glUniform1f(p2CatEyeLoc, currentLens.catEyeStrength)
        GLES30.glUniform1f(p2EnabledLoc, if (apertureModeEnabled) 1f else 0f)
        GLES30.glUniform1f(p2FlipYLoc, if (flipY) 1f else 0f)
        GLES30.glUniform1f(p2BlurScaleLoc, max(1f, max(width, height) / 1440f))
        GLES30.glUniform1i(p2DepthTurnsLoc, depthTurns)

        GLES30.glBindVertexArray(vaoId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    private fun ensurePass1Fbo(width: Int, height: Int) {
        if (fboId != 0 && fboWidth == width && fboHeight == height) return
        fboWidth = width
        fboHeight = height

        if (fboId == 0) {
            val fbos = IntArray(1)
            GLES30.glGenFramebuffers(1, fbos, 0)
            fboId = fbos[0]
        }
        if (pass1OutputTexId == 0) {
            val texs = IntArray(1)
            GLES30.glGenTextures(1, texs, 0)
            pass1OutputTexId = texs[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pass1OutputTexId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, pass1OutputTexId, 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun releasePass1Target() {
        if (fboId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
        if (pass1OutputTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(pass1OutputTexId), 0)
        fboId = 0
        pass1OutputTexId = 0
        fboWidth = 0
        fboHeight = 0
    }

    private fun uploadLookLut(look: LookProfile) {
        val size = Looks.LUT_SIZE
        val lutBuffer = Looks.buildProceduralLutBuffer(look, size)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8,
            size, size, size, 0,
            GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, lutBuffer
        )
    }

    private fun uploadDefaultDepthTexture() {
        val defaultDepth = ByteBuffer.allocateDirect(4).apply {
            put(byteArrayOf(128.toByte(), 128.toByte(), 128.toByte(), 128.toByte()))
            flip()
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8,
            2, 2, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, defaultDepth
        )
    }

    private fun initEgl(outputSurface: Surface?, width: Int, height: Int) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT or 0x0040, // ES3 bit
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
        check(numConfigs[0] > 0) { "No OpenGL ES 3.0 EGL config" }
        eglConfig = configs[0]

        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

        if (outputSurface != null) {
            windowSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, outputSurface, intArrayOf(EGL14.EGL_NONE), 0
            )
            EGL14.eglMakeCurrent(eglDisplay, windowSurface, windowSurface, eglContext)
        } else {
            ensureOffscreenSurface(width, height)
            EGL14.eglMakeCurrent(eglDisplay, offscreenSurface, offscreenSurface, eglContext)
        }
    }

    private fun ensureOffscreenSurface(width: Int, height: Int) {
        if (offscreenSurface != EGL14.EGL_NO_SURFACE) return
        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, width,
            EGL14.EGL_HEIGHT, height,
            EGL14.EGL_NONE
        )
        offscreenSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufferAttribs, 0)
    }

    private fun initGlResources() {
        val vertSrc = loadAssetText("shaders/quad.vert")
        val pass1FragSrc = loadAssetText("shaders/pass1_lut.frag")
        val pass2FragSrc = loadAssetText("shaders/pass2_bokeh.frag")

        val vertShader = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val p1FragShader = compileShader(GLES30.GL_FRAGMENT_SHADER, pass1FragSrc)
        val p2FragShader = compileShader(GLES30.GL_FRAGMENT_SHADER, pass2FragSrc)

        pass1ProgramId = linkProgram(vertShader, p1FragShader)
        pass2ProgramId = linkProgram(vertShader, p2FragShader)
        GLES30.glDeleteShader(vertShader)
        GLES30.glDeleteShader(p1FragShader)
        GLES30.glDeleteShader(p2FragShader)

        // Pass 1 uniform locations
        p1InputTexLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uInputTexture")
        p1Lut3DLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uLut3D")
        p1TexelSizeLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uTexelSize")
        p1LutIntensityLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uLutIntensity")
        p1ClarityLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uClarityStrength")
        p1GrainLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uGrainStrength")
        p1VignetteLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uVignetteAmount")
        p1TimeSeedLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uTimeSeed")
        p1IsMonoLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uIsMonochrome")
        p1UseLinearLutLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uUseLinearLut")
        p1FlipYLoc = GLES30.glGetUniformLocation(pass1ProgramId, "uFlipY")

        // Pass 2 uniform locations
        p2ColorTexLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uColorTexture")
        p2DepthTexLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uDepthTexture")
        p2ResolutionLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uResolution")
        p2FocusDepthLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uFocusDepth")
        p2ApertureNormLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uApertureNormalized")
        p2MaxBlurRadiusLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uMaxBlurRadius")
        p2CatEyeLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uCatEyeVignette")
        p2EnabledLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uApertureModeEnabled")
        p2FlipYLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uFlipY")
        p2BlurScaleLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uBlurScale")
        p2DepthTurnsLoc = GLES30.glGetUniformLocation(pass2ProgramId, "uDepthTurns")

        val quadVertices = floatArrayOf(
            // X, Y,     U, V
            -1f, -1f,    0f, 1f,
             1f, -1f,    1f, 1f,
            -1f,  1f,    0f, 0f,
             1f,  1f,    1f, 0f
        )
        val vboBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadVertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(quadVertices)
        vboBuffer.position(0)

        val vao = IntArray(1)
        val vbo = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        vaoId = vao[0]
        vboId = vbo[0]

        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quadVertices.size * 4, vboBuffer, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glBindVertexArray(0)

        val textures = IntArray(3)
        GLES30.glGenTextures(3, textures, 0)
        inputTextureId = textures[0]
        lutTextureId = textures[1]
        depthTextureId = textures[2]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun linkProgram(vertex: Int, fragment: Int): Int {
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertex)
        GLES30.glAttachShader(program, fragment)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Shader link failed: ${GLES30.glGetProgramInfoLog(program)}" }
        return program
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun loadAssetText(path: String): String =
        context.assets.open(path).bufferedReader().use { it.readText() }

    fun release() {
        if (renderThread == null) return
        runOnGl {
            if (pass1ProgramId != 0) GLES30.glDeleteProgram(pass1ProgramId)
            if (pass2ProgramId != 0) GLES30.glDeleteProgram(pass2ProgramId)
            if (inputTextureId != 0) GLES30.glDeleteTextures(3, intArrayOf(inputTextureId, lutTextureId, depthTextureId), 0)
            if (pass1OutputTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(pass1OutputTexId), 0)
            if (fboId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            if (vboId != 0) GLES30.glDeleteBuffers(1, intArrayOf(vboId), 0)
            if (vaoId != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
            if (windowSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, windowSurface)
            if (offscreenSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, offscreenSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(eglDisplay)
            windowSurface = EGL14.EGL_NO_SURFACE
            offscreenSurface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
            eglDisplay = EGL14.EGL_NO_DISPLAY
            pass1ProgramId = 0
            pass2ProgramId = 0
            inputTextureId = 0
            fboId = 0
            pass1OutputTexId = 0
            vboId = 0
            vaoId = 0
        }
        renderThread?.quitSafely()
        renderThread = null
        renderHandler = null
    }
}
