package com.vcast.tv

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.TextView

/** Fullscreen phone mirror (Vcast app protocol), sized by the [PictureMode]. */
class MirrorActivity : Activity(), CastHub.MirrorUi {
    private lateinit var aspect: AspectFrameLayout
    private lateinit var message: TextView
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CastHub.init(application)
        setContentView(R.layout.activity_mirror)
        // Ask the TV for its low-latency picture mode (like Game mode): skips the TV's own
        // picture processing, which can add 50-150 ms (Android 11+, on TVs that support it).
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.attributes = window.attributes.also { it.preferMinimalPostProcessing = true }
        }
        aspect = findViewById(R.id.aspect)
        aspect.mode = Prefs(this).pictureMode
        message = findViewById(R.id.message)
        if (!CastHub.mirrorActive) {
            finish()
            return
        }
        CastHub.mirrorUi = this
        message.text = getString(R.string.mirror_waiting, CastHub.mirrorDevice)
        val (w, h) = CastHub.videoSize
        if (w > 0) onVideoSize(w, h)
        findViewById<SurfaceView>(R.id.surface).holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                CastHub.decoder.setSurface(holder.surface, this@MirrorActivity)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                CastHub.decoder.clearSurface(this@MirrorActivity)
            }
        })
    }

    override fun onResume() {
        super.onResume()
        CastHub.main.removeCallbacks(leaveCheck)
        ReceiverService.cancelCastNotification(this)
    }

    private val leaveCheck = Runnable {
        // Still ours after leaving the screen (not handed to the TV input): end the mirror.
        if (!closing && CastHub.mirrorUi === this) leave()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing && !isChangingConfigurations) CastHub.main.postDelayed(leaveCheck, PlayerActivity.LEAVE_GRACE_MS)
    }

    override fun onDestroy() {
        CastHub.main.removeCallbacks(leaveCheck)
        if (CastHub.mirrorUi === this) CastHub.mirrorUi = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MEDIA_STOP) {
            leave()
            return true
        }
        if (PictureMode.isToggleKey(keyCode)) {
            val prefs = Prefs(this)
            prefs.pictureMode = prefs.pictureMode.next()
            aspect.mode = prefs.pictureMode
            PictureMode.show(this, prefs.pictureMode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun leave() {
        if (closing) return
        closing = true
        if (CastHub.mirrorUi === this) CastHub.mirrorUi = null
        CastHub.mirrorClosedByUser()
        finish()
    }

    override fun close() {
        closing = true
        if (CastHub.mirrorUi === this) CastHub.mirrorUi = null
        finish()
    }

    override fun onVideoSize(width: Int, height: Int) {
        aspect.setAspectRatio(width, height)
        message.visibility = View.GONE
    }

    override fun onDeviceName(name: String) {
        message.text = getString(R.string.mirror_waiting, name)
    }
}
