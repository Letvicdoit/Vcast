package com.vcast.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Rule-of-thirds lines over the part of the preview that shows the picture (the preview is
 * letterboxed to the picture's aspect). Drawn by the app screen only: never part of the video.
 */
class GridOverlay @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 255, 255, 255)
        strokeWidth = resources.displayMetrics.density
        setShadowLayer(2f, 0f, 0f, Color.argb(120, 0, 0, 0))
    }
    private var pictureWidth = 0
    private var pictureHeight = 0

    /** Aspect of the picture shown in the preview. */
    fun setPictureSize(width: Int, height: Int) {
        if (width == pictureWidth && height == pictureHeight) return
        pictureWidth = width
        pictureHeight = height
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = CameraGeometry.fitRect(
            if (pictureWidth > 0) pictureWidth else width,
            if (pictureHeight > 0) pictureHeight else height,
            width,
            height,
        )
        val left = r[0].toFloat()
        val top = r[1].toFloat()
        val w = r[2].toFloat()
        val h = r[3].toFloat()
        for (i in 1..2) {
            val x = left + w * i / 3
            val y = top + h * i / 3
            canvas.drawLine(x, top, x, top + h, paint)
            canvas.drawLine(left, y, left + w, y, paint)
        }
    }
}
