package com.vcast.tv.tif

import android.content.Context
import android.graphics.Bitmap
import android.media.tv.TvInputManager
import android.media.tv.TvInputService
import android.net.Uri
import android.net.wifi.WifiManager
import android.util.Log
import android.view.Surface
import androidx.media3.exoplayer.ExoPlayer
import com.vcast.tv.CastHub
import com.vcast.tv.DlnaPlayback
import com.vcast.tv.Prefs
import com.vcast.tv.R
import com.vcast.tv.ReceiverService
import com.vcast.tv.dlna.MediaRenderer
import com.vcast.tv.dlna.SsdpServer

/**
 * The "Vcast" TV input (Android TV Input Framework). The system registers it on install, so it
 * appears in the TV's input list / Live Channels on TVs that show app inputs. Watching it shows
 * a "waiting for a cast" screen; casts that arrive meanwhile (OBS / DLNA / the Vcast phone app)
 * play inside the input instead of opening the app's own player.
 */
class VcastTvInputService : TvInputService() {
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onCreate() {
        super.onCreate()
        CastHub.init(application)
        // Keep the receivers running while the input is watched. The foreground service may be
        // refused from the background; the receivers then run while the TV app is bound to us.
        ReceiverService.start(this)
        if (!CastHub.running) {
            val app = applicationContext
            CastHub.startReceivers(app, Prefs(app)) { intent ->
                try {
                    app.startActivity(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "startActivity", e)
                }
            }
        }
        try {
            multicastLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createMulticastLock("vcast-tif")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
        } catch (e: RuntimeException) {
            Log.w(TAG, "multicast lock", e)
        }
        TifChannels.ensureAsync(this)
    }

    override fun onDestroy() {
        multicastLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onCreateSession(inputId: String): Session = VcastSession(this)

    /** One viewer of the Vcast input. All callbacks run on the main thread. */
    private class VcastSession(private val context: Context) : Session(context), CastHub.TifTarget, DlnaPlayback.Host {
        private var surface: Surface? = null
        private var tuned = false
        private var owned = TifModel.Cast.NONE
        private var streamVolume = 1f
        private val playback = DlnaPlayback(context, this)
        private var lastIdleKey = ""

        override val canTakeCast: Boolean
            get() = TifModel.canTakeCast(tuned, surface?.isValid == true)

        override fun onSetSurface(surface: Surface?): Boolean {
            if (surface === this.surface) return true
            this.surface = surface
            if (surface == null) {
                // The TV app stopped showing us: whatever we were playing ends.
                releaseEngines()
                CastHub.tifGone(this, endCasts = true)
                return true
            }
            when (owned) {
                TifModel.Cast.DLNA -> playback.player?.let { if (playback.media?.isAudio != true) it.setVideoSurface(surface) }
                TifModel.Cast.MIRROR -> CastHub.decoder.setSurface(surface, this)
                TifModel.Cast.NONE -> {}
            }
            lastIdleKey = ""
            if (tuned) CastHub.tifReady(this)
            redraw()
            return true
        }

        override fun onTune(channelUri: Uri?): Boolean {
            tuned = true
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            lastIdleKey = ""
            CastHub.tifReady(this)
            redraw()
            return true
        }

        override fun onSetStreamVolume(volume: Float) {
            streamVolume = volume
            playback.streamVolume = volume
            CastHub.decoder.volume = if (owned == TifModel.Cast.MIRROR) volume else 1f
        }

        override fun onSetCaptionEnabled(enabled: Boolean) {}

        override fun onRelease() {
            releaseEngines()
            CastHub.tifGone(this, endCasts = true)
        }

        private fun releaseEngines() {
            playback.release()
            if (owned == TifModel.Cast.MIRROR) CastHub.decoder.volume = 1f
            CastHub.decoder.clearSurface(this)
            owned = TifModel.Cast.NONE
        }

        /** Draws the idle screen when nothing is being cast to this input. */
        private fun redraw() {
            if (TifModel.show(tuned, surface?.isValid == true, owned) != TifModel.Show.IDLE) return
            drawStatus(null)
        }

        private fun drawStatus(override: String?) {
            val s = surface ?: return
            val name = Prefs(context).name
            val ip = SsdpServer.primaryIpv4()
            val status = override ?: when (CastHub.mode) {
                CastHub.Mode.IDLE -> context.getString(R.string.status_ready)
                CastHub.Mode.DLNA -> context.getString(R.string.status_dlna, CastHub.detail)
                CastHub.Mode.MIRROR -> context.getString(R.string.status_mirror, CastHub.detail)
            }
            val key = "$name|$ip|$status|${System.identityHashCode(s)}"
            if (key == lastIdleKey) return
            lastIdleKey = key
            if (SurfaceDrawer.draw(s, IdleScreen.render(context, name, ip, status))) {
                notifyVideoAvailable()
            } else {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
            }
        }

        private fun goIdle() {
            owned = TifModel.Cast.NONE
            lastIdleKey = ""
            redraw()
        }

        override fun refresh() = redraw()

        // ------------------------------------------------------------------ DLNA (PlayerUi)

        override fun play(media: MediaRenderer.Media) {
            if (owned == TifModel.Cast.MIRROR) close()
            owned = TifModel.Cast.DLNA
            lastIdleKey = ""
            if (media.isAudio || media.isImage) {
                playback.release() // free the surface for drawing
                if (media.isAudio) drawStatus(context.getString(R.string.status_dlna, media.title ?: media.uri))
            } else {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            }
            playback.streamVolume = streamVolume
            playback.play(media)
        }

        override fun pause() = playback.pause()
        override fun resume() = playback.resume()
        override fun seekTo(positionMs: Long) = playback.seekTo(positionMs)
        override fun applyVolume(volume: Int, muted: Boolean) = playback.setVolume(volume, muted)

        override fun stopFromRemote() {
            playback.release()
            goIdle()
        }

        override fun detachMedia(): MediaRenderer.Media? {
            val m = playback.media
            stopFromRemote()
            return m
        }

        override fun attachPlayer(player: ExoPlayer, live: Boolean) {
            val s = surface
            if (s != null && playback.media?.isAudio != true) player.setVideoSurface(s)
        }

        override fun showImage(bitmap: Bitmap?) {
            val s = surface ?: return
            if (bitmap != null && SurfaceDrawer.draw(s, bitmap)) notifyVideoAvailable()
        }

        override fun showMessage(text: String?) {}

        override fun onFirstFrame() = notifyVideoAvailable()

        override fun onEnded(error: Boolean) {
            CastHub.playerEnded(this, error)
            playback.release()
            goIdle()
        }

        // ------------------------------------------------------------------ phone mirror (MirrorUi)

        override fun showMirror() {
            if (owned == TifModel.Cast.DLNA) playback.release()
            val s = surface ?: return
            owned = TifModel.Cast.MIRROR
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            CastHub.decoder.volume = streamVolume
            CastHub.decoder.setSurface(s, this)
            val (w, _) = CastHub.videoSize
            if (w > 0) notifyVideoAvailable()
        }

        override fun close() {
            if (owned != TifModel.Cast.MIRROR) return
            CastHub.decoder.clearSurface(this)
            CastHub.decoder.volume = 1f
            if (CastHub.mirrorUi === this) CastHub.mirrorUi = null
            goIdle()
        }

        override fun onVideoSize(width: Int, height: Int) {
            if (owned == TifModel.Cast.MIRROR) notifyVideoAvailable()
        }

        override fun onDeviceName(name: String) {}
    }

    companion object {
        private const val TAG = "VcastTif"
    }
}
