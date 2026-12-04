package com.vcast.tv.tif

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import com.vcast.tv.R

/** Renders the "Vcast · waiting for a cast" frame shown on the TV input while idle. */
object IdleScreen {
    const val WIDTH = 1280
    const val HEIGHT = 720

    fun render(context: Context, name: String, ip: String?, status: String): Bitmap {
        val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(context.getColor(R.color.background))
        val icon: Drawable? = context.getDrawable(R.drawable.ic_launcher_foreground)
        icon?.setBounds(80, 70, 80 + 180, 70 + 180)
        icon?.draw(c)

        fun paint(size: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val primary = context.getColor(R.color.text_primary)
        val secondary = context.getColor(R.color.text_secondary)
        val accent = context.getColor(R.color.accent)

        c.drawText(context.getString(R.string.tif_waiting), 290f, 150f, paint(56f, accent, true))
        c.drawText(name, 290f, 215f, paint(40f, primary, true))
        var y = 330f
        val lines = listOf(
            context.getString(if (ip != null) R.string.ip_address else R.string.ip_unknown, ip ?: ""),
            status,
            context.getString(R.string.instr_obs, name),
            context.getString(R.string.instr_phone, name),
            context.getString(R.string.instr_other, name),
        )
        for ((i, line) in lines.withIndex()) {
            c.drawText(line, 80f, y, paint(if (i < 2) 32f else 28f, if (i == 1) accent else primary))
            y += if (i == 1) 70f else 50f
        }
        c.drawText(context.getString(R.string.credit), 80f, HEIGHT - 50f, paint(22f, secondary))
        return bmp
    }
}
