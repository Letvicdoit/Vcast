package com.vcast.sender.media

import android.view.Surface

/**
 * A picture source that draws into the encoder's input [Surface] (the screen through a
 * VirtualDisplay, or the camera through OpenGL).
 *
 * [VideoEncoder] calls these from its own thread around codec (re)creation: [detach] before
 * the old codec and its input surface are released, [attach] with the new codec's input
 * surface, and [release] once when encoding ends. After [detach] returns the source must no
 * longer touch the previous surface. Implementations must tolerate calls after [release]
 * (they are no-ops).
 */
interface CaptureTarget {
    /** Start drawing into [surface], which is [width] x [height] pixels. */
    fun attach(surface: Surface, width: Int, height: Int)

    /** Stop drawing into the current surface (it is about to be released). */
    fun detach()

    /** Free everything; the target is not used afterwards. */
    fun release()
}
