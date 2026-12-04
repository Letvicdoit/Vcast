package com.vcast.tv.vcast

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * Receives the Vcast phone app's screen mirror, like the OBS "Vcast Receiver" source
 * (src/receiver/app-ingest.cpp): answers `VCAST?` discovery on UDP 48689 and accepts the TCP
 * stream on 48690 (or the next free port). One sender at a time; a new sender replaces the
 * current one. Plain JVM code.
 */
class VcastReceiver(
    private val nameProvider: () -> String,
    private val listener: Listener,
    private val preferredPort: Int = VcastProtocol.STREAM_PORT,
    private val discoveryPort: Int = VcastProtocol.DISCOVERY_PORT,
    private val log: (String) -> Unit = {},
) {
    interface Listener {
        fun onSessionStarted(session: Long, peer: String)
        fun onDeviceName(session: Long, name: String) {}
        fun onFrame(session: Long, frame: VcastProtocol.Frame)
        fun onSessionEnded(session: Long)
    }

    @Volatile private var server: ServerSocket? = null
    @Volatile private var udp: DatagramSocket? = null
    private val nextSession = AtomicLong(1)
    private val lock = Any()
    private var activeSession = 0L
    private var activeSocket: Socket? = null

    val port: Int get() = server?.localPort ?: 0
    val discoveryBoundPort: Int get() = udp?.localPort ?: 0

    @Synchronized
    fun start() {
        if (server != null) return
        var ss: ServerSocket? = null
        val ports = if (preferredPort == 0) listOf(0) else (preferredPort until preferredPort + 10).toList()
        for (p in ports) {
            try {
                ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(p), 4)
                }
                break
            } catch (e: IOException) {
                // next
            }
        }
        val s = ss ?: throw IOException("could not open a TCP port for the Vcast app")
        server = s
        Thread({ acceptLoop(s) }, "vcast-ingest-accept").apply {
            isDaemon = true
            start()
        }
        try {
            val d = DatagramSocket(null as java.net.SocketAddress?)
            d.reuseAddress = true
            d.broadcast = true
            d.bind(InetSocketAddress(discoveryPort))
            d.soTimeout = 1000
            udp = d
            Thread({ discoveryLoop(d) }, "vcast-ingest-discovery").apply {
                isDaemon = true
                start()
            }
        } catch (e: IOException) {
            log("Vcast discovery unavailable on UDP $discoveryPort: ${e.message}")
        }
        log("Vcast app receiver on TCP ${s.localPort}")
    }

    @Synchronized
    fun stop() {
        server?.close()
        server = null
        udp?.close()
        udp = null
        disconnect()
    }

    /** Ends the current phone session, if any. */
    fun disconnect() {
        val s = synchronized(lock) {
            activeSession = 0
            activeSocket.also { activeSocket = null }
        }
        closeQuietly(s)
    }

    val hasSession: Boolean get() = synchronized(lock) { activeSession != 0L }

    private fun discoveryLoop(d: DatagramSocket) {
        val buf = ByteArray(512)
        while (!d.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                d.receive(p)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                break
            }
            if (!VcastProtocol.isDiscoveryQuery(p.data, p.length)) continue
            val reply = VcastProtocol.discoveryReply(nameProvider(), port)
            try {
                d.send(DatagramPacket(reply, reply.size, p.socketAddress))
            } catch (e: IOException) {
                log("discovery reply failed: ${e.message}")
            }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try {
                ss.accept()
            } catch (e: IOException) {
                break
            }
            Thread({ handle(s) }, "vcast-ingest").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(sock: Socket) {
        var session = 0L
        try {
            sock.tcpNoDelay = true
            sock.soTimeout = VcastProtocol.IDLE_TIMEOUT_MS
            sock.receiveBufferSize = 512 * 1024
            val input = sock.getInputStream().buffered(256 * 1024)
            val out = sock.getOutputStream()
            val magic = ByteArray(8)
            if (!VcastProtocol.readFully(input, magic, 8, allowEof = true) || !magic.contentEquals(VcastProtocol.HANDSHAKE)) {
                out.write(VcastProtocol.HANDSHAKE_ERR)
                out.flush()
                return
            }
            out.write(VcastProtocol.handshakeOk(nameProvider()))
            out.flush()

            val peer = sock.inetAddress?.hostAddress ?: "?"
            session = nextSession.getAndIncrement()
            val previous = synchronized(lock) {
                val old = activeSocket
                activeSession = session
                activeSocket = sock
                old
            }
            closeQuietly(previous) // a new sender replaces the current one
            log("Vcast app connected from $peer")
            listener.onSessionStarted(session, peer)

            val reader = VcastProtocol.FrameReader(input)
            while (isActive(session)) {
                val frame = reader.read() ?: break
                if (!isActive(session)) break
                when (frame.type) {
                    VcastProtocol.TYPE_BYE -> break
                    VcastProtocol.TYPE_PING -> {}
                    VcastProtocol.TYPE_HELLO -> VcastProtocol.helloDevice(frame.payload)?.let { listener.onDeviceName(session, it) }
                    else -> listener.onFrame(session, frame)
                }
            }
        } catch (e: IOException) {
            // disconnect, idle timeout or replaced
        } finally {
            closeQuietly(sock)
            if (session != 0L) {
                synchronized(lock) {
                    if (activeSession == session) {
                        activeSession = 0
                        activeSocket = null
                    }
                }
                log("Vcast app session $session ended")
                listener.onSessionEnded(session)
            }
        }
    }

    fun isActive(session: Long): Boolean = synchronized(lock) { activeSession == session }

    private fun closeQuietly(s: Socket?) {
        try {
            s?.close()
        } catch (e: IOException) {
            // ignore
        }
    }
}
