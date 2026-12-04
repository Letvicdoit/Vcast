package com.vcast.tv.vcast

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Talks to the receiver exactly like the Vcast phone app (android/app: Discovery.kt,
 * Connection.kt, Protocol.kt): `VCAST?\n` discovery, `VCAST/1\n` handshake, 13-byte frames.
 */
class VcastReceiverTest {
    private val events = LinkedBlockingQueue<String>()
    private val frames = LinkedBlockingQueue<VcastProtocol.Frame>()
    private lateinit var receiver: VcastReceiver

    private val listener = object : VcastReceiver.Listener {
        override fun onSessionStarted(session: Long, peer: String) {
            events.add("start $session $peer")
        }

        override fun onDeviceName(session: Long, name: String) {
            events.add("device $session $name")
        }

        override fun onFrame(session: Long, frame: VcastProtocol.Frame) {
            frames.add(frame)
        }

        override fun onSessionEnded(session: Long) {
            events.add("end $session")
        }
    }

    @Before
    fun setUp() {
        receiver = VcastReceiver({ "Vcast TV (Test \"Box\")" }, listener, preferredPort = 0, discoveryPort = 0)
        receiver.start()
    }

    @After
    fun tearDown() {
        receiver.stop()
    }

    // The phone app's frame encoding (android/app Protocol.writeHeader / encodeFrame).
    private fun frame(type: Int, payload: ByteArray, pts: Long): ByteArray {
        val out = ByteArray(13 + payload.size)
        out[0] = type.toByte()
        for (i in 0 until 4) out[1 + i] = (payload.size ushr (24 - 8 * i)).toByte()
        for (i in 0 until 8) out[5 + i] = (pts ushr (56 - 8 * i)).toByte()
        System.arraycopy(payload, 0, out, 13, payload.size)
        return out
    }

