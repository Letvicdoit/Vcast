package com.vcast.tv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.vcast.tv.dlna.MediaRenderer
import com.vcast.tv.vcast.VcastProtocol
import com.vcast.tv.vcast.VcastReceiver

/**
 * Process-wide coordinator between the network receivers (owned by [ReceiverService]) and the
 * UI (home, DLNA player, phone mirror). Only one cast plays at a time: a DLNA cast stops a
 * phone mirror and vice versa. All mutable state is confined to the main thread.
 */
object CastHub {
    private const val TAG = "VcastTV"
    val main = Handler(Looper.getMainLooper())

    enum class Mode { IDLE, DLNA, MIRROR }

    /** Shows DLNA casts: PlayerActivity or the TV input session. Called on the main thread. */
    interface PlayerUi {
        fun play(media: MediaRenderer.Media)
        fun pause()
        fun resume()
        fun stopFromRemote()
        fun seekTo(positionMs: Long)
        fun applyVolume(volume: Int, muted: Boolean)
        /** Stops showing the cast without ending it, returning what was playing (hand-over). */
        fun detachMedia(): MediaRenderer.Media?
    }

    /** Shows phone mirrors: MirrorActivity or the TV input session. Called on the main thread. */
    interface MirrorUi {
        fun close()
        fun onVideoSize(width: Int, height: Int)
        fun onDeviceName(name: String)
    }

    /** The "Vcast" TV input session currently being watched, if any. */
    interface TifTarget : PlayerUi, MirrorUi {
        /** Tuned to the Vcast channel and has a surface. */
        val canTakeCast: Boolean
        /** Start showing the phone mirror (decoder output goes to the session surface). */
        fun showMirror()
        /** Name, IP or mode changed: redraw the idle screen. */
        fun refresh()
    }

    var tifTarget: TifTarget? = null
        private set

    var renderer: MediaRenderer? = null
        private set
    var receiver: VcastReceiver? = null
        private set
    var running = false
        private set

    var mode = Mode.IDLE
        private set
    var detail: String = ""
        private set

    var playerUi: PlayerUi? = null
    var pendingMedia: MediaRenderer.Media? = null
    @Volatile var playerSeekable = false

    var mirrorUi: MirrorUi? = null
    private var mirrorSession = 0L
    var mirrorDevice: String = ""
        private set
    private var videoWidth = 0
    private var videoHeight = 0

    val decoder = MirrorDecoder { w, h ->
        main.post {
            videoWidth = w
            videoHeight = h
            mirrorUi?.onVideoSize(w, h)
        }
    }

    val videoSize: Pair<Int, Int> get() = videoWidth to videoHeight

    private val listeners = LinkedHashSet<() -> Unit>()
    private var appContext: Context? = null
    private var resumedActivities = 0
    val inForeground: Boolean get() = resumedActivities > 0

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun changed() {
        for (l in listeners.toList()) l()
        tifTarget?.refresh()
    }

    fun init(app: Application) {
        if (appContext != null) return
        appContext = app
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumedActivities++
            }

