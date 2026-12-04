package com.vcast.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import com.vcast.tv.dlna.MediaRenderer
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fullscreen DLNA player (Media3 ExoPlayer), tuned for OBS's live MPEG-TS: small buffers,
 * quick start, catch-up when latency builds, automatic reconnects. Also plays ordinary media
 * URLs and shows images.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity(), CastHub.PlayerUi {
    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var messageView: TextView
    private var player: ExoPlayer? = null
    private var media: MediaRenderer.Media? = null
    private var retries = 0
    private var imageThread: Thread? = null
    private var showingImage = false
    private var ended = false
    private var playerLive = false

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            CastHub.main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CastHub.init(application)
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.player_view)
        imageView = findViewById(R.id.image)
        messageView = findViewById(R.id.message)
        val pending = CastHub.pendingMedia
        CastHub.pendingMedia = null
        if (pending == null) {
            finish()
            return
        }
        CastHub.playerUi = this
        play(pending)
        CastHub.main.post(ticker)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val pending = CastHub.pendingMedia ?: return
        CastHub.pendingMedia = null
        CastHub.playerUi = this
        play(pending)
    }

    override fun onResume() {
        super.onResume()
        ReceiverService.cancelCastNotification(this)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the player (Home, another app) ends the cast, like a TV's built-in player.
        if (!isFinishing && !isChangingConfigurations) endByUser()
    }

    override fun onDestroy() {
        CastHub.main.removeCallbacks(ticker)
        if (!ended) CastHub.playerEnded(this, false)
        releasePlayer()
        imageThread?.interrupt()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val p = player
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_STOP -> {
                endByUser()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (p != null) {
                    val playing = when (keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PLAY -> true
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> false
                        else -> !p.playWhenReady
                    }
                    p.playWhenReady = playing
                    reportState()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun endByUser() {
        if (ended) return
        ended = true
        CastHub.playerEnded(this, false)
        releasePlayer()
        finish()
    }

    // ------------------------------------------------------------------ CastHub.PlayerUi

    override fun play(media: MediaRenderer.Media) {
        this.media = media
        retries = 0
        messageView.visibility = View.GONE
        if (media.isImage) {
            showImage(media)
            return
        }
        showingImage = false
        imageView.visibility = View.GONE
        playerView.visibility = View.VISIBLE
        if (player != null && playerLive != media.isLiveStream) releasePlayer()
        playerLive = media.isLiveStream
        val p = player ?: buildPlayer(media.isLiveStream).also { player = it }
        playerView.useController = !media.isLiveStream
        playerView.player = p
        val item = MediaItem.Builder().setUri(Uri.parse(media.uri))
        mimeFor(media)?.let { item.setMimeType(it) }
        p.setMediaItem(item.build())
        p.setPlaybackParameters(PlaybackParameters.DEFAULT)
        CastHub.renderer?.let { p.volume = if (it.isMuted) 0f else it.currentVolume / 100f }
        p.playWhenReady = true
        p.prepare()
        showMessage(getString(R.string.player_connecting))
        CastHub.renderer?.reportState(MediaRenderer.TransportState.TRANSITIONING)
    }

    override fun pause() {
        player?.playWhenReady = false
        if (showingImage) CastHub.renderer?.reportState(MediaRenderer.TransportState.PAUSED_PLAYBACK)
    }

    override fun resume() {
        player?.playWhenReady = true
        if (showingImage) CastHub.renderer?.reportState(MediaRenderer.TransportState.PLAYING)
    }

    override fun stopFromRemote() {
        // The renderer already reports STOPPED.
        ended = true
        releasePlayer()
        finish()
    }

    override fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs)
    }

    override fun applyVolume(volume: Int, muted: Boolean) {
        player?.volume = if (muted) 0f else volume / 100f
    }

    // ------------------------------------------------------------------ player

    private fun buildPlayer(live: Boolean): ExoPlayer {
        val loadControl = if (live) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(LIVE_MIN_BUFFER_MS, LIVE_MAX_BUFFER_MS, LIVE_START_MS, LIVE_REBUFFER_MS)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        } else {
            DefaultLoadControl()
        }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("VcastTV/1.0 UPnP/1.0 DLNADOC/1.50")
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(8000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("getcontentFeatures.dlna.org" to "1"))
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
        val sources = DefaultMediaSourceFactory(this, extractors)
            .setDataSourceFactory(http)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(if (live) 2 else DefaultLoadErrorHandlingPolicy.DEFAULT_MIN_LOADABLE_RETRY_COUNT))
        val p = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(sources)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    retries = 0
                    messageView.visibility = View.GONE
                }
                if (playbackState == Player.STATE_ENDED) {
                    if (media?.isLiveStream == true && retry()) return
                    ended = true
                    CastHub.playerEnded(this@PlayerActivity, false)
                    finish()
                    return
                }
                reportState()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = reportState()

            override fun onPlayerError(error: PlaybackException) {
                if (retry()) return
                showMessage(getString(R.string.player_error, error.errorCodeName))
                ended = true
                CastHub.playerEnded(this@PlayerActivity, true)
                CastHub.main.postDelayed({ if (!isFinishing) finish() }, 3000)
            }
        })
        return p
    }

    /** Live streams reconnect a few times (OBS restarting its output, Wi-Fi hiccups). */
    private fun retry(): Boolean {
        val m = media ?: return false
        val p = player ?: return false
        if (!m.isLiveStream || retries >= MAX_RETRIES) return false
        retries++
        showMessage(getString(R.string.player_retrying, retries, MAX_RETRIES))
        CastHub.renderer?.reportState(MediaRenderer.TransportState.TRANSITIONING)
        CastHub.main.postDelayed({
            if (player === p && media === m) {
                p.setMediaItem(MediaItem.fromUri(m.uri))
                p.prepare()
                p.playWhenReady = true
            }
        }, 1000L * retries)
        return true
    }

    private fun reportState() {
        val p = player ?: return
        val r = CastHub.renderer ?: return
        val state = when {
            p.playbackState == Player.STATE_BUFFERING && p.playWhenReady -> MediaRenderer.TransportState.TRANSITIONING
            p.playbackState == Player.STATE_IDLE -> MediaRenderer.TransportState.TRANSITIONING
            !p.playWhenReady -> MediaRenderer.TransportState.PAUSED_PLAYBACK
            else -> MediaRenderer.TransportState.PLAYING
        }
        val duration = if (p.duration == C.TIME_UNSET) -1 else p.duration
        CastHub.playerSeekable = p.isCurrentMediaItemSeekable
        r.reportState(state, p.currentPosition, duration, p.isCurrentMediaItemSeekable)
    }

    private fun tick() {
        val p = player ?: return
        val duration = if (p.duration == C.TIME_UNSET) -1 else p.duration
        CastHub.playerSeekable = p.isCurrentMediaItemSeekable
        CastHub.renderer?.reportPosition(p.currentPosition, duration, p.isCurrentMediaItemSeekable)
        // Live latency control: play slightly faster while too much is buffered.
        if (media?.isLiveStream == true && p.isPlaying) {
            val ahead = p.bufferedPosition - p.currentPosition
            val speed = p.playbackParameters.speed
            if (ahead > CATCH_UP_ABOVE_MS && speed == 1f) {
                p.setPlaybackParameters(PlaybackParameters(CATCH_UP_SPEED))
            } else if (ahead < CATCH_UP_UNTIL_MS && speed != 1f) {
                p.setPlaybackParameters(PlaybackParameters.DEFAULT)
            }
        }
    }

    private fun mimeFor(m: MediaRenderer.Media): String? {
        val mime = m.mimeType?.lowercase() ?: return null
        return when {
            mime.contains("mpegurl") -> MimeTypes.APPLICATION_M3U8
            mime.contains("dash") -> MimeTypes.APPLICATION_MPD
            else -> null // progressive: let the extractors sniff the container
        }
    }

    private fun showImage(m: MediaRenderer.Media) {
        releasePlayer()
        showingImage = true
        playerView.visibility = View.GONE
        imageView.visibility = View.VISIBLE
        CastHub.renderer?.reportState(MediaRenderer.TransportState.TRANSITIONING)
        imageThread?.interrupt()
        imageThread = Thread {
            val bmp: Bitmap? = try {
                val c = URL(m.uri).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 15000
                c.inputStream.use { input ->
                    val bytes = input.readBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 3840 || bounds.outHeight / sample > 2160) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            } catch (e: Exception) {
                null
            }
            CastHub.main.post {
                if (media !== m || isFinishing) return@post
                if (bmp != null) {
                    imageView.setImageBitmap(bmp)
                    CastHub.renderer?.reportState(MediaRenderer.TransportState.PLAYING, 0, 0, false)
                } else {
                    showMessage(getString(R.string.player_error, "image"))
                    CastHub.renderer?.reportError()
                }
            }
        }.apply { start() }
    }

    private fun showMessage(text: String) {
        messageView.text = text
        messageView.visibility = View.VISIBLE
    }

    private fun releasePlayer() {
        player?.let {
            playerView.player = null
            it.release()
        }
        player = null
    }

    companion object {
        private const val LIVE_MIN_BUFFER_MS = 500
        private const val LIVE_MAX_BUFFER_MS = 2000
        private const val LIVE_START_MS = 300
        private const val LIVE_REBUFFER_MS = 500
        private const val CATCH_UP_ABOVE_MS = 1500L
        private const val CATCH_UP_UNTIL_MS = 700L
        private const val CATCH_UP_SPEED = 1.08f
        private const val MAX_RETRIES = 5
    }
}