    private fun readLine(input: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            b.write(c)
        }
        return b.toString("UTF-8")
    }

    private fun connect(): Socket {
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", receiver.port), 2000)
        s.soTimeout = 3000
        s.getOutputStream().write("VCAST/1\n".toByteArray())
        assertEquals("VCAST/1 OK Vcast TV (Test \"Box\")", readLine(s.getInputStream()))
        return s
    }

    @Test
    fun answersDiscoveryLikeObs() {
        DatagramSocket().use { s ->
            s.soTimeout = 2000
            val q = "VCAST?\n".toByteArray()
            s.send(DatagramPacket(q, q.size, InetAddress.getByName("127.0.0.1"), receiver.discoveryBoundPort))
            val buf = ByteArray(2048)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            val text = String(p.data, 0, p.length, Charsets.UTF_8)
            assertEquals("VCAST!\n{\"name\":\"Vcast TV (Test \\\"Box\\\")\",\"port\":${receiver.port},\"version\":1}", text)
            // Ignore anything that is not a query.
            val junk = "HELLO".toByteArray()
            s.send(DatagramPacket(junk, junk.size, InetAddress.getByName("127.0.0.1"), receiver.discoveryBoundPort))
        }
    }

    @Test
    fun receivesAPhoneStream() {
        val sps = "0000000167640028acd940780227e5c044000003000400000300f03c60c658".hexToBytes()
        val pps = "0000000168ebe3cb22c0".hexToBytes()
        val asc = byteArrayOf(0x11, 0x90.toByte())
        connect().use { s ->
            val out = s.getOutputStream()
            out.write(frame(0x01, "{\"device\":\"Pixel 8\",\"os\":\"Android 15\",\"app\":\"1.0.2\"}".toByteArray(), 0))
            out.write(frame(0x10, byteArrayOf(1) + sps + pps, 0))
            out.write(frame(0x12, byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3), 1000))
            out.write(frame(0x30, ByteArray(0), 1500))
            out.write(frame(0x20, byteArrayOf(1, 0, 0, 0xbb.toByte(), 0x80.toByte(), 2) + asc, 0))
            out.write(frame(0x21, byteArrayOf(9, 9, 9), 2000))
            out.write(frame(0x11, byteArrayOf(0, 0, 0, 1, 0x41, 7), 34_333))
            out.write(frame(0x31, ByteArray(0), 40_000))
            out.flush()

            assertTrue(events.poll(2, TimeUnit.SECONDS)!!.startsWith("start 1 127.0.0.1"))
            assertEquals("device 1 Pixel 8", events.poll(2, TimeUnit.SECONDS))
            val got = (0 until 5).map { frames.poll(2, TimeUnit.SECONDS)!! }
            assertEquals(listOf(0x10, 0x12, 0x20, 0x21, 0x11), got.map { it.type })
            assertEquals(34_333L, got[4].ptsUs)

            val vc = VcastProtocol.parseVideoConfig(got[0].payload)!!
            assertEquals(VcastProtocol.VIDEO_CODEC_H264, vc.codec)
            val nals = Nal.split(vc.parameterSets)
            assertEquals(listOf(7, 8), nals.map { Nal.h264Type(it) })
            assertArrayEquals(sps, nals[0])
            assertEquals(Nal.Size(1920, 1080), Nal.h264SpsSize(nals[0]))

            val ac = VcastProtocol.parseAudioConfig(got[2].payload)!!
            assertEquals(48000, ac.sampleRate)
            assertEquals(2, ac.channels)
            assertArrayEquals(asc, ac.asc)

            assertEquals("end 1", events.poll(2, TimeUnit.SECONDS))
            assertEquals(-1, s.getInputStream().read()) // BYE closes the connection
        }
    }

    @Test
    fun newSenderReplacesTheCurrentOne() {
        val first = connect()
        assertNotNull(events.poll(2, TimeUnit.SECONDS))
        val second = connect()
        assertTrue(events.poll(2, TimeUnit.SECONDS)!!.startsWith("start 2"))
        assertEquals("end 1", events.poll(2, TimeUnit.SECONDS))
        val closed = try {
            first.getInputStream().read() == -1
        } catch (e: IOException) {
            true
        }
        assertTrue("the replaced sender is disconnected", closed)
        assertTrue(receiver.isActive(2))
        receiver.disconnect()
        assertEquals("end 2", events.poll(2, TimeUnit.SECONDS))
        first.close()
        second.close()
    }

    @Test
    fun rejectsOtherProtocols() {
        Socket("127.0.0.1", receiver.port).use { s ->
            s.soTimeout = 3000
            s.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray())
            assertEquals("VCAST/1 ERR unsupported protocol", readLine(s.getInputStream()))
        }
        assertEquals(null, events.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun frameParsing() {
        val bytes = frame(0x11, byteArrayOf(1, 2, 3), -5) + frame(0x30, ByteArray(0), Long.MAX_VALUE)
        val r = VcastProtocol.FrameReader(ByteArrayInputStream(bytes))
        val a = r.read()!!
        assertEquals(0x11, a.type)
        assertEquals(-5L, a.ptsUs)
        assertArrayEquals(byteArrayOf(1, 2, 3), a.payload)
        val b = r.read()!!
        assertEquals(0x30, b.type)
        assertEquals(Long.MAX_VALUE, b.ptsUs)
        assertEquals(null, r.read())

        val huge = ByteArray(13).also { it[1] = 0x7f }
        try {
            VcastProtocol.FrameReader(ByteArrayInputStream(huge)).read()
            throw AssertionError("expected failure")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("bad frame length"))
        }
        try {
            VcastProtocol.FrameReader(ByteArrayInputStream(frame(0x11, byteArrayOf(1, 2, 3), 0).copyOf(14))).read()
            throw AssertionError("expected failure")
        } catch (e: IOException) {
            // truncated
        }
        assertEquals("Pixel \"8\"", VcastProtocol.helloDevice("{\"os\":\"x\",\"device\":\"Pixel \\\"8\\\"\"}".toByteArray()))
        assertEquals(null, VcastProtocol.helloDevice("{}".toByteArray()))
    }

    @Test
    fun spsSizes() {
        // Portrait phone stream (1080x2400) from libx264, High profile.
        val portrait = "0000000167640032acd94044012de5f0110000030001000003003c0f183196".hexToBytes()
        assertEquals(Nal.Size(1080, 2400), Nal.h264SpsSize(portrait))
        assertEquals(null, Nal.h264SpsSize("0000000168ebe3cb22c0".hexToBytes()))
        // 3-byte start codes are split too.
        val mixed = byteArrayOf(0, 0, 1, 0x67, 1, 0, 0, 0, 1, 0x68, 2)
        assertEquals(listOf(7, 8), Nal.split(mixed).map { Nal.h264Type(it) })
    }

    private fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
