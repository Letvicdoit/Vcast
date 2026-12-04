package com.vcast.tv.dlna

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * SSDP (UPnP discovery) responder: answers M-SEARCH requests and announces the device with
 * NOTIFY ssdp:alive / ssdp:byebye. Plain JVM code; on Android the caller must hold a
 * WifiManager.MulticastLock while this runs, or the Wi-Fi driver drops multicast packets.
 */
class SsdpServer(
    /** "uuid:..." */
    private val udn: String,
    private val deviceType: String,
    private val serviceTypes: List<String>,
    /** Builds the description URL for a local IPv4 address, e.g. http://ip:port/description.xml. */
    private val locationFor: (String) -> String,
    private val port: Int = SSDP_PORT,
    /** Join the multicast group and send NOTIFYs (false for unicast-only unit tests). */
    private val multicast: Boolean = true,
    private val log: (String) -> Unit = {},
) {
    @Volatile private var socket: MulticastSocket? = null
    private var thread: Thread? = null
    private var scheduler: ScheduledExecutorService? = null

    /** Actual bound port (useful when [port] is 0 in tests). */
    val boundPort: Int get() = socket?.localPort ?: 0

    @Synchronized
    fun start() {
        if (socket != null) return
        val s = MulticastSocket(null as SocketAddress?)
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        s.soTimeout = 1000
        if (multicast) {
            s.timeToLive = 4
            joinGroup(s)
        }
        socket = s
        val sched = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "vcast-ssdp-tx").apply { isDaemon = true } }
        scheduler = sched
        thread = Thread({ receiveLoop(s) }, "vcast-ssdp").apply {
            isDaemon = true
            start()
        }
        if (multicast) {
            // A few announcements right away (UDP is lossy), then periodically.
            sched.schedule({ sendNotify(NTS_ALIVE) }, 100, TimeUnit.MILLISECONDS)
            sched.schedule({ sendNotify(NTS_ALIVE) }, 1500, TimeUnit.MILLISECONDS)
            sched.scheduleWithFixedDelay({ sendNotify(NTS_ALIVE) }, ALIVE_INTERVAL_S, ALIVE_INTERVAL_S, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    fun stop() {
        val s = socket ?: return
        socket = null
        scheduler?.shutdownNow()
        scheduler = null
        if (multicast) {
            sendNotify(NTS_BYEBYE)
        }
        s.close()
        thread?.join(1500)
        thread = null
    }

    /** Re-announces the device (e.g. after the network changed or the name was edited). */
    fun announce() {
        if (!multicast) return
        scheduler?.execute { sendNotify(NTS_ALIVE) }
    }

    private fun joinGroup(s: MulticastSocket) {
        val group = InetSocketAddress(InetAddress.getByName(SSDP_ADDRESS), port)
        var joined = 0
        for ((ni, _) in ipv4Interfaces()) {
            try {
                s.joinGroup(group, ni)
                joined++
            } catch (e: IOException) {
                log("SSDP join on ${ni.name} failed: ${e.message}")
            }
        }
        if (joined == 0) {
            try {
                @Suppress("DEPRECATION")
                s.joinGroup(InetAddress.getByName(SSDP_ADDRESS))
            } catch (e: IOException) {
                log("SSDP join failed: ${e.message}")
            }
        }
    }

    private fun receiveLoop(s: MulticastSocket) {
        val buf = ByteArray(4096)
        while (!s.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                break
            }
            val text = String(p.data, 0, p.length, StandardCharsets.UTF_8)
            val search = parseSearch(text) ?: continue
            val targets = matchingTargets(search.st)
            if (targets.isEmpty()) continue
            val from = p.socketAddress as? InetSocketAddress ?: continue
            val localIp = localAddressFor(from.address)
            val location = locationFor(localIp)
            // Unicast searches are answered at once; multicast ones after a random delay of up
            // to MX seconds (capped so senders with short timeouts, like OBS, always get it).
            val maxDelay = if (search.multicastTarget) (search.mx.coerceIn(0, 5) * 1000L).coerceAtMost(MAX_REPLY_DELAY_MS) else 0
            for ((i, t) in targets.withIndex()) {
                val delay = if (maxDelay > 0) Random.nextLong(maxDelay) else 0L
                val msg = buildSearchResponse(t.first, t.second, location).toByteArray(StandardCharsets.UTF_8)
                val send = Runnable {
                    try {
                        socket?.send(DatagramPacket(msg, msg.size, from))
                    } catch (e: IOException) {
                        log("SSDP reply failed: ${e.message}")
                    }
                }
                if (delay == 0L && i == 0) send.run() else scheduler?.schedule(send, delay + i * 5L, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun sendNotify(nts: String) {
        val group = InetSocketAddress(InetAddress.getByName(SSDP_ADDRESS), SSDP_PORT)
        try {
            MulticastSocket().use { tx ->
                tx.timeToLive = 4
                for ((ni, addr) in ipv4Interfaces()) {
                    try {
                        tx.networkInterface = ni
                        val location = locationFor(addr.hostAddress ?: continue)
                        for ((nt, usn) in allTargets()) {
                            val msg = buildNotify(nt, usn, location, nts).toByteArray(StandardCharsets.UTF_8)
                            tx.send(DatagramPacket(msg, msg.size, group))
                        }
                    } catch (e: IOException) {
                        log("SSDP notify on ${ni.name} failed: ${e.message}")
                    }
                }
            }
        } catch (e: IOException) {
            log("SSDP notify failed: ${e.message}")
        }
    }

    /** All (NT/ST, USN) pairs this device advertises. */
    fun allTargets(): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>()
        list.add(ROOT_DEVICE to "$udn::$ROOT_DEVICE")
        list.add(udn to udn)
        list.add(deviceType to "$udn::$deviceType")
        for (st in serviceTypes) list.add(st to "$udn::$st")
        return list
    }

    /** The (ST, USN) pairs to answer for a search target, honouring lower requested versions. */
    fun matchingTargets(st: String): List<Pair<String, String>> {
        if (st == "ssdp:all") return allTargets()
        if (st.equals(udn, ignoreCase = true)) return listOf(udn to udn)
        if (st == ROOT_DEVICE) return listOf(ROOT_DEVICE to "$udn::$ROOT_DEVICE")
        for (type in listOf(deviceType) + serviceTypes) {
            if (versionMatches(st, type)) return listOf(st to "$udn::$st")
        }
        return emptyList()
    }

    private fun buildSearchResponse(st: String, usn: String, location: String): String =
        "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=$MAX_AGE\r\n" +
            "DATE: ${httpDate()}\r\n" +
            "EXT:\r\n" +
            "LOCATION: $location\r\n" +
            "SERVER: ${HttpServer.SERVER_HEADER}\r\n" +
            "ST: $st\r\n" +
            "USN: $usn\r\n" +
            "BOOTID.UPNP.ORG: $bootId\r\n" +
            "CONFIGID.UPNP.ORG: 1\r\n" +
            "Content-Length: 0\r\n\r\n"

    private fun buildNotify(nt: String, usn: String, location: String, nts: String): String {
        val sb = StringBuilder()
        sb.append("NOTIFY * HTTP/1.1\r\n")
        sb.append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
        if (nts == NTS_ALIVE) {
            sb.append("CACHE-CONTROL: max-age=$MAX_AGE\r\n")
            sb.append("LOCATION: $location\r\n")
            sb.append("SERVER: ${HttpServer.SERVER_HEADER}\r\n")
        }
        sb.append("NT: $nt\r\n")
        sb.append("NTS: $nts\r\n")
        sb.append("USN: $usn\r\n")
        sb.append("BOOTID.UPNP.ORG: $bootId\r\n")
        sb.append("CONFIGID.UPNP.ORG: 1\r\n")
        sb.append("Content-Length: 0\r\n\r\n")
        return sb.toString()
    }

    private val bootId = (System.currentTimeMillis() / 1000).toInt()

    data class Search(val st: String, val mx: Int, val multicastTarget: Boolean)

    companion object {
        const val SSDP_ADDRESS = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val ROOT_DEVICE = "upnp:rootdevice"
        const val NTS_ALIVE = "ssdp:alive"
        const val NTS_BYEBYE = "ssdp:byebye"
        const val MAX_AGE = 1800
        const val ALIVE_INTERVAL_S = 120L
        const val MAX_REPLY_DELAY_MS = 500L

        /** Parses an M-SEARCH datagram; returns null for anything else (NOTIFYs, replies...). */
        fun parseSearch(text: String): Search? {
            val lines = text.split("\r\n", "\n")
            if (lines.isEmpty() || !lines[0].trim().startsWith("M-SEARCH", ignoreCase = true)) return null
            var st: String? = null
            var mx = 1
            var man: String? = null
            var host: String? = null
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim().uppercase(Locale.ROOT)
                val value = line.substring(colon + 1).trim()
                when (key) {
                    "ST" -> st = value
                    "MX" -> mx = value.toIntOrNull() ?: 1
                    "MAN" -> man = value
                    "HOST" -> host = value
                }
            }
            if (st.isNullOrEmpty()) return null
            if (man != null && !man.contains("ssdp:discover")) return null
            return Search(st, mx, host?.startsWith(SSDP_ADDRESS) ?: true)
        }

        /** "urn:...:AVTransport:1" matches our "urn:...:AVTransport:2"-style types of >= version. */
        fun versionMatches(requested: String, offered: String): Boolean {
            if (requested == offered) return true
            val rBase = requested.substringBeforeLast(':')
            val oBase = offered.substringBeforeLast(':')
            if (rBase != oBase || !rBase.startsWith("urn:")) return false
            val rv = requested.substringAfterLast(':').toIntOrNull() ?: return false
            val ov = offered.substringAfterLast(':').toIntOrNull() ?: return false
            return rv <= ov
        }

        /** The local IPv4 address used to reach [remote] (no packet is sent). */
        fun localAddressFor(remote: InetAddress): String {
            if (remote.isLoopbackAddress) return remote.hostAddress ?: "127.0.0.1"
            try {
                DatagramSocket().use { s ->
                    s.connect(remote, SSDP_PORT)
                    val a = s.localAddress
                    if (a is Inet4Address && !a.isAnyLocalAddress) return a.hostAddress!!
                }
            } catch (e: Exception) {
                // fall through
            }
            return primaryIpv4() ?: "127.0.0.1"
        }

        /** Up, non-loopback, multicast-capable interfaces with their first IPv4 address. */
        fun ipv4Interfaces(): List<Pair<NetworkInterface, Inet4Address>> {
            val out = ArrayList<Pair<NetworkInterface, Inet4Address>>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces() ?: return out) {
                    try {
                        if (!ni.isUp || ni.isLoopback || !ni.supportsMulticast()) continue
                    } catch (e: IOException) {
                        continue
                    }
                    val addr = ni.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull() ?: continue
                    out.add(ni to addr)
                }
            } catch (e: Exception) {
                // no interfaces
            }
            // Prefer Wi-Fi / Ethernet over tunnels and virtual adapters.
            return out.sortedBy { (ni, _) ->
                val n = ni.name.lowercase(Locale.ROOT)
                when {
                    n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("en") || n.startsWith("wl") -> 0
                    n.startsWith("tun") || n.startsWith("rmnet") || n.startsWith("ppp") -> 2
                    else -> 1
                }
            }
        }

        /** Best guess of this device's LAN address, for display and as a fallback. */
        fun primaryIpv4(): String? {
            val list = ipv4Interfaces()
            return (list.firstOrNull { it.second.isSiteLocalAddress } ?: list.firstOrNull())?.second?.hostAddress
        }

        fun httpDate(): String {
            val f = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            f.timeZone = TimeZone.getTimeZone("GMT")
            return f.format(Date())
        }
    }
}
