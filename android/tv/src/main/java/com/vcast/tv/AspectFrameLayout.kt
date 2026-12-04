package com.vcast.tv

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/** Sizes the video for the [PictureMode]: whole screen, letterboxed, or cropped to cover. */
class AspectFrameLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private var aspect = 16f / 9f
    private var videoW = 0
    private var videoH = 0

    var mode: PictureMode = PictureMode.FILL
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    fun setAspectRatio(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        videoW = width
        videoH = height
        val a = width.toFloat() / height
        if (a != aspect) {
            aspect = a
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = View.MeasureSpec.getSize(widthMeasureSpec)
        val maxH = View.MeasureSpec.getSize(heightMeasureSpec)
        if (maxW == 0 || maxH == 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        var w = maxW
        var h = maxH
        when (mode.effective(videoW, videoH)) {
            PictureMode.FILL -> Unit // the whole screen
            PictureMode.FIT -> {
                h = (maxW / aspect).toInt()
                if (h > maxH) {
                    h = maxH
                    w = (maxH * aspect).toInt()
                }
            }
            PictureMode.ZOOM -> {
                h = (maxW / aspect).toInt()
                if (h < maxH) {
                    h = maxH
                    w = (maxH * aspect).toInt()
                }
            }
        }
        super.onMeasure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
    }
}
