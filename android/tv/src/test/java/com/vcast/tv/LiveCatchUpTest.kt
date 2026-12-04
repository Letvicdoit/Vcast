package com.vcast.tv

import com.vcast.tv.LiveCatchUp.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCatchUpTest {
    private val long = LiveCatchUp.REJOIN_COOLDOWN_MS

    @Test
    fun nearLiveIsLeftAlone() {
        assertEquals(Action.Speed(1f), LiveCatchUp.decide(300, 1f, long))
        assertEquals(Action.Speed(1f), LiveCatchUp.decide(800, 1f, long))
    }

    @Test
    fun behindPlaysFasterTheFurtherBehind() {
        assertEquals(Action.Speed(1.12f), LiveCatchUp.decide(1000, 1f, long))
        assertEquals(Action.Speed(1.2f), LiveCatchUp.decide(1500, 1f, long))
        assertEquals(Action.Speed(1.3f), LiveCatchUp.decide(2500, 1f, long))
    }

    @Test
    fun catchesUpAllTheWayToTheTarget() {
        // Once catching up, keep going below the start threshold...
        assertEquals(Action.Speed(1.08f), LiveCatchUp.decide(600, 1.12f, long))
        // ...and stop at the target.
        assertEquals(Action.Speed(1f), LiveCatchUp.decide(400, 1.08f, long))
    }

    @Test
    fun farBehindReconnectsToLive() {
        assertEquals(Action.Rejoin, LiveCatchUp.decide(3500, 1f, long))
        // Not again right after a reconnect: speed up instead.
        assertEquals(Action.Speed(1.3f), LiveCatchUp.decide(3500, 1f, 2000))
    }

    @Test
    fun simulatedStallIsWorkedOff() {
        // A 2.5 s Wi-Fi stall: the delay comes back under half a second.
        var ahead = 2500.0
        var speed = 1f
        var t = 0L
        while (t < 60_000) {
            when (val a = LiveCatchUp.decide(ahead.toLong(), speed, long)) {
                is Action.Speed -> speed = a.speed
                Action.Rejoin -> error("should catch up by speeding up")
            }
            // Playing at speed s for one tick uses s ticks of video; one tick arrives.
            ahead -= (speed - 1f) * LiveCatchUp.TICK_MS
            t += LiveCatchUp.TICK_MS
            if (speed == 1f && ahead < 500) break
        }
        assertTrue("ahead $ahead", ahead in 300.0..500.0)
        assertTrue("took $t ms", t < 17_000)
    }
}
