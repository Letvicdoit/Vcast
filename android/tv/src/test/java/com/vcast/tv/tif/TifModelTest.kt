package com.vcast.tv.tif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TifModelTest {
    private val inputId = "com.vcast.tv/.tif.VcastTvInputService"

    @Test
    fun channelRow() {
        val v = TifModel.channelValues(inputId, "Cast from OBS")
        assertEquals(inputId, v["input_id"])
        assertEquals("Vcast", v["display_name"])
        assertEquals("1", v["display_number"])
        assertEquals("TYPE_OTHER", v["type"])
        assertEquals("SERVICE_TYPE_AUDIO_VIDEO", v["service_type"])
        assertEquals("Cast from OBS", v["description"])
        // System-only columns must not be written by apps (TvProvider throws).
        assertFalse(v.containsKey("browsable"))
        assertFalse(v.containsKey("locked"))
    }

    @Test
    fun programRowCoversNow() {
        val now = 1_800_000_000_000L
        val p = TifModel.programValues(42, now, "d")
        assertEquals(42L, p["channel_id"])
        assertEquals("Vcast: cast from OBS or your phone", p["title"])
        assertTrue((p["start_time_utc_millis"] as Long) < now)
        assertTrue((p["end_time_utc_millis"] as Long) > now + 7L * 24 * 3600 * 1000)
        assertFalse(TifModel.programNeedsRefresh(p["end_time_utc_millis"] as Long, now))
        assertTrue(TifModel.programNeedsRefresh(now + 3600_000, now))
        assertTrue(TifModel.programNeedsRefresh(null, now))
    }

    @Test
    fun sessionStateMachine() {
        assertFalse(TifModel.canTakeCast(tuned = false, hasSurface = true))
        assertFalse(TifModel.canTakeCast(tuned = true, hasSurface = false))
        assertTrue(TifModel.canTakeCast(tuned = true, hasSurface = true))

        assertEquals(TifModel.Show.NOTHING, TifModel.show(false, true, TifModel.Cast.NONE))
        assertEquals(TifModel.Show.NOTHING, TifModel.show(true, false, TifModel.Cast.DLNA))
        assertEquals(TifModel.Show.IDLE, TifModel.show(true, true, TifModel.Cast.NONE))
        assertEquals(TifModel.Show.DLNA, TifModel.show(true, true, TifModel.Cast.DLNA))
        assertEquals(TifModel.Show.MIRROR, TifModel.show(true, true, TifModel.Cast.MIRROR))
    }
}
