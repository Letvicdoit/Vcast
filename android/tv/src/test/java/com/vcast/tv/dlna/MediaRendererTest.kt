package com.vcast.tv.dlna

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class MediaRendererTest {
    /** Stands in for the Android player: starts "playing" as soon as it is told to. */
    private class FakePlayer : MediaRenderer.Controller {
        lateinit var renderer: MediaRenderer
        val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
        @Volatile var lastMedia: MediaRenderer.Media? = null
        var seekable = false

        override fun onPlay(media: MediaRenderer.Media) {
            calls.add("play ${media.uri}")
            lastMedia = media
            renderer.reportState(MediaRenderer.TransportState.PLAYING, 0, -1, seekable)
        }

        override fun onResume() {
            calls.add("resume")
            renderer.reportState(MediaRenderer.TransportState.PLAYING)
        }

        override fun onPause() {
            calls.add("pause")
        }

        override fun onStop() {
            calls.add("stop")
        }

        override fun onSeek(positionMs: Long): Boolean {
            calls.add("seek $positionMs")
            return seekable
        }

        override fun onVolumeChanged(volume: Int, muted: Boolean) {
            calls.add("volume $volume $muted")
        }
    }

    private val udn = "uuid:6d3c2f5e-0000-4000-8000-0123456789ab"
    private lateinit var player: FakePlayer
    private lateinit var renderer: MediaRenderer
    private val client = ObsDlnaClient()
    private val streamUrl = "http://192.168.1.20:8090/stream.ts"

    @Before
    fun setUp() {
        player = FakePlayer()
        renderer = MediaRenderer(udn, "Living Room <TV> & Co", player, preferredHttpPort = 0, ssdpPort = 0, multicast = false)
        player.renderer = renderer
        renderer.start()
    }

    @After
    fun tearDown() {
        renderer.stop()
    }

    private fun discoverOne(): ObsDlnaClient.Device {
        val (devices, responses) = client.discover(1500, "127.0.0.1", renderer.ssdpBoundPort)
        assertEquals("one answer per search target", 2, responses.size)
        assertEquals(1, devices.size)
        return devices[0]
    }

    private fun transportState(d: ObsDlnaClient.Device): String {
        val r = client.soapCall(d, "GetTransportInfo", "<InstanceID>0</InstanceID>")
        assertEquals(200, r.status)
        return Xml.tagText(r.body, "CurrentTransportState")!!
    }

    @Test
    fun obsDiscoversDescribesPlaysAndStops() {
        val (devices, responses) = client.discover(1500, "127.0.0.1", renderer.ssdpBoundPort)
        // SSDP answers echo the requested ST, carry a LOCATION and our USN.
        val sts = responses.map { client.ssdpHeader(it, "ST") }.toSet()
        assertEquals(setOf("urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1"), sts)
        for (r in responses) {
            assertTrue(r.startsWith("HTTP/1.1 200 OK\r\n"))
            assertTrue(client.ssdpHeader(r, "USN").startsWith("$udn::"))
            assertEquals("http://127.0.0.1:${renderer.httpPort}/description.xml", client.ssdpHeader(r, "LOCATION"))
        }

        assertEquals(1, devices.size)
        val d = devices[0]
        assertEquals("Living Room <TV> & Co", d.name)
        assertEquals(udn, d.udn)
        assertEquals("Vcast TV", d.model)
        assertEquals("127.0.0.1", d.ip)
        assertEquals("urn:schemas-upnp-org:service:AVTransport:1", d.serviceType)
        assertEquals("http://127.0.0.1:${renderer.httpPort}/upnp/control/AVTransport", d.controlUrl)

        assertEquals("NO_MEDIA_PRESENT", transportState(d))

        val results = client.play(d, streamUrl, "OBS Program & more")
        assertEquals(listOf(200, 200), results.map { it.status })
        assertEquals("SetAVTransportURIResponse", Regex("<u:(\\w+)").find(results[0].body)!!.groupValues[1])
        assertEquals(listOf("play $streamUrl"), player.calls.toList())
        val media = player.lastMedia!!
        assertEquals("OBS Program & more", media.title)
        assertEquals("video/mp2t", media.mimeType)
        assertTrue(media.isLiveStream)
        assertFalse(media.isImage)

        assertEquals("PLAYING", transportState(d))
        assertEquals(streamUrl, renderer.currentMedia!!.uri)

        val info = client.soapCall(d, "GetMediaInfo", "<InstanceID>0</InstanceID>")
        assertEquals(200, info.status)
        assertEquals(streamUrl, Xml.tagText(info.body, "CurrentURI"))
        assertTrue(Xml.tagText(info.body, "CurrentURIMetaData")!!.contains("<dc:title>OBS Program &amp; more</dc:title>"))

        val pos = client.soapCall(d, "GetPositionInfo", "<InstanceID>0</InstanceID>")
        assertEquals(streamUrl, Xml.tagText(pos.body, "TrackURI"))
        assertEquals("00:00:00", Xml.tagText(pos.body, "RelTime"))

        val stop = client.stop(d)
        assertEquals(200, stop.status)
        assertEquals("stop", player.calls.last())
        assertEquals("STOPPED", transportState(d))
    }

    @Test
    fun replayWhilePlayingAndPauseResume() {
        val d = discoverOne()
        client.play(d, streamUrl, "one")
        // OBS re-casting (another URL) while the TV plays: the new stream takes over.
        val other = "http://192.168.1.21:8090/stream.ts"
        val r = client.play(d, other, "two")
        assertEquals(listOf(200, 200), r.map { it.status })
        assertEquals("play $other", player.calls.last())
        assertEquals("PLAYING", transportState(d))

        assertEquals(200, client.soapCall(d, "Pause", "<InstanceID>0</InstanceID>").status)
        assertEquals("PAUSED_PLAYBACK", transportState(d))
        assertEquals(200, client.soapCall(d, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>").status)
        assertEquals("resume", player.calls.last())
        assertEquals("PLAYING", transportState(d))

        val actions = client.soapCall(d, "GetCurrentTransportActions", "<InstanceID>0</InstanceID>")
        assertEquals("Pause,Stop", Xml.tagText(actions.body, "Actions"))
        val settings = client.soapCall(d, "GetTransportSettings", "<InstanceID>0</InstanceID>")
        assertEquals("NORMAL", Xml.tagText(settings.body, "PlayMode"))
    }

    @Test
    fun soapFaults() {
        val d = discoverOne()
        val unknown = client.soapCall(d, "FlyToTheMoon", "<InstanceID>0</InstanceID>")
        assertEquals(500, unknown.status)
        assertEquals("401", Xml.tagText(unknown.body, "errorCode"))
        assertEquals("Invalid Action", Xml.tagText(unknown.body, "errorDescription"))

        // Play without a URI.
        assertEquals("701", Xml.tagText(client.soapCall(d, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>").body, "errorCode"))

        // Seek on a live stream is refused.
        client.play(d, streamUrl, "live")
        val seek = client.soapCall(d, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>00:01:00</Target>")
        assertEquals(500, seek.status)
        assertEquals("710", Xml.tagText(seek.body, "errorCode"))

        // ...but works for seekable media.
        player.seekable = true
        val ok = client.soapCall(d, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>0:01:30.5</Target>")
        assertEquals(200, ok.status)
        assertEquals("seek 90500", player.calls.last())

        assertEquals("718", Xml.tagText(client.soapCall(d, "Stop", "<InstanceID>3</InstanceID>").body, "errorCode"))
        assertEquals("402", Xml.tagText(client.soapCall(d, "SetAVTransportURI", "<InstanceID>0</InstanceID>").body, "errorCode"))
    }

    @Test
    fun renderingControlAndConnectionManager() {
        val d = discoverOne()
        val rcs = d.copy(
            serviceType = MediaRenderer.SERVICE_RCS,
            controlUrl = d.controlUrl.replace("AVTransport", "RenderingControl"),
        )
        val set = client.soapCall(rcs, "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>30</DesiredVolume>")
        assertEquals(200, set.status)
        assertEquals("volume 30 false", player.calls.last())
        val get = client.soapCall(rcs, "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>")
        assertEquals("30", Xml.tagText(get.body, "CurrentVolume"))
        assertEquals(200, client.soapCall(rcs, "SetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>1</DesiredMute>").status)
        assertEquals("volume 30 true", player.calls.last())
        assertEquals("1", Xml.tagText(client.soapCall(rcs, "GetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel>").body, "CurrentMute"))
        assertEquals("402", Xml.tagText(client.soapCall(rcs, "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>300</DesiredVolume>").body, "errorCode"))

        val cm = d.copy(
            serviceType = MediaRenderer.SERVICE_CM,
            controlUrl = d.controlUrl.replace("AVTransport", "ConnectionManager"),
        )
        val pi = client.soapCall(cm, "GetProtocolInfo", "")
        assertEquals(200, pi.status)
        val sink = Xml.tagText(pi.body, "Sink")!!.split(',')
        for (needed in listOf("video/mp2t", "video/mp4", "video/mpeg", "audio/mpeg", "audio/mp4", "image/jpeg")) {
            assertTrue(needed, sink.contains("http-get:*:$needed:*"))
        }
        assertEquals("0", Xml.tagText(client.soapCall(cm, "GetCurrentConnectionIDs", "").body, "ConnectionIDs"))
        val ci = client.soapCall(cm, "GetCurrentConnectionInfo", "<ConnectionID>0</ConnectionID>")
        assertEquals("Input", Xml.tagText(ci.body, "Direction"))
    }

    @Test
    fun serviceDescriptionsAndSearchTargets() {
        val base = "http://127.0.0.1:${renderer.httpPort}"
        val desc = client.httpRequest("GET", "$base/description.xml", emptyList(), "")
        assertEquals(200, desc.status)
        assertTrue(desc.headers["content-type"]!!.startsWith("text/xml"))
        for (svc in listOf("AVTransport", "RenderingControl", "ConnectionManager")) {
            assertTrue(desc.body.contains("<SCPDURL>/upnp/$svc.xml</SCPDURL>"))
            val scpd = client.httpRequest("GET", "$base/upnp/$svc.xml", emptyList(), "")
            assertEquals(200, scpd.status)
            assertTrue(scpd.body.contains("<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"))
        }
        val avt = client.httpRequest("GET", "$base/upnp/AVTransport.xml", emptyList(), "").body
        for (a in listOf("SetAVTransportURI", "Play", "Pause", "Stop", "Seek", "GetTransportInfo", "GetPositionInfo", "GetMediaInfo", "GetTransportSettings", "GetCurrentTransportActions")) {
            assertTrue(a, avt.contains("<name>$a</name>"))
        }
        assertEquals(404, client.httpRequest("GET", "$base/nope", emptyList(), "").status)

        // ssdp:all and the other search targets.
        val ssdp = SsdpServer(udn, MediaRenderer.DEVICE_TYPE, listOf(MediaRenderer.SERVICE_AVT, MediaRenderer.SERVICE_RCS, MediaRenderer.SERVICE_CM), { "" }, 0, false)
        assertEquals(6, ssdp.matchingTargets("ssdp:all").size)
        assertEquals(1, ssdp.matchingTargets("upnp:rootdevice").size)
        assertEquals(1, ssdp.matchingTargets(udn).size)
        assertEquals(1, ssdp.matchingTargets("urn:schemas-upnp-org:service:RenderingControl:1").size)
        assertEquals(1, ssdp.matchingTargets("urn:schemas-upnp-org:service:ConnectionManager:1").size)
        assertEquals(0, ssdp.matchingTargets("urn:schemas-upnp-org:device:MediaServer:1").size)
        assertEquals(0, ssdp.matchingTargets("urn:schemas-upnp-org:service:AVTransport:2").size)

        val search = SsdpServer.parseSearch(client.mSearch("239.255.255.250", "ssdp:all", 2))!!
        assertEquals("ssdp:all", search.st)
        assertEquals(2, search.mx)
        assertTrue(search.multicastTarget)
        assertEquals(null, SsdpServer.parseSearch("NOTIFY * HTTP/1.1\r\nNT: upnp:rootdevice\r\n\r\n"))
    }

    @Test
    fun severalTvsAreIndependentRenderers() {
        val p2 = FakePlayer()
        val tv2 = MediaRenderer("uuid:6d3c2f5e-0000-4000-8000-00000000beef", "Bedroom", p2, preferredHttpPort = 0, ssdpPort = 0, multicast = false)
        p2.renderer = tv2
        tv2.start()
        try {
            val a = discoverOne()
            val b = client.discover(1500, "127.0.0.1", tv2.ssdpBoundPort).first.single()
            assertEquals("Bedroom", b.name)
            assertTrue(a.udn != b.udn)
            // OBS casts the same stream to both at once.
            client.play(a, streamUrl, "OBS")
            client.play(b, streamUrl, "OBS")
            assertEquals("PLAYING", transportState(a))
            assertEquals("PLAYING", transportState(b))
            client.stop(a)
            assertEquals("STOPPED", transportState(a))
            assertEquals("PLAYING", transportState(b))
        } finally {
            tv2.stop()
        }
    }

    @Test
    fun genaEventsCarryTransportState() {
        val notifications = LinkedBlockingQueue<String>()
        val cb = ServerSocket(0)
        val t = Thread {
            while (!cb.isClosed) {
                try {
                    cb.accept().use { s ->
                        val input = s.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) {
                            val c = input.read()
                            if (c < 0) break
                            head.append(c.toChar())
                        }
                        val len = Regex("(?i)content-length:\\s*(\\d+)").find(head)!!.groupValues[1].toInt()
                        val body = String(HttpServer.readExact(input, len), Charsets.UTF_8)
                        s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        notifications.add(head.toString() + body)
                    }
                } catch (e: Exception) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val d = discoverOne()
            val sub = client.httpRequest(
                "SUBSCRIBE", d.controlUrl.replace("/control/", "/event/"),
                listOf("CALLBACK" to "<http://127.0.0.1:${cb.localPort}/cb>", "NT" to "upnp:event", "TIMEOUT" to "Second-300"), "",
            )
            assertEquals(200, sub.status)
            assertTrue(sub.headers["sid"]!!.startsWith("uuid:"))
            assertEquals("Second-300", sub.headers["timeout"])

            val initial = notifications.poll(3, TimeUnit.SECONDS)
            assertNotNull(initial)
            assertTrue(initial!!.startsWith("NOTIFY /cb HTTP/1.1"))
            assertTrue(initial.contains("SEQ: 0"))
            assertTrue(initial.contains("TransportState val=&quot;NO_MEDIA_PRESENT&quot;"))

            client.play(d, streamUrl, "OBS")
            var sawPlaying = false
            val deadline = System.currentTimeMillis() + 3000
            while (!sawPlaying && System.currentTimeMillis() < deadline) {
                val n = notifications.poll(500, TimeUnit.MILLISECONDS) ?: continue
                sawPlaying = n.contains("TransportState val=&quot;PLAYING&quot;")
            }
            assertTrue(sawPlaying)

            val unsub = client.httpRequest("UNSUBSCRIBE", d.controlUrl.replace("/control/", "/event/"), listOf("SID" to sub.headers["sid"]!!), "")
            assertEquals(200, unsub.status)
        } finally {
            cb.close()
            t.join(1000)
        }
    }

    @Test
    fun metadataAndTimeHelpers() {
        val m = MediaRenderer.Media.parse(
            "http://h/x.jpg",
            "<DIDL-Lite><item><dc:title>Pic</dc:title><upnp:class>object.item.imageItem.photo</upnp:class>" +
                "<res protocolInfo=\"http-get:*:image/jpeg:*\">http://h/x.jpg</res></item></DIDL-Lite>",
        )
        assertEquals("Pic", m.title)
        assertEquals("image/jpeg", m.mimeType)
        assertTrue(m.isImage)
        assertFalse(m.isLiveStream)
        val bare = MediaRenderer.Media.parse("http://h/movie.mp4?x=1", "")
        assertEquals(null, bare.title)
        assertFalse(bare.isImage)
        assertTrue(MediaRenderer.Media.parse("http://h/live.ts", "").isLiveStream)

        assertEquals("01:02:03", MediaRenderer.formatTime(3723_000))
        assertEquals("00:00:00", MediaRenderer.formatTime(-1))
        assertEquals(3723_500L, MediaRenderer.parseTime("1:02:03.5"))
        assertEquals(null, MediaRenderer.parseTime("abc"))
        assertEquals("Play", MediaRenderer.actionName("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", ""))
        assertEquals("Stop", MediaRenderer.actionName(null, "<s:Envelope><s:Body><u:Stop xmlns:u=\"x\"/></s:Body></s:Envelope>"))
    }
}
