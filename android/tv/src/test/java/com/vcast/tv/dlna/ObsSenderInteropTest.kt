package com.vcast.tv.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Runs the OBS plugin's real C++ sender (src/dlna.cpp, built by
 * tests/tv/run-tv-renderer-interop.sh) against this renderer on the standard SSDP port.
 * Skipped unless VCAST_DLNA_HARNESS points at the harness binary.
 */
class ObsSenderInteropTest {
    private val harness: String? = System.getenv("VCAST_DLNA_HARNESS")

    private class Recorder : MediaRenderer.Controller {
        lateinit var renderer: MediaRenderer
        val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
        override fun onPlay(media: MediaRenderer.Media) {
            calls.add("play ${media.uri} '${media.title}' ${media.mimeType}")
            renderer.reportState(MediaRenderer.TransportState.PLAYING)
        }
        override fun onResume() {}
        override fun onPause() {}
        override fun onStop() {
            calls.add("stop")
        }
        override fun onSeek(positionMs: Long) = false
        override fun onVolumeChanged(volume: Int, muted: Boolean) {}
    }

    private fun run(mode: String) {
        assumeTrue("set VCAST_DLNA_HARNESS to run", harness != null && File(harness).canExecute())
        val rec = Recorder()
        val udn = "uuid:0bc5a5e0-1111-4222-8333-${(100000000000L + mode.length).toString().takeLast(12)}"
        val renderer = MediaRenderer(udn, "Vcast TV (interop)", rec, preferredHttpPort = 0, multicast = mode == "multicast")
        rec.renderer = renderer
        renderer.start()
        try {
            val url = "http://192.168.1.20:8090/stream.ts"
            val p = ProcessBuilder(harness, mode, udn, url).redirectErrorStream(true).start()
            val output = p.inputStream.bufferedReader().readText()
            assertTrue(p.waitFor(20, TimeUnit.SECONDS))
            println("--- harness ($mode) ---\n$output")
            assertEquals(output, 0, p.exitValue())
            assertTrue(output.contains("found 'Vcast TV (interop)' udn=$udn model=Vcast TV"))
            assertEquals(listOf("play $url 'OBS Program' video/mp2t", "stop"), rec.calls.toList())
            assertEquals(MediaRenderer.TransportState.STOPPED, renderer.transportState)
        } finally {
            renderer.stop()
        }
    }

    /** OBS's "Add by IP..." path: M-SEARCH sent straight to the TV's port 1900. */
    @Test
    fun unicastDiscoveryAndControl() = run("127.0.0.1")

    /** OBS's normal path: multicast M-SEARCH on every interface. */
    @Test
    fun multicastDiscoveryAndControl() {
        assumeTrue("multicast test disabled", System.getenv("VCAST_DLNA_MULTICAST") != "0")
        run("multicast")
    }
}
