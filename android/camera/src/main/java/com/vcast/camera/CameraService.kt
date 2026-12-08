package com.vcast.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.vcast.sender.media.AudioEncoder
import com.vcast.sender.media.VideoEncoder
import com.vcast.sender.net.Connection
import com.vcast.sender.net.LocalNetwork
import com.vcast.sender.protocol.Protocol
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Foreground service (types camera and microphone) that sends the shared camera
 * ([CameraEngine]) and the microphone to an OBS Vcast receiver, so sending continues with the
 * screen off or another app in front. The notification has Stop and Switch camera.
 */
class CameraService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val control = Executors.newSingleThreadExecutor { r -> Thread(r, "vcast-control") }
    private var session: Session? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> session?.stop(null) ?: stopSelfCompletely()
            ACTION_SWITCH_CAMERA -> {
                if (session == null) stopSelfCompletely() else CameraEngine.current()?.switchCamera()
            }
            ACTION_MIC -> {
                val on = intent.getBooleanExtra(EXTRA_AUDIO, true)
                if (session == null) stopSelfCompletely() else session?.setMicOn(on)
            }
            else -> if (session == null) stopSelfCompletely()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        session?.stop(null)
        control.shutdown()
        super.onDestroy()
    }

    private fun start(intent: Intent) {
        session?.let {
            session = null
            it.stop(null, replaced = true)
        }
        val host = intent.getStringExtra(EXTRA_HOST)
        val port = intent.getIntExtra(EXTRA_PORT, Protocol.DEFAULT_STREAM_PORT)
        if (host == null) {
            CastState.post(CastState.Status.Error("Missing cast parameters"))
            stopSelfCompletely()
            return
        }
        val name = intent.getStringExtra(EXTRA_NAME) ?: host
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            CastState.post(CastState.Status.Error(getString(R.string.camera_permission_denied)))
            stopSelfCompletely()
            return
        }
        // The microphone is recorded whenever the permission is there, so it can be unmuted
        // live; it starts muted when switched off.
        var audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            intent.getBooleanExtra(EXTRA_AUDIO, true)
        val text = getString(R.string.notification_connecting, name)
        try {
            goForeground(text, audio)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground (microphone=$audio) failed", e)
            try {
                audio = false
                goForeground(text, false)
            } catch (e2: Exception) {
                Log.e(TAG, "startForeground failed", e2)
                CastState.post(CastState.Status.Error(getString(R.string.error_start)))
                stopSelfCompletely()
                return
            }
        }
        val s = Session(host, port, name, audio)
        session = s
        s.begin()
    }

    private fun goForeground(text: String, microphone: Boolean) {
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (microphone) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTIFICATION_ID, n, type)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(code: Int, act: String, icon: Int, label: Int): Notification.Action = Notification.Action.Builder(
            Icon.createWithResource(this, icon),
            getString(label),
            PendingIntent.getService(
                this,
                code,
                Intent(this, CameraService::class.java).setAction(act),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_camera)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(action(2, ACTION_SWITCH_CAMERA, R.drawable.ic_switch_camera, R.string.switch_camera))
            .addAction(action(1, ACTION_STOP, R.drawable.ic_stop, R.string.stop))
            .build()
    }

    private fun stopSelfCompletely() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** One sending session. All transitions run on the [control] thread. */
    private inner class Session(
        private val host: String,
        private val port: Int,
        private val name: String,
        private val audioEnabled: Boolean,
    ) : VideoEncoder.Sink, AudioEncoder.Sink, CameraCapture.Listener {
        @Volatile private var stopped = false
        @Volatile private var reconnecting = false
        @Volatile private var connection: Connection? = null
        @Volatile private var video: VideoEncoder? = null
        @Volatile private var audio: AudioEncoder? = null
        private var cameraAcquired = false
        @Volatile private var videoInfo = ""
        @Volatile private var audioNote = ""
        @Volatile private var cameraNote = ""
        @Volatile private var receiverLabel = name
        private var wakeLock: PowerManager.WakeLock? = null

        @SuppressLint("WakelockTimeout") // held exactly as long as the session; released in stopNow()
        fun begin() {
            // The camera keeps sending with the screen off; keep the CPU awake for it.
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VcastCamera:send").apply {
                setReferenceCounted(false)
                acquire()
            }
            CastState.post(CastState.Status.Connecting(name))
            control.execute { connectAndStart() }
        }

        private fun connectAndStart() {
            if (stopped) return
            LocalNetwork.keepOnLocalNetwork(this@CameraService)
            val conn = newConnection()
            connection = conn
            try {
                conn.connect(hello())
            } catch (e: IOException) {
                Log.w(TAG, "connect failed", e)
                stopNow(describeConnectError(e))
                return
            }
            if (stopped) {
                conn.close()
                return
            }
            if (conn.receiverName.isNotBlank()) receiverLabel = conn.receiverName
            val castingText = getString(R.string.notification_casting, receiverLabel)
            main.post { if (!stopped) updateNotification(castingText) }

            CameraEngine.addListener(this)
            val cam = try {
                cameraAcquired = true
                CameraEngine.acquire(this@CameraService, CameraEngine.USER_CAST)
            } catch (e: Exception) {
                Log.e(TAG, "camera start", e)
                stopNow(getString(R.string.error_camera_open, e.message ?: e.javaClass.simpleName))
                return
            }
            cameraNote = getString(if (Prefs.front(this@CameraService)) R.string.front_camera else R.string.back_camera)
            val size = cam.currentSize() ?: run {
                stopNow(getString(R.string.error_camera_open, "no picture size"))
                return
            }
            val settings = Prefs.cameraSettings(this@CameraService)
            val v = VideoEncoder(
                CameraEngine.EncoderTarget(cam),
                cam.maxLongSide,
                cam.fps,
                this,
                settings.bitrateMbps * 1_000_000,
            )
            video = v
            try {
                v.start(size.first, size.second)
            } catch (e: Exception) {
                Log.e(TAG, "video start", e)
                stopNow("Could not start the video encoder: ${e.message}")
                return
            }
            // The device may have turned while the encoder was being created.
            cam.currentSize()?.let { v.onSourceSizeChanged(it.first, it.second) }
            v.requestSyncFrame()
            if (audioEnabled) {
                val a = AudioEncoder(AudioEncoder.microphone(), this)
                a.muted = !Prefs.audio(this@CameraService)
                audio = a
                a.start()
            }
            publishCasting(null)
        }

        /** A connection whose events count only while it is the session's current one. */
        private fun newConnection(): Connection {
            lateinit var conn: Connection
            conn = Connection(
                host,
                port,
                object : Connection.Listener {
                    override fun onSyncFrameNeeded() {
                        if (connection === conn) video?.requestSyncFrame()
                    }

                    override fun onClosed(error: String?) {
                        if (error != null && connection === conn) connectionLost(error)
                    }

                    override fun onStats(stats: Connection.Stats) {
                        if (connection === conn) publishCasting(stats)
                    }
                },
            )
            return conn
        }

        /**
         * The receiver went away (Wi-Fi dropped, hotspot reconnecting, PC asleep...): keep the
         * camera and encoders running and reconnect for up to [RECONNECT_MS]; frames are
         * dropped meanwhile. Any thread.
         */
        private fun connectionLost(error: String) {
            try {
                control.execute {
                    if (stopped || reconnecting) return@execute
                    if (video == null) {
                        stopNow(error) // lost before sending started
                        return@execute
                    }
                    Log.w(TAG, "connection lost ($error); reconnecting")
                    reconnecting = true
                    connection = null
                    publishCasting(null)
                    scheduleReconnect(System.currentTimeMillis() + RECONNECT_MS, error)
                }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                // service destroyed
            }
        }

        private fun scheduleReconnect(deadline: Long, error: String) {
            main.postDelayed({
                try {
                    control.execute { reconnect(deadline, error) }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    // service destroyed
                }
            }, RECONNECT_INTERVAL_MS)
        }

        private fun reconnect(deadline: Long, error: String) {
            if (stopped) return
            // The network may have changed (Wi-Fi back without internet, hotspot): choose again.
            LocalNetwork.keepOnLocalNetwork(this@CameraService)
            val conn = newConnection()
            try {
                conn.connect(hello(), 3000)
            } catch (e: IOException) {
                Log.d(TAG, "reconnect failed: ${e.message}")
                if (System.currentTimeMillis() >= deadline) stopNow(error) else scheduleReconnect(deadline, error)
                return
            }
            if (stopped) {
                conn.close()
                return
            }
            Log.i(TAG, "reconnected")
            connection = conn
            reconnecting = false
            // The receiver starts a new stream: config + keyframe, audio config.
            video?.restartStream()
            audio?.restartStream()
            publishCasting(null)
        }

        /** Live microphone mute (only when the session records the microphone). */
        fun setMicOn(on: Boolean) {
            audio?.muted = !on
            publishCasting(null)
        }

        private fun describeConnectError(e: IOException): String {
            val msg = e.message ?: e.javaClass.simpleName
            return when {
                msg.contains("refused", true) -> "Could not connect to $host:$port (is OBS running with a Vcast Receiver source?)"
                msg.contains("timed out", true) || msg.contains("timeout", true) ->
                    "No answer from $host:$port (same Wi-Fi? firewall?)"
                else -> "Could not connect to $host:$port: $msg"
            }
        }

        private fun hello(): ByteArray {
            val device = (Build.MANUFACTURER.replaceFirstChar { it.titlecase(Locale.ROOT) } + " " + Build.MODEL + " camera").trim()
            return Protocol.helloPayload(device, "Android " + Build.VERSION.RELEASE, BuildConfig.VERSION_NAME)
        }

        private fun publishCasting(stats: Connection.Stats?) {
            if (stopped || video == null) return
            if (reconnecting) {
                CastState.post(CastState.Status.Casting(receiverLabel, getString(R.string.reconnecting)))
                return
            }
            val parts = ArrayList<String>()
            if (videoInfo.isNotEmpty()) parts.add(videoInfo)
            if (stats != null) {
                parts.add(String.format(Locale.ROOT, "%.1f Mbit/s", stats.bitsPerSecond / 1e6))
                if (stats.droppedVideoFrames > 0) parts.add("${stats.droppedVideoFrames} frames dropped")
            }
            if (cameraNote.isNotEmpty()) parts.add(cameraNote)
            val a = audio
            when {
                audioNote.isNotEmpty() -> parts.add(audioNote)
                a == null || a.muted -> parts.add("mic off")
            }
            CastState.post(CastState.Status.Casting(receiverLabel, parts.joinToString(" · ")))
        }

        /** Stops the session from any thread. [error] null means stopped by the user. */
        fun stop(error: String?, replaced: Boolean = false) {
            if (stopped) return
            try {
                control.execute { stopNow(error, replaced) }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                stopNow(error, replaced) // service already destroyed
            }
        }

        private fun stopNow(error: String?, replaced: Boolean = false) {
            if (stopped) return
            stopped = true
            Log.i(TAG, "stopping: ${error ?: "by user"}")
            video?.stop() // detaches the encoder surface from the camera
            CameraEngine.removeListener(this)
            if (cameraAcquired) CameraEngine.release(CameraEngine.USER_CAST) // closes it unless the preview uses it
            audio?.stop()
            connection?.close()
            try {
                wakeLock?.release()
            } catch (e: Exception) {
                Log.w(TAG, "wake lock release", e)
            }
            wakeLock = null
            main.post {
                if (session === this) session = null
                if (!replaced) {
                    CastState.post(if (error == null) CastState.Status.Idle("Stopped") else CastState.Status.Error(error))
                    if (session == null) stopSelfCompletely()
                }
            }
        }

        // CameraCapture.Listener (via CameraEngine)
        override fun onSourceSizeChanged(width: Int, height: Int) {
            video?.onSourceSizeChanged(width, height)
        }

        override fun onCameraError(message: String) {
            stop(message)
        }

        override fun onCameraChanged(front: Boolean) {
            cameraNote = getString(if (front) R.string.front_camera else R.string.back_camera)
            publishCasting(null)
        }

        override fun onSettingsChanged(settings: CameraSettings) {
            video?.setBitrate(settings.bitrateMbps * 1_000_000)
        }

        // VideoEncoder.Sink
        override fun onVideoFrame(type: Int, frame: ByteArray) {
            connection?.send(type, frame)
        }

        override fun onVideoInfo(width: Int, height: Int, fps: Int) {
            videoInfo = "${width}×$height · $fps fps"
            publishCasting(null)
        }

        override fun onVideoError(message: String) {
            stop(message)
        }

        // AudioEncoder.Sink
        override fun onAudioFrame(type: Int, frame: ByteArray) {
            connection?.send(type, frame)
        }

        override fun onAudioError(message: String) {
            audioNote = "no audio"
            Log.w(TAG, message)
        }
    }

    companion object {
        private const val TAG = "VcastCameraService"
        private const val CHANNEL_ID = "camera"
        private const val NOTIFICATION_ID = 1
        private const val RECONNECT_MS = 60_000L
        private const val RECONNECT_INTERVAL_MS = 2_000L

        const val ACTION_START = "com.vcast.camera.START"
        const val ACTION_STOP = "com.vcast.camera.STOP"
        const val ACTION_SWITCH_CAMERA = "com.vcast.camera.SWITCH_CAMERA"
        const val ACTION_MIC = "com.vcast.camera.MIC"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
        const val EXTRA_AUDIO = "audio"

        fun stop(context: Context) {
            context.startService(Intent(context, CameraService::class.java).setAction(ACTION_STOP))
        }

        /** Mutes / unmutes the microphone of a running session. */
        fun setMic(context: Context, on: Boolean) {
            context.startService(Intent(context, CameraService::class.java).setAction(ACTION_MIC).putExtra(EXTRA_AUDIO, on))
        }
    }
}
