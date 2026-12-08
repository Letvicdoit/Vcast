package com.vcast.camera

import android.view.Surface

/**
 * Connects the app screen to the running [CameraCapture] (same process): the preview surface,
 * live settings and tap-to-focus. The activity may show its preview before or after the camera
 * starts; whichever comes second connects them.
 */
object CameraLink {
    private var surface: Surface? = null
    private var capture: CameraCapture? = null

    /**
     * Shows the camera preview in [s] (null: stop drawing into the previous one). Call on the
     * main thread; when it returns with null, the previous surface is no longer drawn into
     * and may be destroyed.
     */
    fun setSurface(s: Surface?) {
        val c = synchronized(this) {
            surface = s
            capture
        }
        // Outside the lock: this waits for the camera thread, which may call register().
        c?.setPreviewSurface(s)
    }

    /** Applies [settings] to the running camera, if any. Any thread. */
    fun updateSettings(settings: CameraSettings) {
        synchronized(this) { capture }?.updateSettings(settings)
    }

    /** Tap-to-focus at ([x], [y], 0..1 of the preview, y downwards). Any thread. */
    fun focusAt(x: Float, y: Float) {
        synchronized(this) { capture }?.focusAt(x, y)
    }

    /** Called by the camera thread when it can draw; returns the surface to draw into. */
    internal fun register(c: CameraCapture): Surface? = synchronized(this) {
        capture = c
        surface
    }

    internal fun unregister(c: CameraCapture) = synchronized(this) {
        if (capture === c) capture = null
    }
}
