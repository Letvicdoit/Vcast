package com.vcast.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.vcast.sender.media.CaptureTarget
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The one running [CameraCapture] of the process, shared by the camera screen (preview,
 * before and during sending) and [CameraService] (sending, also with the screen off).
 *
 * Each user [acquire]s it and [release]s it; the camera runs while anyone uses it. The
 * resolution and frame rate are fixed per [CameraCapture]: [restartIfIdle] restarts it with the
 * current [Prefs] unless a cast is running (then it restarts when the cast ends).
 *
 * Thread-safe. The lock is never taken by the camera thread (listener calls are dispatched
 * without it), so waiting for the camera thread while holding it cannot deadlock.
 */
object CameraEngine {
    const val USER_PREVIEW = "preview"
    const val USER_CAST = "cast"
    private const val TAG = "VcastCameraEngine"

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<CameraCapture.Listener>()
    private val users = HashSet<String>()
    private var capture: CameraCapture? = null
    private var restartPending = false

    fun addListener(l: CameraCapture.Listener) {
        listeners.add(l)
    }

    fun removeListener(l: CameraCapture.Listener) {
        listeners.remove(l)
    }

    /** The running camera, if any. */
    fun current(): CameraCapture? = synchronized(lock) { capture }

    /**
     * Registers [user] and starts the camera if it is not running. Throws if the camera cannot
     * be started ([user] stays registered; call again to retry, or [release]).
     */
    fun acquire(context: Context, user: String): CameraCapture = synchronized(lock) {
        users.add(user)
        capture ?: start(context)
    }

    fun release(user: String) {
        synchronized(lock) {
            if (!users.remove(user)) return
            if (users.isEmpty()) {
                stopLocked()
            } else if (user == USER_CAST && restartPending) {
                restartPending = false
                restartLocked(null)
            }
        }
    }

    /** Applies a new resolution / frame rate: restarts the camera now, or after the cast. */
    fun restartIfIdle(context: Context): Boolean = synchronized(lock) {
        if (capture == null) return false
        if (USER_CAST in users) {
            restartPending = true
            return false
        }
        restartLocked(context)
        true
    }

    private var appContext: Context? = null

    private fun restartLocked(context: Context?) {
        stopLocked()
        val ctx = context ?: appContext ?: return
        if (users.isEmpty()) return
        try {
            start(ctx)
        } catch (e: Exception) {
            Log.e(TAG, "camera restart", e)
            dispatchError(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun start(context: Context): CameraCapture {
        appContext = context.applicationContext
        lateinit var cam: CameraCapture
        val listener = object : CameraCapture.Listener {
            override fun onSourceSizeChanged(width: Int, height: Int) {
                for (l in listeners) l.onSourceSizeChanged(width, height)
            }

            override fun onCameraError(message: String) {
                // Drop the broken camera (on the main thread: release waits for the camera thread).
                main.post {
                    synchronized(lock) {
                        if (capture === cam) stopLocked()
                    }
                }
                dispatchError(message)
            }

            override fun onCameraChanged(front: Boolean) {
                appContext?.let { Prefs.setFront(it, front) }
                for (l in listeners) l.onCameraChanged(front)
            }

            override fun onSettingsChanged(settings: CameraSettings) {
                for (l in listeners) l.onSettingsChanged(settings)
            }
        }
        cam = CameraCapture(
            context,
            Prefs.front(context),
            Prefs.maxLongSide(context),
            Prefs.cameraSettings(context),
            listener,
        )
        cam.start() // throws; it cleans up after itself
        capture = cam
        return cam
    }

    private fun dispatchError(message: String) {
        for (l in listeners) l.onCameraError(message)
    }

    private fun stopLocked() {
        val c = capture ?: return
        capture = null
        c.release()
    }

    /**
     * The encoder's view of the shared camera: it attaches and detaches the encoder surface but
     * never releases the camera (the engine does, when nobody uses it any more).
     */
    class EncoderTarget(private val camera: CameraCapture) : CaptureTarget {
        override fun attach(surface: Surface, width: Int, height: Int) = camera.attach(surface, width, height)
        override fun detach() = camera.detach()
        override fun release() = camera.detach()
    }
}
