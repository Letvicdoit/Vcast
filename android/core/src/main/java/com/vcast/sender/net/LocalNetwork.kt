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

    /** How this phone reaches the receivers (for the UI). */
    enum class Kind {
        /** Wi-Fi with internet (normal). */
        WIFI,

        /** Wi-Fi without internet (Vcast is kept on it even with mobile data on). */
        WIFI_NO_INTERNET,

        ETHERNET,

        /** This phone is the hotspot (or USB / Bluetooth tethering) the PC joined. */
        HOTSPOT,

        /** Only mobile data: OBS is probably not reachable. */
        MOBILE_ONLY,

        NONE,
    }

    /**
     * Pure classification behind [describe]: Wi-Fi / Ethernet client first (it is what Vcast
     * uses), else the phone's own hotspot, else mobile data or nothing.
     */
    fun classify(
        wifi: Boolean,
        wifiHasInternet: Boolean,
        ethernet: Boolean,
        hotspot: Boolean,
        mobile: Boolean,
    ): Kind = when {
        wifi -> if (wifiHasInternet) Kind.WIFI else Kind.WIFI_NO_INTERNET
        ethernet -> Kind.ETHERNET
        hotspot -> Kind.HOTSPOT
        mobile -> Kind.MOBILE_ONLY
        else -> Kind.NONE
    }

    /**
     * True for the interfaces Android uses when this phone shares its connection: the Wi-Fi
     * hotspot (ap0, swlan0, softap0, or any wlan that is not the Wi-Fi client
     * [wifiClientInterface], e.g. wlan1), USB (rndis0, usb0, ncm0) and Bluetooth (bt-pan) tethering.
     */
    fun isTetherInterface(name: String, wifiClientInterface: String?): Boolean {
        val n = name.lowercase()
        if (n == wifiClientInterface?.lowercase()) return false
        return n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") ||
            n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm") || n.startsWith("bt-pan") ||
            n.startsWith("wlan") // a wlan with an address that is not the Wi-Fi client: the hotspot
    }

    /** Which network Vcast uses right now. Cheap enough to call every few seconds. */
    fun describe(context: Context): Kind {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return Kind.NONE
        var wifi = false
        var wifiInternet = false
        var ethernet = false
        var mobile = false
        var wifiIface: String? = null
        try {
            @Suppress("DEPRECATION")
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                        wifi = true
                        wifiInternet = wifiInternet || validated
                        wifiIface = cm.getLinkProperties(n)?.interfaceName ?: wifiIface
                    }
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ethernet = true
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> mobile = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "network state", e)
        }
        val hotspot = Discovery.interfaceInfos().any { ni ->
            ni.up && !ni.loopback && ni.addresses.isNotEmpty() && isTetherInterface(ni.name, wifiIface)
        }
        return classify(wifi, wifiInternet, ethernet, hotspot, mobile)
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
