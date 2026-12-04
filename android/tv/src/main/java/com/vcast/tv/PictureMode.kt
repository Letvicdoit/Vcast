package com.vcast.tv

import android.content.Context
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout

/**
 * How a cast fills the TV screen.
 *
 * - [FILL] (default): the picture covers the whole screen. OBS sends 16:9, which fills a TV
 *   exactly; other shapes are stretched. Upright phone screens are an exception: they are
 *   shown whole, since stretching a tall picture across a wide TV makes it unwatchable.
 * - [FIT]: the whole picture with its own shape, black bars where the shapes differ.
 * - [ZOOM]: covers the screen keeping the shape; edges are cropped.
 */
enum class PictureMode(val labelRes: Int) {
    FILL(R.string.picture_fill),
    FIT(R.string.picture_fit),
    ZOOM(R.string.picture_zoom);

    fun next(): PictureMode = values()[(ordinal + 1) % values().size]

    /** Media3 resize mode for a video of [width] x [height] (0 when not known yet). */
    @OptIn(UnstableApi::class)
    fun resizeMode(width: Int, height: Int): Int = when (effective(width, height)) {
        FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

    /** FILL falls back to FIT for upright (portrait) pictures. */
    fun effective(width: Int, height: Int): PictureMode =
        if (this == FILL && width > 0 && height > width) FIT else this

    companion object {
        fun show(context: Context, mode: PictureMode) {
            Toast.makeText(context, context.getString(R.string.picture_label, context.getString(mode.labelRes)), Toast.LENGTH_SHORT).show()
        }

        /** Remote keys that switch the picture mode while a cast is shown. */
        fun isToggleKey(keyCode: Int): Boolean = keyCode == android.view.KeyEvent.KEYCODE_MENU ||
            keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
            keyCode == android.view.KeyEvent.KEYCODE_TV_ZOOM_MODE
    }
}
