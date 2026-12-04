package com.vcast.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.vcast.tv.dlna.MediaRenderer

/** Fullscreen DLNA player activity; the playback itself lives in [DlnaPlayback]. */
class PlayerActivity : Activity(), CastHub.PlayerUi, DlnaPlayback.Host {
    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var messageView: TextView
    private lateinit var playback: DlnaPlayback
    private var ended = false
    private var pictureMode = PictureMode.FILL
    private var videoW = 0
    private var videoH = 0
    private val videoListener = object : androidx.media3.common.Player.Listener {
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            videoW = videoSize.width
            videoH = videoSize.height
            applyPictureMode()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun applyPictureMode() {
        playerView.resizeMode = pictureMode.resizeMode(videoW, videoH)
    }
    private val leaveCheck = Runnable {
        // Still ours after leaving the screen (not handed to the TV input): end the cast.
        if (!ended && CastHub.playerUi === this) endByUser()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CastHub.init(application)
        setContentView(R.layout.activity_player)
        // Ask the TV for its low-latency picture mode (like Game mode): skips the TV's own
        // picture processing, which can add 50-150 ms (Android 11+, on TVs that support it).
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.attributes = window.attributes.also { it.preferMinimalPostProcessing = true }
        }
        playerView = findViewById(R.id.player_view)
        imageView = findViewById(R.id.image)
        messageView = findViewById(R.id.message)
        playback = DlnaPlayback(this, this)
        pictureMode = Prefs(this).pictureMode
        applyPictureMode()
        val pending = CastHub.pendingMedia
        CastHub.pendingMedia = null
        if (pending == null) {
            ended = true
            finish()
            return
        }
        CastHub.playerUi = this
        play(pending)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val pending = CastHub.pendingMedia ?: return
        CastHub.pendingMedia = null
        CastHub.playerUi = this
        ended = false
        play(pending)
    }

    override fun onResume() {
        super.onResume()
        CastHub.main.removeCallbacks(leaveCheck)
        ReceiverService.cancelCastNotification(this)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the player (Home, another app) ends the cast, like a TV's built-in player,
        // unless the Vcast TV input takes it over within a moment.
        if (!isFinishing && !isChangingConfigurations) CastHub.main.postDelayed(leaveCheck, LEAVE_GRACE_MS)
    }

    override fun onDestroy() {
        CastHub.main.removeCallbacks(leaveCheck)
        if (!ended) CastHub.playerEnded(this, false)
        playerView.player = null
        playback.release()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // OK / Menu switch Fill screen / Fit / Zoom while a live cast (OBS) is shown.
        if (PictureMode.isToggleKey(keyCode) && !playerView.useController) {
            pictureMode = pictureMode.next()
            Prefs(this).pictureMode = pictureMode
            applyPictureMode()
            PictureMode.show(this, pictureMode)
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_STOP -> {
                endByUser()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                playback.togglePause(true)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                playback.togglePause(false)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                playback.togglePause(null)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun endByUser() {
        if (ended) return
        ended = true
        CastHub.playerEnded(this, false)
        playerView.player = null
        playback.release()
        finish()
    }

    // ------------------------------------------------------------------ CastHub.PlayerUi

    override fun play(media: MediaRenderer.Media) {
        imageView.visibility = if (media.isImage) View.VISIBLE else View.GONE
        playerView.visibility = if (media.isImage) View.GONE else View.VISIBLE
        playerView.useController = !media.isLiveStream && !media.isImage
        playback.play(media)
    }

    override fun pause() = playback.pause()
    override fun resume() = playback.resume()

    override fun stopFromRemote() {
        // The renderer already reports STOPPED.
        ended = true
        playerView.player = null
        playback.release()
        finish()
    }

    /** Hands the current media over (to the TV input) without reporting STOPPED. */
    override fun detachMedia(): MediaRenderer.Media? {
        val m = playback.media
        stopFromRemote()
        return m
    }

    override fun seekTo(positionMs: Long) = playback.seekTo(positionMs)
    override fun applyVolume(volume: Int, muted: Boolean) = playback.setVolume(volume, muted)

    // ------------------------------------------------------------------ DlnaPlayback.Host

    override fun attachPlayer(player: ExoPlayer, live: Boolean) {
        playerView.player = player
        player.removeListener(videoListener)
        player.addListener(videoListener)
    }

    override fun showImage(bitmap: Bitmap?) {
        if (bitmap != null) imageView.setImageBitmap(bitmap)
    }

    override fun showMessage(text: String?) {
        messageView.text = text ?: ""
        messageView.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    override fun onEnded(error: Boolean) {
        if (ended) return
        ended = true
        CastHub.playerEnded(this, error)
        if (error) CastHub.main.postDelayed({ if (!isFinishing) finish() }, 3000) else finish()
    }

    companion object {
        const val LEAVE_GRACE_MS = 1500L
    }
}
