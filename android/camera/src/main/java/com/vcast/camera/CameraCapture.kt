package com.vcast.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.MeteringRectangle
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import com.vcast.sender.media.CaptureTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends a camera (Camera2) to the encoder: frames arrive in a [SurfaceTexture] (OES texture)
 * and are drawn with OpenGL ES 2 into the encoder's input surface (an EGL_RECORDABLE_ANDROID
 * window surface, stamped with eglPresentationTimeANDROID) and, while the app shows it, into
 * a preview surface ([setPreviewSurface]).
 *
 * [CameraSettings] (zoom, torch, focus, exposure, white balance, stabilization, mirroring)
 * are applied when the camera starts and live through [updateSettings] (a new repeating
 * request); the frame rate only on the next start.
 *
 * The picture is kept upright for the way the device is held ([OrientationEventListener],
 * which keeps working with the screen off), so a portrait phone sends portrait video and a
 * landscape phone landscape video; a change is reported through [Listener.onSourceSizeChanged]
 * (the encoder then recreates itself at the new size). The front camera is not mirrored, so
 * viewers see true text.
 *
 * Threads: one handler thread ("vcast-camera") owns EGL, GL and the camera callbacks. Calls
 * from other threads ([attach], [detach], [setPreviewSurface], [release]) run on it and wait
 * for it, so when they return the previous surface is no longer used.
 */
