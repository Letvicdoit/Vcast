package com.vcast.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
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
import com.vcast.tv.dlna.MediaRenderer
import java.net.HttpURLConnection
import java.net.URL

/**
 * DLNA playback engine (Media3 ExoPlayer) shared by [PlayerActivity] (PlayerView) and the TV
 * input session (TIF Surface). Tuned for OBS's live MPEG-TS: small buffers, quick start,
 * catch-up when latency builds, automatic reconnects. Ordinary media URLs play normally and
 * images are decoded for the host to show. Main thread only.
 */
@OptIn(UnstableApi::class)
class DlnaPlayback(private val context: Context, private val host: Host) {
    interface Host {
        /** A (new) player exists: connect its video output. */
        fun attachPlayer(player: ExoPlayer, live: Boolean)
        /** Show a decoded image, or null when it could not be loaded. */
        fun showImage(bitmap: Bitmap?)
        /** A status message to overlay, or null to hide it. */
        fun showMessage(text: String?)
        /** Playback finished on its own (end of media or unrecoverable error). */
        fun onEnded(error: Boolean)
        fun onFirstFrame() {}
        fun onBuffering() {}
    }

    var player: ExoPlayer? = null
        private set
    var media: MediaRenderer.Media? = null
        private set
    private var playerLive = false
    private var retries = 0

