package com.vcast.tv.tif

import android.app.Activity
import android.content.Intent
import android.media.tv.TvInputInfo
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import com.vcast.tv.CastHub
import com.vcast.tv.R

/** TV input setup (Live Channels "set up channels"): registers the single "Vcast" channel. */
class TifSetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 28f
            setTextColor(getColor(R.color.text_primary))
            setBackgroundColor(getColor(R.color.background))
            setText(R.string.tif_setup_running)
        }
        setContentView(text)
        val inputId = intent?.getStringExtra(TvInputInfo.EXTRA_INPUT_ID)
        Thread({
            val id = TifChannels.ensure(this)
            CastHub.main.post {
                if (isFinishing) return@post
                text.setText(if (id >= 0) R.string.tif_setup_done else R.string.tif_setup_failed)
                setResult(if (id >= 0) RESULT_OK else RESULT_CANCELED, Intent().putExtra(TvInputInfo.EXTRA_INPUT_ID, inputId))
                CastHub.main.postDelayed({ if (!isFinishing) finish() }, 1200)
            }
        }, "vcast-tif-setup").start()
    }
}