class CameraCapture(
    context: Context,
    front: Boolean,
    /** Resolution: long side of the sent picture (1280 or 1920). */
    val maxLongSide: Int,
    initialSettings: CameraSettings,
    private val listener: Listener,
) : CaptureTarget {
    interface Listener {
        /** The upright picture changed size (rotation, other camera). Any thread. */
        fun onSourceSizeChanged(width: Int, height: Int)

        /** The camera failed or was taken away; the session should end. Any thread. */
        fun onCameraError(message: String)

        /** Now sending the front ([front] true) or back camera. Any thread. */
        fun onCameraChanged(front: Boolean)

        /** New settings were applied ([updateSettings]); e.g. the bitrate may have changed. */
        fun onSettingsChanged(settings: CameraSettings)
    }

    private class CameraChoice(
        val id: String,
        val front: Boolean,
        val width: Int,
        val height: Int,
        val sensorOrientation: Int,
        val fpsRange: Range<Int>?,
        val fps: Int,
        val caps: CameraCaps,
    )

    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val released = AtomicBoolean(false)
    private val thread = HandlerThread("vcast-camera")
    private lateinit var handler: Handler

    @Volatile private var wantFront = front
    @Volatile private var choice: CameraChoice? = null
    @Volatile private var deviceRotation = 0
    @Volatile private var settings = initialSettings
    private var orientationListener: OrientationEventListener? = null

    // --- camera thread state ---
    private var generation = 0
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var cameraSurface: Surface? = null
    private var focusRegion: MeteringRectangle? = null
    /** Last white-balance gains / colour transform the camera chose in auto white balance. */
    private var autoGains: FloatArray? = null
    private var autoTransform: ColorSpaceTransform? = null
    private val resultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (result.get(CaptureResult.CONTROL_AWB_MODE) != CameraMetadata.CONTROL_AWB_MODE_AUTO) return
            result.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let {
                autoGains = floatArrayOf(it.red, it.greenEven, it.greenOdd, it.blue)
            }
            result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { autoTransform = it }
        }
    }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderWidth = 0
    private var encoderHeight = 0
    private var lastEncoderPtsNs = Long.MIN_VALUE
    private var previewWindow: Surface? = null
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var textureId = 0
    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uSt = 0
    private val stMatrix = FloatArray(16)
    private var haveFrame = false
    private val quad: FloatBuffer = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texBuf: FloatBuffer = floatBuffer(FloatArray(8))

    /**
     * Picks the camera, sets up EGL and opens the camera. Returns the initial upright picture
     * size (width, height). Throws if there is no camera or OpenGL cannot be set up; later
     * failures go to [Listener.onCameraError]. Call once, before handing this to the encoder.
     * The caller must hold the CAMERA permission.
     */
    fun start(): Pair<Int, Int> {
        if (appContext.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Camera permission was not granted")
        }
        val c = chooseCamera(wantFront) ?: throw IllegalStateException("No camera found")
        choice = c
        wantFront = c.front
        deviceRotation = 0
        thread.start()
        handler = Handler(thread.looper)
        var error: Exception? = null
        val ok = runOnCamera {
            try {
                setUpGl()
            } catch (e: Exception) {
                error = e
            }
        }
        if (!ok || error != null) {
            release()
            throw IllegalStateException("OpenGL setup failed: ${error?.message ?: "timeout"}", error)
        }
        // Orientation sensor callbacks arrive on the main thread.
        orientationListener = object : OrientationEventListener(appContext) {
            override fun onOrientationChanged(orientation: Int) {
                onDeviceOrientation(orientation)
            }
        }.also {
            if (it.canDetectOrientation()) it.enable()
        }
        handler.post { openCamera(c) }
        listener.onCameraChanged(c.front)
        return currentSize(c)
    }

    /** Switches between the front and back camera (no-op with only one). Any thread. */
    fun switchCamera() {
        if (released.get() || !::handler.isInitialized) return
        handler.post {
            if (released.get()) return@post
            val target = chooseCamera(!wantFront)
            if (target == null || target.front == choice?.front) {
                Log.i(TAG, "no other camera to switch to")
                return@post
            }
            closeCamera()
            choice = target
            wantFront = target.front
            focusRegion = null
            openCamera(target)
            listener.onCameraChanged(target.front)
            val (w, h) = currentSize(target)
            listener.onSourceSizeChanged(w, h)
        }
    }

    /** Current upright picture size, or null before [start]. */
    fun currentSize(): Pair<Int, Int>? = choice?.let { currentSize(it) }

    /** Frame rate the camera was started with (30, or 60 when asked for and supported). */
    val fps: Int get() = choice?.fps ?: FPS

    /** Applies new settings live where the camera allows it (not the frame rate). Any thread. */
    fun updateSettings(newSettings: CameraSettings) {
        if (released.get() || !::handler.isInitialized) return
        handler.post {
            if (released.get()) return@post
            val old = settings
            val c = choice
            val oldSize = c?.let { currentSize(it) }
            settings = newSettings
            if (old.focus != newSettings.focus) focusRegion = null
            val lockNow = newSettings.focus == CameraSettings.FOCUS_LOCKED && old.focus != CameraSettings.FOCUS_LOCKED
            val renderOnly = old.copy(
                mirrorFront = newSettings.mirrorFront,
                bitrateMbps = newSettings.bitrateMbps,
                fps = newSettings.fps,
                orientation = newSettings.orientation,
                grid = newSettings.grid,
            ) == newSettings
            if (!renderOnly) applyRequest(trigger = lockNow)
            listener.onSettingsChanged(newSettings)
            // Orientation lock changed: the encoder restarts at the new size (config + keyframe).
            if (c != null) {
                val newSize = currentSize(c)
                if (newSize != oldSize) listener.onSourceSizeChanged(newSize.first, newSize.second)
            }
        }
    }

    /**
     * Tap-to-focus at ([x], [y], 0..1 of the preview surface, y downwards). Only in the
     * [CameraSettings.FOCUS_TAP] mode, on cameras with AF regions. Any thread.
     */
    fun focusAt(x: Float, y: Float) {
        if (released.get() || !::handler.isInitialized) return
        handler.post {
            val c = choice ?: return@post
            if (released.get() || settings.focus != CameraSettings.FOCUS_TAP || !c.caps.tapFocus) return@post
            val win = previewSurface
            if (win == EGL14.EGL_NO_SURFACE) return@post
            val size = IntArray(2)
            EGL14.eglQuerySurface(eglDisplay, win, EGL14.EGL_WIDTH, size, 0)
            EGL14.eglQuerySurface(eglDisplay, win, EGL14.EGL_HEIGHT, size, 1)
            val rot = rotationOf(c)
            val (pw, ph) = CameraGeometry.uprightSize(c.width, c.height, c.sensorOrientation, rot)
            val r = CameraGeometry.fitRect(
                if (encoderWidth > 0) encoderWidth else pw,
                if (encoderHeight > 0) encoderHeight else ph,
                size[0],
                size[1],
            )
            if (r[2] <= 0 || r[3] <= 0) return@post
            val u = (x * size[0] - r[0]) / r[2].toDouble()
            val v = (y * size[1] - r[1]) / r[3].toDouble()
            if (u !in 0.0..1.0 || v !in 0.0..1.0) return@post // tapped the black bars
            val (nx, ny) = CameraGeometry.pictureToSensor(u, v, rot, c.front && !settings.mirrorFront, c.front, c.sensorOrientation)
            val cropZoom = if (c.caps.zoomRatio) 1f else clampZoom(c, settings.zoom)
            val m = CameraGeometry.meteringRect(nx, ny, c.caps.activeWidth, c.caps.activeHeight, cropZoom, c.width, c.height)
            focusRegion = MeteringRectangle(Rect(m[0], m[1], m[2], m[3]), MeteringRectangle.METERING_WEIGHT_MAX - 1)
            applyRequest(trigger = true)
        }
    }

    /**
     * Draws a preview into [surface] as well (null stops). Waits until the camera thread has
     * switched, so after `setPreviewSurface(null)` returns the old surface can be destroyed.
     */
    fun setPreviewSurface(surface: Surface?) {
        runOnCamera {
            if (surface === previewWindow) return@runOnCamera
            destroyPreviewSurface()
            if (released.get() || eglDisplay == EGL14.EGL_NO_DISPLAY) return@runOnCamera
            if (surface != null && surface.isValid) {
                previewSurface = createWindowSurface(surface)
                if (previewSurface != EGL14.EGL_NO_SURFACE) {
                    previewWindow = surface
                    if (makeCurrent(previewSurface)) EGL14.eglSwapInterval(eglDisplay, 0)
                    if (haveFrame) drawPreview()
                }
            }
        }
    }

    // --- CaptureTarget (encoder thread) ---

    override fun attach(surface: Surface, width: Int, height: Int) {
        if (released.get()) return
        runOnCamera {
            destroyEncoderSurface()
            encoderSurface = createWindowSurface(surface)
            encoderWidth = width
            encoderHeight = height
            // Give the new encoder a picture right away (the camera may be between frames).
            if (encoderSurface != EGL14.EGL_NO_SURFACE && haveFrame) drawEncoder(System.nanoTime())
        }
    }

    override fun detach() {
        if (released.get()) return
        runOnCamera { destroyEncoderSurface() }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        orientationListener?.disable()
        orientationListener = null
        if (!thread.isAlive) return
        runOnCamera {
            closeCamera()
            tearDownGl()
        }
        thread.quitSafely()
        if (Looper.myLooper() != thread.looper) {
            try {
                thread.join(1000)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    // --- orientation ---

    private fun onDeviceOrientation(orientation: Int) {
        val r = CameraGeometry.quantizeOrientation(orientation, deviceRotation)
        if (r == deviceRotation) return
        val c = choice
        val oldSize = c?.let { currentSize(it) }
        deviceRotation = r
        if (c == null) return
        val size = currentSize(c)
        // In a locked orientation the sent picture does not change.
        if (size != oldSize) listener.onSourceSizeChanged(size.first, size.second)
    }

    /** Rotation of the sent picture for camera [c]: held rotation (auto) or the orientation lock. */
    private fun rotationOf(c: CameraChoice): Int {
        val natural = CameraGeometry.uprightSize(c.width, c.height, c.sensorOrientation, 0)
        return CameraGeometry.effectiveRotation(settings.orientation, deviceRotation, natural.second > natural.first)
    }

    private fun currentSize(c: CameraChoice): Pair<Int, Int> =
        CameraGeometry.uprightSize(c.width, c.height, c.sensorOrientation, rotationOf(c))

    // --- camera selection / lifecycle (camera thread, except chooseCamera) ---

    private fun chooseCamera(front: Boolean): CameraChoice? {
        val (id, ch) = pickCamera(cameraManager, front) ?: return null
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val all = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val caps = capsOf(ch, maxLongSide)
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
        val wantFps = if (settings.fps >= 60 && caps.fps60) 60 else FPS
        val fast = sizesForFps(map, all, wantFps).ifEmpty { if (wantFps > FPS) emptyList() else all }
        var fps = wantFps
        var sizes = fast
        if (sizes.isEmpty()) { // no size can do 60: fall back to 30
            fps = FPS
            sizes = sizesForFps(map, all, FPS).ifEmpty { all }
        }
        val size = CameraGeometry.chooseCameraSize(sizes.map { it.width to it.height }, maxLongSide) ?: return null
        val range = CameraGeometry.chooseFpsRange(ranges.map { it.lower to it.upper }, fps)
            ?.let { best -> ranges.firstOrNull { it.lower == best.first && it.upper == best.second } }
        if (range == null || range.upper < fps) fps = FPS
        val sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        Log.i(TAG, "camera $id front=${caps.front} ${size.first}x${size.second} sensor=$sensor fps=$fps range=$range")
        return CameraChoice(id, caps.front, size.first, size.second, sensor, range, fps, caps)
    }

    @SuppressLint("MissingPermission") // checked in start(); a revoked permission ends in onError
    private fun openCamera(c: CameraChoice) {
        if (released.get()) return
        val gen = ++generation
        val st = texture ?: return
        st.setDefaultBufferSize(c.width, c.height)
        try {
            cameraManager.openCamera(c.id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (gen != generation || released.get()) {
                        device.close()
                        return
                    }
                    camera = device
                    createSession(device, c, gen)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (gen != generation) return
                    camera = null
                    session = null
                    fail("The camera was disconnected (another app may be using it)")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (gen != generation) return
                    camera = null
                    session = null
                    fail(describeError(error))
                }
            }, handler)
        } catch (e: Exception) {
            // CameraAccessException (disabled, in use), SecurityException, IllegalArgumentException
            Log.e(TAG, "openCamera", e)
            fail("Could not open the camera: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun createSession(device: CameraDevice, c: CameraChoice, gen: Int) {
        val st = texture ?: return
        cameraSurface?.release()
        val out = Surface(st)
        cameraSurface = out
        try {
            @Suppress("DEPRECATION") // the list form is the one available on every supported API level
            device.createCaptureSession(listOf(out), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (gen != generation || released.get()) {
                        s.close()
                        return
                    }
                    session = s
                    val error = applyRequest(trigger = settings.focus == CameraSettings.FOCUS_LOCKED)
                    if (error != null && gen == generation) fail("Could not start the camera: $error")
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    s.close()
                    if (gen == generation) fail("The camera could not be configured")
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession", e)
            fail("Could not start the camera: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Sends the repeating request for the current camera and settings; with [trigger], also
     * starts an autofocus scan (tap-to-focus, focus lock). Returns an error text or null.
     */
    private fun applyRequest(trigger: Boolean = false): String? {
        val s = session ?: return null
        val device = camera ?: return null
        val out = cameraSurface ?: return null
        val c = choice ?: return null
        return try {
            val b = buildRequest(device, out, c, settings)
            s.setRepeatingRequest(b.build(), resultCallback, handler)
            if (trigger && c.caps.autoFocus) {
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), null, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                s.capture(b.build(), null, handler)
            }
            null
        } catch (e: Exception) {
            // CameraAccessException / IllegalStateException: closed underneath us;
            // IllegalArgumentException: a value the camera rejects
            Log.e(TAG, "setRepeatingRequest", e)
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun clampZoom(c: CameraChoice, zoom: Float): Float = zoom.coerceIn(c.caps.zoomMin, c.caps.zoomMax)

    private fun buildRequest(device: CameraDevice, out: Surface, c: CameraChoice, st: CameraSettings): CaptureRequest.Builder {
        val caps = c.caps
        return device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(out)
            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            c.fpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            // Zoom
            val zoom = clampZoom(c, st.zoom)
            if (caps.zoomRatio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            } else if (caps.zoom && zoom > 1f && caps.activeWidth > 0) {
                val r = CameraGeometry.cropRegion(caps.activeWidth, caps.activeHeight, zoom)
                set(CaptureRequest.SCALER_CROP_REGION, Rect(r[0], r[1], r[2], r[3]))
            }
            // Exposure: auto (with compensation), or manual ISO + exposure time. The torch needs
            // plain auto-exposure (no auto flash) or manual exposure.
            if (st.iso > 0 && caps.manualSensor) {
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_SENSITIVITY, st.iso.coerceIn(caps.isoMin, caps.isoMax))
                val maxNs = CameraGeometry.maxExposureNs(c.fps, caps.exposureTimeMaxNs)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, st.exposureTimeNs.coerceIn(caps.exposureTimeMinNs, maxOf(caps.exposureTimeMinNs, maxNs)))
                set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / c.fps)
            } else {
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                if (caps.exposure) {
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, st.exposure.coerceIn(caps.exposureMin, caps.exposureMax))
                }
            }
            if (caps.flash) {
                set(
                    CaptureRequest.FLASH_MODE,
                    if (st.torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF,
                )
            }
            // White balance
            val wb = if (st.whiteBalance in caps.whiteBalances) st.whiteBalance else CameraSettings.WB_AUTO
            if (wb == CameraSettings.WB_MANUAL) {
                // Colour temperature: gains relative to what auto white balance last chose
                // (taken as ~5500 K light), with its colour transform.
                val base = autoGains
                val g = if (base != null) {
                    CameraGeometry.kelvinToGains(st.kelvin, base, 5500)
                } else {
                    CameraGeometry.kelvinToGains(st.kelvin)
                }
                set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(g[0], g[1], g[2], g[3]))
                set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, autoTransform ?: IDENTITY_TRANSFORM)
            } else {
                set(CaptureRequest.CONTROL_AWB_MODE, awbMode(wb))
            }
            // Stabilization: optical when available, else electronic (not both: they can interfere)
            if (caps.opticalStabilization) {
                set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    if (st.stabilization) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                    else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF,
                )
            }
            if (caps.videoStabilization) {
                set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    if (st.stabilization && !caps.opticalStabilization) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
                )
            }
            // Focus
            if (caps.autoFocus) {
                val continuous = if (caps.continuousVideoFocus) {
                    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                } else {
                    CameraMetadata.CONTROL_AF_MODE_AUTO
                }
                val region = focusRegion
                when {
                    st.focus == CameraSettings.FOCUS_LOCKED -> set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                    st.focus == CameraSettings.FOCUS_TAP && region != null && caps.tapFocus -> {
                        set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                    }
                    else -> set(CaptureRequest.CONTROL_AF_MODE, continuous)
                }
                set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            }
        }
    }

    private fun awbMode(key: String): Int = when (key) {
        CameraSettings.WB_DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
        CameraSettings.WB_CLOUDY -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
        CameraSettings.WB_INCANDESCENT -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
        CameraSettings.WB_FLUORESCENT -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
        else -> CameraMetadata.CONTROL_AWB_MODE_AUTO
    }

    private fun closeCamera() {
        generation++ // ignore callbacks of the camera being closed
        try {
            session?.close()
        } catch (e: Exception) {
            Log.w(TAG, "session close", e)
        }
        session = null
        try {
            camera?.close()
        } catch (e: Exception) {
            Log.w(TAG, "camera close", e)
        }
        camera = null
        // CameraDevice.close() returns once the camera stopped using its outputs.
        cameraSurface?.release()
        cameraSurface = null
    }

    private fun fail(message: String) {
        if (released.get()) return
        Log.e(TAG, message)
        closeCamera()
        listener.onCameraError(message)
    }

    private fun describeError(error: Int): String = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE,
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE,
        -> "The camera is in use by another app"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "The camera is disabled on this device"
        else -> "Camera error ($error)"
    }

    // --- EGL / GL (camera thread) ---

    private fun setUpGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) throw IllegalStateException("no EGL display")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) throw IllegalStateException("eglInitialize failed")
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) || num[0] < 1) {
            throw IllegalStateException("no recordable EGL config")
        }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay,
            eglConfig,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0,
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw IllegalStateException("eglCreateContext failed")
        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0,
        )
        if (pbuffer == EGL14.EGL_NO_SURFACE) throw IllegalStateException("eglCreatePbufferSurface failed")
        if (!makeCurrent(pbuffer)) throw IllegalStateException("eglMakeCurrent failed")

        program = buildProgram()
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uSt = GLES20.glGetUniformLocation(program, "uSt")

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        textureId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(textureId)
        st.setOnFrameAvailableListener({ onFrame() }, handler)
        texture = st
        // Picks up a preview surface the app already shows.
        CameraLink.register(this)?.let { s ->
            if (s.isValid) {
                previewSurface = createWindowSurface(s)
                if (previewSurface != EGL14.EGL_NO_SURFACE) {
                    previewWindow = s
                    if (makeCurrent(previewSurface)) EGL14.eglSwapInterval(eglDisplay, 0)
                }
            }
        }
        makeCurrent(pbuffer)
    }

    private fun tearDownGl() {
        CameraLink.unregister(this)
        destroyEncoderSurface()
        destroyPreviewSurface()
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (makeCurrent(pbuffer)) {
                if (program != 0) GLES20.glDeleteProgram(program)
                if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
            program = 0
            textureId = 0
            texture?.setOnFrameAvailableListener(null)
            texture?.release()
            texture = null
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbuffer)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            // No eglTerminate: the display connection is shared with the rest of the process.
        }
        pbuffer = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        haveFrame = false
    }

    private fun createWindowSurface(surface: Surface): EGLSurface {
        val s = try {
            EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
        } catch (e: Exception) {
            Log.w(TAG, "eglCreateWindowSurface", e)
            EGL14.EGL_NO_SURFACE
        }
        if (s == null || s == EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return EGL14.EGL_NO_SURFACE
        }
        return s
    }

    private fun destroyEncoderSurface() {
        if (encoderSurface == EGL14.EGL_NO_SURFACE) return
        destroySurface(encoderSurface)
        encoderSurface = EGL14.EGL_NO_SURFACE
        encoderWidth = 0 // the preview goes back to the camera picture's own aspect
        encoderHeight = 0
        lastEncoderPtsNs = Long.MIN_VALUE
    }

    private fun destroyPreviewSurface() {
        previewWindow = null
        if (previewSurface == EGL14.EGL_NO_SURFACE) return
        destroySurface(previewSurface)
        previewSurface = EGL14.EGL_NO_SURFACE
    }

    /** Destroys [s] after making sure it is not current, so the window is let go right away. */
    private fun destroySurface(s: EGLSurface) {
        if (EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) == s) makeCurrent(pbuffer)
        EGL14.eglDestroySurface(eglDisplay, s)
    }

    private fun makeCurrent(s: EGLSurface): Boolean =
        s != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(eglDisplay, s, s, eglContext)

    private fun onFrame() {
        val st = texture ?: return
        if (released.get()) return
        if (!makeCurrent(pbuffer)) return
        try {
            st.updateTexImage()
        } catch (e: Exception) {
            Log.w(TAG, "updateTexImage", e)
            return
        }
        st.getTransformMatrix(stMatrix)
        haveFrame = true
        // Camera timestamps normally use the monotonic clock (like the audio); use them when
        // they are close to it, else stamp with the arrival time.
        val now = System.nanoTime()
        val ts = st.timestamp
        val pts = if (ts > 0 && kotlin.math.abs(now - ts) < 500_000_000L) ts else now
        drawEncoder(pts)
        drawPreview()
    }

    private fun drawEncoder(ptsNs: Long) {
        val s = encoderSurface
        if (s == EGL14.EGL_NO_SURFACE || !makeCurrent(s)) return
        val c = choice ?: return
        val rot = rotationOf(c)
        draw(0, 0, encoderWidth, encoderHeight, c, rot)
        var pts = ptsNs
        if (pts <= lastEncoderPtsNs) pts = lastEncoderPtsNs + 1_000
        lastEncoderPtsNs = pts
        EGLExt.eglPresentationTimeANDROID(eglDisplay, s, pts)
        if (!EGL14.eglSwapBuffers(eglDisplay, s)) {
            Log.w(TAG, "encoder eglSwapBuffers failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }
    }

    private fun drawPreview() {
        val s = previewSurface
        if (s == EGL14.EGL_NO_SURFACE || !makeCurrent(s)) return
        val c = choice ?: return
        val rot = rotationOf(c)
        val (pw, ph) = CameraGeometry.uprightSize(c.width, c.height, c.sensorOrientation, rot)
        val size = IntArray(2)
        EGL14.eglQuerySurface(eglDisplay, s, EGL14.EGL_WIDTH, size, 0)
        EGL14.eglQuerySurface(eglDisplay, s, EGL14.EGL_HEIGHT, size, 1)
        if (size[0] <= 0 || size[1] <= 0) return
        GLES20.glViewport(0, 0, size[0], size[1])
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        // Letterbox to the encoded aspect, so the preview shows exactly what is sent.
        val aw = if (encoderWidth > 0) encoderWidth else pw
        val ah = if (encoderHeight > 0) encoderHeight else ph
        val r = CameraGeometry.fitRect(aw, ah, size[0], size[1])
        draw(r[0], r[1], r[2], r[3], c, rot)
        if (!EGL14.eglSwapBuffers(eglDisplay, s)) {
            val err = EGL14.eglGetError()
            Log.w(TAG, "preview eglSwapBuffers failed: 0x${Integer.toHexString(err)}")
            if (err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_BAD_NATIVE_WINDOW) destroyPreviewSurface()
        }
    }

    /** Draws the current frame of camera [c], upright for [rot], filling the given viewport. */
    private fun draw(x: Int, y: Int, w: Int, h: Int, c: CameraChoice, rot: Int) {
        if (w <= 0 || h <= 0) return
        GLES20.glViewport(x, y, w, h)
        val (pw, ph) = CameraGeometry.uprightSize(c.width, c.height, c.sensorOrientation, rot)
        val tc = CameraGeometry.texCoords(rot, c.front && !settings.mirrorFront, pw, ph, w, h)
        texBuf.position(0)
        texBuf.put(tc)
        texBuf.position(0)
        quad.position(0)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniformMatrix4fv(uSt, 1, false, stMatrix, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
    }

    private fun buildProgram(): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(p)
            GLES20.glDeleteProgram(p)
            throw IllegalStateException("GL link failed: $log")
        }
        return p
    }

    private fun compile(type: Int, source: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, source)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(s)
            GLES20.glDeleteShader(s)
            throw IllegalStateException("GL compile failed: $log")
        }
        return s
    }

    /**
     * Runs [block] on the camera thread and waits for it (directly when already there).
     * Returns false if the thread is gone or did not answer in time.
     */
    private fun runOnCamera(block: () -> Unit): Boolean {
        if (!thread.isAlive || !::handler.isInitialized) return false
        if (Looper.myLooper() == thread.looper) {
            block()
            return true
        }
        val done = CountDownLatch(1)
        val posted = handler.post {
            try {
                block()
            } catch (e: Exception) {
                Log.e(TAG, "camera thread task failed", e)
            } finally {
                done.countDown()
            }
        }
        if (!posted) return false
        return try {
            val ok = done.await(WAIT_MS, TimeUnit.MILLISECONDS)
            if (!ok) Log.w(TAG, "camera thread did not answer in time")
            ok
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    companion object {
        private const val TAG = "VcastCamera"
        const val FPS = 30
        private const val MAX_ZOOM = 10f
        private val IDENTITY_TRANSFORM = ColorSpaceTransform(intArrayOf(1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1))
        private const val WAIT_MS = 2500L

        private const val VERTEX_SHADER = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uSt;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uSt * aTex).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """

        /**
         * What the camera of the given facing supports (the same camera [start] would open),
         * or null if there is none. Does not need the camera permission.
         */
        fun queryCaps(context: Context, front: Boolean, maxLongSide: Int): CameraCaps? {
            val manager = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
            val (_, ch) = pickCamera(manager, front) ?: return null
            return try {
                capsOf(ch, maxLongSide)
            } catch (e: Exception) {
                Log.w(TAG, "camera capabilities", e)
                null
            }
        }

        /** The main camera of the wanted facing (the first listed), else any camera. */
        private fun pickCamera(manager: CameraManager, front: Boolean): Pair<String, CameraCharacteristics>? {
            val ids = try {
                manager.cameraIdList.toList()
            } catch (e: Exception) {
                Log.w(TAG, "camera list", e)
                return null
            }
            val wanted = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val infos = ids.mapNotNull { id ->
                try {
                    id to manager.getCameraCharacteristics(id)
                } catch (e: Exception) {
                    Log.w(TAG, "characteristics of camera $id", e)
                    null
                }
            }
            return infos.firstOrNull { it.second.get(CameraCharacteristics.LENS_FACING) == wanted }
                ?: infos.firstOrNull { it.second.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_EXTERNAL }
                ?: infos.firstOrNull()
        }

        /** Output sizes that can run at [fps] (an unknown minimum frame duration counts for 30 only). */
        private fun sizesForFps(
            map: android.hardware.camera2.params.StreamConfigurationMap,
            sizes: List<android.util.Size>,
            fps: Int,
        ): List<android.util.Size> {
            val limit = 1_000_000_000L / fps + 1_000_000L
            return sizes.filter {
                val d = try {
                    map.getOutputMinFrameDuration(SurfaceTexture::class.java, it)
                } catch (e: Exception) {
                    0L
                }
                if (d <= 0L) fps <= FPS else d <= limit
            }
        }

        private fun capsOf(ch: CameraCharacteristics, maxLongSide: Int): CameraCaps {
            val front = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            var zoomMin = 1f
            var zoomMax = 1f
            var zoomRatio = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let {
                    zoomMin = it.lower
                    zoomMax = it.upper
                    zoomRatio = true
                }
            }
            if (!zoomRatio && active != null) {
                zoomMax = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            }
            zoomMax = zoomMax.coerceAtMost(MAX_ZOOM).coerceAtLeast(zoomMin)
            val afModes = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty()
            val minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val continuous = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes
            val autoFocus = minFocus > 0f && (continuous || CameraMetadata.CONTROL_AF_MODE_AUTO in afModes)
            val tapFocus = autoFocus && CameraMetadata.CONTROL_AF_MODE_AUTO in afModes &&
                (ch.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0
            val evRange = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val evStep = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            val awb = ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty()
            val wbKeys = CameraSettings.WHITE_BALANCES.filter { key ->
                key == CameraSettings.WB_AUTO || when (key) {
                    CameraSettings.WB_DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT in awb
                    CameraSettings.WB_CLOUDY -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT in awb
                    CameraSettings.WB_INCANDESCENT -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT in awb
                    CameraSettings.WB_FLUORESCENT -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT in awb
                    else -> false
                }
            }.toMutableList()
            val eis = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList().orEmpty()
            val ois = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList().orEmpty()
            val capabilities = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
            val manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
            val manualPost = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in capabilities &&
                CameraMetadata.CONTROL_AWB_MODE_OFF in awb
            val isoRange = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val timeRange = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val fps60 = map != null && ranges.any { it.upper >= 60 } &&
                sizesForFps(map, map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty(), 60)
                    .any { maxOf(it.width, it.height) >= minOf(maxLongSide, 1280) }
            return CameraCaps(
                front = front,
                zoomMin = zoomMin,
                zoomMax = zoomMax,
                zoomRatio = zoomRatio,
                flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
                autoFocus = autoFocus,
                continuousVideoFocus = continuous,
                tapFocus = tapFocus,
                exposureMin = evRange?.lower ?: 0,
                exposureMax = evRange?.upper ?: 0,
                exposureStep = evStep?.toFloat() ?: 0f,
                whiteBalances = if (manualPost) wbKeys + CameraSettings.WB_MANUAL else wbKeys,
                videoStabilization = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in eis,
                opticalStabilization = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in ois,
                fps60 = fps60,
                activeWidth = active?.width() ?: 0,
                activeHeight = active?.height() ?: 0,
                manualSensor = manualSensor && isoRange != null && timeRange != null,
                isoMin = isoRange?.lower ?: 0,
                isoMax = isoRange?.upper ?: 0,
                exposureTimeMinNs = timeRange?.lower ?: 0L,
                exposureTimeMaxNs = timeRange?.upper ?: 0L,
            )
        }

        private fun floatBuffer(values: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }
    }
}
