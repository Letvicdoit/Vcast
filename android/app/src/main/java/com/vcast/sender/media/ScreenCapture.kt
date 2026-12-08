package com.vcast.sender.media

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.util.Log
import android.view.Surface

/**
 * Mirrors the screen through a [VirtualDisplay] into the encoder surface.
 *
 * Android 14+ only allows one VirtualDisplay per MediaProjection, so a new encoder surface
 * resizes the existing display and swaps its surface instead of creating another display.
 * Called only from the encoder thread.
 */
class ScreenCapture(
    private val projection: MediaProjection,
    private val densityDpi: Int,
) : CaptureTarget {
    private var virtualDisplay: VirtualDisplay? = null
    private var released = false

    override fun attach(surface: Surface, width: Int, height: Int) {
        if (released) return
        val vd = virtualDisplay
        if (vd == null) {
            virtualDisplay = projection.createVirtualDisplay(
                "Vcast",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null,
            )
        } else {
            vd.resize(width, height, densityDpi)
            vd.surface = surface
        }
    }

    override fun detach() {
        if (released) return
        virtualDisplay?.surface = null
    }

    override fun release() {
        if (released) return
        released = true
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "release virtual display", e)
        }
        virtualDisplay = null
    }

    private companion object {
        const val TAG = "VcastScreen"
    }
}