            override fun onActivityPaused(activity: Activity) {
                resumedActivities = (resumedActivities - 1).coerceAtLeast(0)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    // ------------------------------------------------------------------ lifecycle (service)

    fun startReceivers(context: Context, prefs: Prefs, launcher: (Intent) -> Unit) {
        if (running) return
        this.launcher = launcher
        val r = MediaRenderer(prefs.udn, prefs.name, dlnaController, log = { Log.i(TAG, it) })
        val v = VcastReceiver({ r.friendlyName }, phoneListener, log = { Log.i(TAG, it) })
        try {
            r.start()
        } catch (e: Exception) {
            Log.e(TAG, "DLNA renderer failed to start", e)
        }
        try {
            v.start()
        } catch (e: Exception) {
            Log.e(TAG, "Vcast receiver failed to start", e)
        }
        renderer = r
        receiver = v
        running = true
        changed()
    }

    fun stopReceivers() {
        if (!running) return
        running = false
        playerUi?.stopFromRemote()
        mirrorUi?.close()
        Thread {
            renderer?.stop()
            receiver?.stop()
        }.start()
        renderer = null
        receiver = null
        mode = Mode.IDLE
        changed()
    }

    /** The TV's addresses changed: rebind SSDP (multicast membership is per interface). */
    fun networkChanged() {
        val r = renderer ?: return
        Thread {
            try {
                r.stop()
                r.start()
            } catch (e: Exception) {
                Log.w(TAG, "renderer restart failed", e)
            }
            main.post { changed() }
        }.start()
    }

    fun rename(name: String) {
        renderer?.rename(name)
        changed()
    }

    private var launcher: (Intent) -> Unit = {}

    // ------------------------------------------------------------------ DLNA

    private val dlnaController = object : MediaRenderer.Controller {
        override fun onPlay(media: MediaRenderer.Media) {
            main.post { startDlna(media) }
        }

        override fun onResume() {
            main.post { playerUi?.resume() }
        }

        override fun onPause() {
            main.post { playerUi?.pause() }
        }

        override fun onStop() {
            main.post {
                pendingMedia = null
                val ui = playerUi
                playerUi = null
                ui?.stopFromRemote()
                if (mode == Mode.DLNA) setMode(Mode.IDLE, "")
            }
        }

        override fun onSeek(positionMs: Long): Boolean {
            if (!playerSeekable) return false
            main.post { playerUi?.seekTo(positionMs) }
            return true
        }

        override fun onVolumeChanged(volume: Int, muted: Boolean) {
            main.post { playerUi?.applyVolume(volume, muted) }
        }
    }

    private fun startDlna(media: MediaRenderer.Media) {
        if (!running) return
        endMirror()
        setMode(Mode.DLNA, media.title ?: media.uri)
        // Being watched through the Vcast TV input: play inside it instead of an activity.
        val tif = tifTarget?.takeIf { it.canTakeCast }
        if (tif != null && playerUi !== tif) {
            playerUi?.detachMedia()
            playerUi = tif
        }
        val ui = playerUi
        if (ui != null) {
            ui.play(media)
        } else {
            pendingMedia = media
            launcher(Intent(appContext, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** The player finished on its own (Back, end of media, error). */
    fun playerEnded(ui: PlayerUi, error: Boolean) {
        if (playerUi !== ui) return
        playerUi = null
        if (error) renderer?.reportError() else renderer?.reportState(MediaRenderer.TransportState.STOPPED)
        if (mode == Mode.DLNA) setMode(Mode.IDLE, "")
    }

    // ------------------------------------------------------------------ phone mirror

    @Volatile private var latestSession = 0L

    private val phoneListener = object : VcastReceiver.Listener {
        override fun onSessionStarted(session: Long, peer: String) {
            latestSession = session
            decoder.reset()
            main.post { startMirror(session, peer) }
        }

        override fun onDeviceName(session: Long, name: String) {
            main.post {
                if (session != mirrorSession) return@post
                mirrorDevice = name
                setMode(Mode.MIRROR, name)
                mirrorUi?.onDeviceName(name)
            }
        }

        override fun onFrame(session: Long, frame: VcastProtocol.Frame) {
            decoder.feed(frame)
        }

        override fun onSessionEnded(session: Long) {
            if (session != latestSession) return // replaced by a newer sender
            main.post {
                if (session != mirrorSession) return@post
                mirrorSession = 0
                decoder.reset()
                mirrorUi?.close()
                if (mode == Mode.MIRROR) setMode(Mode.IDLE, "")
            }
        }
    }

    private fun startMirror(session: Long, peer: String) {
        if (!running) return
        // A phone mirror replaces a DLNA cast.
        if (mode == Mode.DLNA || playerUi != null) {
            val ui = playerUi
            playerUi = null
            pendingMedia = null
            ui?.stopFromRemote()
            renderer?.reportState(MediaRenderer.TransportState.STOPPED)
        }
        mirrorSession = session
        mirrorDevice = peer
        videoWidth = 0
        videoHeight = 0
        setMode(Mode.MIRROR, peer)
        val tif = tifTarget?.takeIf { it.canTakeCast }
        if (tif != null) {
            if (mirrorUi !== tif) mirrorUi?.close()
            mirrorUi = tif
            tif.showMirror()
        } else if (mirrorUi == null) {
            launcher(Intent(appContext, MirrorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun endMirror() {
        if (mirrorSession == 0L && mirrorUi == null) return
        mirrorSession = 0
        receiver?.disconnect()
        decoder.reset()
        mirrorUi?.close()
    }

    /** The user left the mirror screen. */
    fun mirrorClosedByUser() {
        endMirror()
        if (mode == Mode.MIRROR) setMode(Mode.IDLE, "")
    }

    val mirrorActive: Boolean get() = mirrorSession != 0L

    // ------------------------------------------------------------------ TV input (TIF)

    /** A TV input session started watching the Vcast channel (with a surface). Takes over
     *  whatever cast is currently shown in an activity. */
    fun tifReady(target: TifTarget) {
        tifTarget = target
        if (!target.canTakeCast) return
        val ui = playerUi
        if (mode == Mode.DLNA && ui != null && ui !== target) {
            val m = ui.detachMedia() ?: renderer?.currentMedia
            playerUi = target
            if (m != null) target.play(m)
        }
        val mu = mirrorUi
        if (mode == Mode.MIRROR && mirrorSession != 0L && mu !== target) {
            mu?.close()
            mirrorUi = target
            target.showMirror()
        }
    }

    /** The session stopped watching (released, surface gone or tuned away). Ends its cast. */
    fun tifGone(target: TifTarget, endCasts: Boolean) {
        if (tifTarget === target) tifTarget = null
        if (playerUi === target) {
            playerUi = null
            if (endCasts) renderer?.reportState(MediaRenderer.TransportState.STOPPED)
            if (mode == Mode.DLNA) setMode(Mode.IDLE, "")
        }
        if (mirrorUi === target) {
            mirrorUi = null
            if (endCasts) mirrorClosedByUser()
        }
    }

    private fun setMode(m: Mode, d: String) {
        mode = m
        detail = d
        changed()
    }
}