    // Live latency tracking: how far playback has fallen behind real time since it started
    // (stalls on weak Wi-Fi add up; catching up at a slightly higher speed removes them).
    private var anchorWallMs = -1L
    private var anchorPosMs = 0L
    private var lagSinceMs = -1L
    private var lastResyncMs = 0L
    private var imageThread: Thread? = null
    private var volume = 1f
    private var muted = false
    /** Extra attenuation from the TV app (TvInputService.Session.onSetStreamVolume). */
    var streamVolume = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            CastHub.main.postDelayed(this, TICK_MS)
        }
    }

    fun play(m: MediaRenderer.Media) {
        media = m
        retries = 0
        host.showMessage(null)
        CastHub.renderer?.let {
            volume = it.currentVolume / 100f
            muted = it.isMuted
        }
        if (m.isImage) {
            releasePlayer()
            loadImage(m)
            return
        }
        if (player != null && playerLive != m.isLiveStream) releasePlayer()
        playerLive = m.isLiveStream
        val p = player ?: buildPlayer(m.isLiveStream).also {
            player = it
            host.attachPlayer(it, m.isLiveStream)
        }
        val item = MediaItem.Builder().setUri(Uri.parse(m.uri))
        mimeFor(m)?.let { item.setMimeType(it) }
        p.setMediaItem(item.build())
        p.setPlaybackParameters(PlaybackParameters.DEFAULT)
        anchorWallMs = -1L
        applyVolume()
        p.playWhenReady = true
        p.prepare()
        host.showMessage(context.getString(R.string.player_connecting))
        CastHub.renderer?.reportState(MediaRenderer.TransportState.TRANSITIONING)
        CastHub.main.removeCallbacks(ticker)
        CastHub.main.post(ticker)
    }

    fun pause() {
        val p = player
        if (p != null) p.playWhenReady = false else if (media?.isImage == true) CastHub.renderer?.reportState(MediaRenderer.TransportState.PAUSED_PLAYBACK)
    }

    fun resume() {
        val p = player
        if (p != null) p.playWhenReady = true else if (media?.isImage == true) CastHub.renderer?.reportState(MediaRenderer.TransportState.PLAYING)
    }

    fun togglePause(play: Boolean?) {
        val p = player ?: return
        p.playWhenReady = play ?: !p.playWhenReady
        reportState()
    }

    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs)
    }

    fun setVolume(volume: Int, muted: Boolean) {
        this.volume = volume / 100f
        this.muted = muted
        applyVolume()
    }

    private fun applyVolume() {
        player?.volume = if (muted) 0f else volume * streamVolume
    }

    /** Stops and frees everything (the video surface is released too). */
    fun release() {
        CastHub.main.removeCallbacks(ticker)
        imageThread?.interrupt()
        imageThread = null
        releasePlayer()
        media = null
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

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
        val sources = DefaultMediaSourceFactory(context, extractors)
            .setDataSourceFactory(http)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(if (live) 2 else DefaultLoadErrorHandlingPolicy.DEFAULT_MIN_LOADABLE_RETRY_COUNT))
        val p = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(sources)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player !== p) return
                when (playbackState) {
                    Player.STATE_READY -> {
                        retries = 0
                        host.showMessage(null)
                        if (anchorWallMs < 0) resetLag(p)
                    }
                    Player.STATE_BUFFERING -> host.onBuffering()
                    Player.STATE_ENDED -> {
                        if (media?.isLiveStream == true && retry()) return
                        host.onEnded(false)
                        return
                    }
                }
                reportState()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player === p) reportState()
            }

            override fun onRenderedFirstFrame() {
                if (player === p) host.onFirstFrame()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player !== p || retry()) return
                host.showMessage(context.getString(R.string.player_error, error.errorCodeName))
                host.onEnded(true)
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
        host.showMessage(context.getString(R.string.player_retrying, retries, MAX_RETRIES))
        CastHub.renderer?.reportState(MediaRenderer.TransportState.TRANSITIONING)
        CastHub.main.postDelayed({
            if (player === p && media === m) {
                anchorWallMs = -1L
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
        // Live latency control: keep as little as possible between OBS and the screen.
        if (media?.isLiveStream == true && p.isPlaying) {
            val ahead = p.bufferedPosition - p.currentPosition
            val speed = p.playbackParameters.speed
            // Video waiting in the buffer is delay: play 10% faster (pitch kept) to drain it.
            if (ahead > CATCH_UP_ABOVE_MS && speed == 1f) {
                p.setPlaybackParameters(PlaybackParameters(CATCH_UP_SPEED))
            } else if (ahead < CATCH_UP_UNTIL_MS && speed != 1f) {
                p.setPlaybackParameters(PlaybackParameters.DEFAULT)
            }
            // Fallen well behind real time (stalls, a skipped stretch of stream) and not
            // catching up: reconnect, which starts again at the live picture.
            val now = android.os.SystemClock.elapsedRealtime()
            if (anchorWallMs < 0) resetLag(p)
            val lag = (now - anchorWallMs) - (p.currentPosition - anchorPosMs)
            if (lag > RESYNC_LAG_MS) {
                if (lagSinceMs < 0) lagSinceMs = now
                if (now - lagSinceMs > RESYNC_AFTER_MS && now - lastResyncMs > RESYNC_MIN_INTERVAL_MS) {
                    lastResyncMs = now
                    resync(p)
                }
            } else {
                lagSinceMs = -1L
            }
        }
    }

    private fun resetLag(p: ExoPlayer) {
        anchorWallMs = android.os.SystemClock.elapsedRealtime()
        anchorPosMs = p.currentPosition
        lagSinceMs = -1L
    }

    /** Reconnects to the live stream (OBS starts the new connection at the next keyframe). */
    private fun resync(p: ExoPlayer) {
        val m = media ?: return
        p.setMediaItem(MediaItem.fromUri(m.uri))
        p.setPlaybackParameters(PlaybackParameters.DEFAULT)
        anchorWallMs = -1L
        p.prepare()
        p.playWhenReady = true
    }

    private fun mimeFor(m: MediaRenderer.Media): String? {
        val mime = m.mimeType?.lowercase() ?: return null
        return when {
            mime.contains("mpegurl") -> MimeTypes.APPLICATION_M3U8
            mime.contains("dash") -> MimeTypes.APPLICATION_MPD
            else -> null // progressive: let the extractors sniff the container
        }
    }

    private fun loadImage(m: MediaRenderer.Media) {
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
                if (media !== m) return@post
                host.showImage(bmp)
                if (bmp != null) {
                    CastHub.renderer?.reportState(MediaRenderer.TransportState.PLAYING, 0, 0, false)
                } else {
                    host.showMessage(context.getString(R.string.player_error, "image"))
                    CastHub.renderer?.reportError()
                }
            }
        }.apply { start() }
    }

    companion object {
        // Low-latency live buffering: start after 0.1 s of video, hold at most 1 s.
        private const val LIVE_MIN_BUFFER_MS = 300
        private const val LIVE_MAX_BUFFER_MS = 1000
        private const val LIVE_START_MS = 100
        private const val LIVE_REBUFFER_MS = 200
        private const val CATCH_UP_ABOVE_MS = 400L
        private const val CATCH_UP_UNTIL_MS = 150L
        private const val CATCH_UP_SPEED = 1.1f
        private const val TICK_MS = 250L
        private const val RESYNC_LAG_MS = 1500L
        private const val RESYNC_AFTER_MS = 2000L
        private const val RESYNC_MIN_INTERVAL_MS = 10000L
        private const val MAX_RETRIES = 5
    }
}
