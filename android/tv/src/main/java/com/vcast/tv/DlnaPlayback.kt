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
    /** When live playback last (re)started, for LiveCatchUp's rejoin cooldown. */
    private var lastRejoinAt = 0L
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
            CastHub.main.postDelayed(this, LiveCatchUp.TICK_MS)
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
        p.setMediaItem(itemFor(m))
        p.setPlaybackParameters(PlaybackParameters.DEFAULT)
        lastRejoinAt = android.os.SystemClock.elapsedRealtime()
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
        // Live latency control: stay close to live (see LiveCatchUp).
        val m = media
        if (m != null && m.isLiveStream && p.isPlaying) {
            val ahead = p.bufferedPosition - p.currentPosition
            val now = android.os.SystemClock.elapsedRealtime()
            when (val a = LiveCatchUp.decide(ahead, p.playbackParameters.speed, now - lastRejoinAt)) {
                is LiveCatchUp.Action.Speed ->
                    if (a.speed != p.playbackParameters.speed) p.setPlaybackParameters(PlaybackParameters(a.speed))
                LiveCatchUp.Action.Rejoin -> {
                    // Reconnect: the sender starts us again at its newest keyframe.
                    lastRejoinAt = now
                    p.setPlaybackParameters(PlaybackParameters.DEFAULT)
                    p.setMediaItem(itemFor(m))
                    p.prepare()
                    p.playWhenReady = true
                }
            }
        }
    }

    private fun itemFor(m: MediaRenderer.Media): MediaItem {
        val item = MediaItem.Builder().setUri(Uri.parse(m.uri))
        mimeFor(m)?.let { item.setMimeType(it) }
        return item.build()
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
        private const val LIVE_MIN_BUFFER_MS = 500
        // Room to pull everything the sender has, so the delay shows up here (where
        // LiveCatchUp sees and removes it) rather than hiding in the network.
        private const val LIVE_MAX_BUFFER_MS = 5000
        private const val LIVE_START_MS = 300
        private const val LIVE_REBUFFER_MS = 500
        private const val MAX_RETRIES = 5
    }
}
