package com.vcast.sender.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.vcast.sender.protocol.Protocol
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** A receiver found on the network. */
data class Receiver(val name: String, val address: String, val port: Int) {
    val key: String get() = "$address:$port"
}

/**
 * Finds Vcast receivers: broadcasts `VCAST?\n` to UDP 48689 every [INTERVAL_MS] and collects
 * the `VCAST!\n{json}` answers. Results are delivered on the main thread.
 */
class Discovery(context: Context, private val onUpdate: (List<Receiver>) -> Unit) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var worker: Worker? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private class Worker {
        @Volatile var running = true
        @Volatile var socket: DatagramSocket? = null
    }

    fun start() {
        if (worker != null) return
        val w = Worker()
        worker = w
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        multicastLock = wifi?.createMulticastLock("vcast-discovery")?.apply {
            setReferenceCounted(false)
            try {
                acquire()
            } catch (e: RuntimeException) {
                Log.w(TAG, "multicast lock", e)
            }
        }
        Thread({ run(w) }, "vcast-discovery").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        val w = worker ?: return
        worker = null
        w.running = false
        w.socket?.close()
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
    }

    private fun run(w: Worker) {
        val found = LinkedHashMap<String, Pair<Receiver, Long>>()
        var lastPublished: List<Receiver>? = null
        try {
            while (w.running) {
                LocalNetwork.keepOnLocalNetwork(appContext)
                DatagramSocket().use { s -> discover(w, s, found, lastPublished).also { lastPublished = it } }
            }
        } catch (e: Exception) {
            if (w.running) Log.w(TAG, "discovery stopped", e)
        }
    }

    /** Runs discovery rounds on [s] until stopped or the network choice changes. */
    private fun discover(
        w: Worker,
        s: DatagramSocket,
        found: LinkedHashMap<String, Pair<Receiver, Long>>,
        published: List<Receiver>?,
    ): List<Receiver>? {
        var lastPublished = published
        w.socket = s
        if (!w.running) return lastPublished
        s.broadcast = true
        s.soTimeout = 250
        val buf = ByteArray(2048)
        while (w.running) {
            sendQueries(s)
            val roundEnd = System.currentTimeMillis() + INTERVAL_MS
            while (w.running && System.currentTimeMillis() < roundEnd) {
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val reply = Protocol.parseDiscoveryReply(p.data, p.length) ?: continue
                val addr = p.address.hostAddress ?: continue
                val r = Receiver(reply.name, addr, reply.port)
                found[r.key] = r to System.currentTimeMillis()
                lastPublished = publish(w, found, lastPublished)
            }
            val cutoff = System.currentTimeMillis() - EXPIRE_MS
            found.entries.removeAll { it.value.second < cutoff }
            lastPublished = publish(w, found, lastPublished)
            // Wi-Fi gained or lost internet: start again with a socket on the right network.
            if (LocalNetwork.keepOnLocalNetwork(appContext)) return lastPublished
        }
        return lastPublished
    }

    private fun publish(w: Worker, found: Map<String, Pair<Receiver, Long>>, last: List<Receiver>?): List<Receiver> {
        val list = found.values.map { it.first }.sortedBy { it.name.lowercase() + it.key }
        if (list != last) main.post { if (w.running) onUpdate(list) }
        return list
    }

    /**
     * Blocking one-shot check that [target] is answering discovery. Asks it directly and by
     * broadcast; returns the receiver as it answered (address/port may have changed when the
     * PC got a new IP but kept its name), or null after [timeoutMs].
     */
    fun probe(target: Receiver, timeoutMs: Long = 1500): Receiver? {
        var byName: Receiver? = null
        LocalNetwork.keepOnLocalNetwork(appContext)
        try {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 150
                val direct = try {
                    InetAddress.getByName(target.address)
                } catch (e: Exception) {
                    null
                }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + timeoutMs
                var nextSend = 0L
                while (System.currentTimeMillis() < deadline) {
                    if (System.currentTimeMillis() >= nextSend) {
                        nextSend = System.currentTimeMillis() + 500
                        if (direct != null) {
                            try {
                                val q = Protocol.DISCOVERY_QUERY
                                s.send(DatagramPacket(q, q.size, direct, Protocol.DISCOVERY_PORT))
                            } catch (e: Exception) {
                                Log.d(TAG, "probe ${target.address}: ${e.message}")
                            }
                        }
                        sendQueries(s)
                    }
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val reply = Protocol.parseDiscoveryReply(p.data, p.length) ?: continue
                    val r = Receiver(reply.name, p.address.hostAddress ?: continue, reply.port)
                    if (r.key == target.key || (direct != null && p.address == direct && r.port == target.port)) return r
                    if (r.name == target.name && target.name != target.address) byName = r
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "probe failed", e)
        }
        return byName
    }

    private fun sendQueries(s: DatagramSocket) {
        val targets = LinkedHashSet<InetAddress>()
        targets.addAll(networkBroadcasts())
        // Every up, non-loopback IPv4 interface (wlan0, the phone's own hotspot ap0 / swlan0 /
        // wlan1, USB tethering rndis0, ...) plus the limited broadcast.
        targets.addAll(broadcastTargets(interfaceInfos()))
        for (t in targets) {
            try {
                val q = Protocol.DISCOVERY_QUERY
                s.send(DatagramPacket(q, q.size, t, Protocol.DISCOVERY_PORT))
            } catch (e: Exception) {
                // e.g. ENETUNREACH on an interface that just went away
                Log.d(TAG, "query to $t failed: ${e.message}")
            }
        }
    }

    /** Directed broadcast addresses of the Wi-Fi / Ethernet networks Android knows about. */
    private fun networkBroadcasts(): Set<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            try {
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks.toMutableList()
                cm.activeNetwork?.let { if (it !in networks) networks.add(0, it) }
                for (n in networks) {
                    val caps = cm.getNetworkCapabilities(n) ?: continue
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    ) {
                        continue
                    }
                    val lp = cm.getLinkProperties(n) ?: continue
                    for (la in lp.linkAddresses) {
                        val a = la.address as? Inet4Address ?: continue
                        broadcastOf(a, la.prefixLength)?.let { result.add(it) }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "link properties", e)
            }
        }
        return result
    }

    companion object {
        private const val TAG = "VcastDiscovery"
        const val INTERVAL_MS = 2000L
        const val EXPIRE_MS = 7000L

        /** One IPv4 address of a network interface (see [broadcastTargets]). */
        data class InterfaceAddress4(val address: Inet4Address, val prefix: Int, val broadcast: InetAddress?)

        data class InterfaceInfo(
            val name: String,
            val up: Boolean,
            val loopback: Boolean,
            val addresses: List<InterfaceAddress4>,
        )

        /** The device's interfaces as [InterfaceInfo] (empty on failure). */
        fun interfaceInfos(): List<InterfaceInfo> = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map { ni ->
                InterfaceInfo(
                    ni.name ?: "",
                    try {
                        ni.isUp
                    } catch (e: Exception) {
                        false
                    },
                    try {
                        ni.isLoopback
                    } catch (e: Exception) {
                        true
                    },
                    ni.interfaceAddresses.mapNotNull { ia ->
                        (ia.address as? Inet4Address)?.let { InterfaceAddress4(it, ia.networkPrefixLength.toInt(), ia.broadcast) }
                    },
                )
            }
        } catch (e: Exception) {
            Log.d(TAG, "interfaces", e)
            emptyList()
        }

        /**
         * Where discovery queries go: 255.255.255.255 first, then the broadcast address of
         * every up, non-loopback interface with IPv4 (the reported one, else computed from the
         * prefix), without duplicates. Covers the phone's own hotspot, which is not a network
         * Android's ConnectivityManager lists.
         */
        fun broadcastTargets(interfaces: List<InterfaceInfo>): List<InetAddress> {
            val out = LinkedHashSet<InetAddress>()
            out.add(InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1)))
            for (ni in interfaces) {
                if (!ni.up || ni.loopback) continue
                for (a in ni.addresses) {
                    if (a.address.isLoopbackAddress || a.address.isLinkLocalAddress) continue
                    val b = a.broadcast ?: broadcastOf(a.address, a.prefix) ?: continue
                    out.add(b)
                }
            }
            return out.toList()
        }

        fun broadcastOf(a: Inet4Address, prefix: Int): InetAddress? {
            if (prefix !in 1..30) return null
            val ip = Protocol.getInt(a.address, 0)
            val mask = -1 shl (32 - prefix)
            val b = ByteArray(4)
            Protocol.putInt(b, 0, (ip and mask) or mask.inv())
            return InetAddress.getByAddress(b)
        }
    }
}
