package com.vcast.sender.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log

/**
 * Keeps Vcast's traffic on the local Wi-Fi when that Wi-Fi has no internet.
 *
 * When the Wi-Fi has no internet access (a phone hotspot without data, a router with no
 * uplink, an offline venue network) and mobile data is on, Android sends app traffic over
 * mobile data, so OBS on that Wi-Fi can't be found or reached. Vcast only ever talks to
 * devices on the local network, so in that case it binds the app to the Wi-Fi network.
 * When this phone is itself the hotspot, nothing needs to change: Android always routes
 * hotspot clients locally.
 */
object LocalNetwork {
    private const val TAG = "VcastLocalNetwork"

    /**
     * Call before creating sockets for discovery or casting (Android applies the choice to
     * sockets created afterwards). Cheap; safe to call every few seconds. Returns true when
     * the network changed, so open sockets should be recreated.
     */
    @Synchronized
    fun keepOnLocalNetwork(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        try {
            val target = offlineWifi(cm)
            if (cm.boundNetworkForProcess != target) {
                val ok = cm.bindProcessToNetwork(target)
                Log.i(TAG, if (target != null) "Wi-Fi has no internet: keeping Vcast on Wi-Fi ($ok)" else "using the default network")
                return ok
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not choose the network", e)
        }
        return false
    }

    /** The Wi-Fi / Ethernet network when it is connected but not the default (no internet). */
    private fun offlineWifi(cm: ConnectivityManager): Network? {
        val active = cm.activeNetwork
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            ) {
                continue
            }
            if (n == active) return null // traffic already goes over it
            return n
        }
        return null
    }
}
