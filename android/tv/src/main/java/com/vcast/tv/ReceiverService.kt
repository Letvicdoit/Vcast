package com.vcast.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.vcast.tv.dlna.SsdpServer

/**
 * Foreground service that keeps the TV discoverable (DLNA renderer + Vcast phone receiver)
 * while the app is open or in the background, and brings the player to the front when a
 * cast arrives.
 */
class ReceiverService : Service() {
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastAddresses: String = ""
    private val restartRenderer = Runnable { CastHub.networkChanged() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CastHub.init(application)
        createChannels(this)
        goForeground()
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        try {
            multicastLock = wifi?.createMulticastLock("vcast-tv")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            @Suppress("DEPRECATION")
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "vcast-tv")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "wifi locks", e)
        }
        CastHub.startReceivers(this, Prefs(this), ::launch)
        lastAddresses = addresses()
        watchNetwork()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        CastHub.main.removeCallbacks(restartRenderer)
        networkCallback?.let {
            try {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
            } catch (e: Exception) {
                // ignore
            }
        }
        CastHub.stopReceivers()
        multicastLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun goForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_cast)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text, Prefs(this).name))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_SERVICE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_SERVICE_ID, n)
        }
    }

    /** Opens the player / mirror screen. Background activity starts may be blocked, so a
     *  high-priority notification (with a full-screen intent) backs it up. */
    private fun launch(intent: Intent) {
        val background = !CastHub.inForeground
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "startActivity failed", e)
        }
        if (background) {
            val pi = PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            @Suppress("DEPRECATION")
            val n = builder(this, CHANNEL_CAST)
                .setSmallIcon(R.drawable.ic_stat_cast)
                .setContentTitle(getString(R.string.cast_arrived_title))
                .setContentText(getString(R.string.cast_arrived_text))
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_CALL)
                .build()
            try {
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_CAST_ID, n)
            } catch (e: SecurityException) {
                Log.w(TAG, "notification", e)
            }
        }
    }

    private fun watchNetwork() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = check()
            override fun onLost(network: Network) = check()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = check()

            private fun check() {
                CastHub.main.post {
                    val now = addresses()
                    if (now != lastAddresses) {
                        lastAddresses = now
                        // Debounced: re-join multicast / re-announce on the new network.
                        CastHub.main.removeCallbacks(restartRenderer)
                        CastHub.main.postDelayed(restartRenderer, 2000)
                    }
                }
            }
        }
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
            networkCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "network callback", e)
        }
    }

    private fun addresses(): String = SsdpServer.ipv4Interfaces().joinToString(",") { it.second.hostAddress ?: "" }

    companion object {
        private const val TAG = "VcastTV"
        const val ACTION_STOP = "com.vcast.tv.STOP"
        private const val CHANNEL_SERVICE = "receiver"
        private const val CHANNEL_CAST = "cast"
        private const val NOTIFICATION_SERVICE_ID = 1
        private const val NOTIFICATION_CAST_ID = 2

        fun start(context: Context) {
            val i = Intent(context, ReceiverService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
            } catch (e: Exception) {
                Log.w(TAG, "could not start the receiver service", e)
            }
        }

        fun cancelCastNotification(context: Context) {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_CAST_ID)
        }

        private fun createChannels(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW),
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_CAST, context.getString(R.string.channel_cast), NotificationManager.IMPORTANCE_HIGH),
            )
        }

        @Suppress("DEPRECATION")
        private fun builder(context: Context, channel: String): Notification.Builder =
            if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel) else Notification.Builder(context)
    }
}
