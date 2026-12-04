package com.vcast.tv

/**
 * Keeps a live cast (OBS, OBSpad) close to live. How far behind the player is equals how much
 * video it has buffered ahead of the picture on screen, so:
 *
 *  - more than [ENTER_MS] buffered: play a little faster, faster the further behind
 *    (sound keeps its pitch), until only [TARGET_MS] is left;
 *  - more than [REJOIN_MS] buffered (after a Wi-Fi stall, say): reconnect, which starts again
 *    at the sender's newest picture, instead of speeding through seconds of old video.
 *
 * Pure logic, so it can be unit tested; [DlnaPlayback] applies it every [TICK_MS].
 */
object LiveCatchUp {
    const val TICK_MS = 250L
    const val TARGET_MS = 400L
    const val ENTER_MS = 800L
    const val REJOIN_MS = 3000L
    /** Don't reconnect more often than this (a sender that is slow to start). */
    const val REJOIN_COOLDOWN_MS = 15_000L

    sealed interface Action {
        data class Speed(val speed: Float) : Action
        object Rejoin : Action
    }

    /**
     * What to do with [aheadMs] buffered while playing at [speed]; [sinceRejoinMs] is the time
     * since the last reconnect (or since playback started).
     */
    fun decide(aheadMs: Long, speed: Float, sinceRejoinMs: Long): Action {
        if (aheadMs >= REJOIN_MS && sinceRejoinMs >= REJOIN_COOLDOWN_MS) return Action.Rejoin
        val catchingUp = speed > 1f
        if (!catchingUp && aheadMs <= ENTER_MS) return Action.Speed(1f)
        if (catchingUp && aheadMs <= TARGET_MS) return Action.Speed(1f)
        return Action.Speed(speedFor(aheadMs))
    }

    /** Gentle when nearly live, quicker when well behind. */
    fun speedFor(aheadMs: Long): Float = when {
        aheadMs > 2000 -> 1.3f
        aheadMs > 1300 -> 1.2f
        aheadMs > 900 -> 1.12f
        else -> 1.08f
    }
}
