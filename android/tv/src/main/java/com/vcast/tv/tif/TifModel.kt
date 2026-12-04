package com.vcast.tv.tif

/**
 * Plain-JVM parts of the "Vcast" TV input (Android TV Input Framework): the channel and
 * program rows written to the TvProvider, and what a session shows on its surface.
 * Column names are the TvContract ones, spelled out so this is testable without Android.
 */
object TifModel {
    const val CHANNEL_NAME = "Vcast"
    const val CHANNEL_NUMBER = "1"
    const val PROGRAM_TITLE = "Vcast: cast from OBS or your phone"
    /** The always-on program is rewritten to cover [PROGRAM_BEFORE_MS] ago .. [PROGRAM_AFTER_MS] ahead. */
    const val PROGRAM_BEFORE_MS = 24L * 3600 * 1000
    const val PROGRAM_AFTER_MS = 30L * 24 * 3600 * 1000

    /** Values for TvContract.Channels (input_id, display name/number, type, service type). */
    fun channelValues(inputId: String, description: String): LinkedHashMap<String, Any> = linkedMapOf(
        "input_id" to inputId,
        "display_name" to CHANNEL_NAME,
        "display_number" to CHANNEL_NUMBER,
        "description" to description,
        "type" to "TYPE_OTHER",
        "service_type" to "SERVICE_TYPE_AUDIO_VIDEO",
        "searchable" to 1,
    )

    /** Values for TvContract.Programs: one long program so EPGs show something sensible. */
    fun programValues(channelId: Long, nowMs: Long, description: String): LinkedHashMap<String, Any> = linkedMapOf(
        "channel_id" to channelId,
        "title" to PROGRAM_TITLE,
        "short_description" to description,
        "start_time_utc_millis" to (nowMs - PROGRAM_BEFORE_MS),
        "end_time_utc_millis" to (nowMs + PROGRAM_AFTER_MS),
    )

    /** True when the stored program must be rewritten (it ends within a week). */
    fun programNeedsRefresh(endTimeMs: Long?, nowMs: Long): Boolean =
        endTimeMs == null || endTimeMs - nowMs < 7L * 24 * 3600 * 1000

    enum class Cast { NONE, DLNA, MIRROR }
    enum class Show { NOTHING, IDLE, DLNA, MIRROR }

    /** A session can take a cast when it is tuned to the Vcast channel and has a surface. */
    fun canTakeCast(tuned: Boolean, hasSurface: Boolean): Boolean = tuned && hasSurface

    /** What a session draws, given its state and the cast it owns (if any). */
    fun show(tuned: Boolean, hasSurface: Boolean, owned: Cast): Show = when {
        !hasSurface || !tuned -> Show.NOTHING
        owned == Cast.DLNA -> Show.DLNA
        owned == Cast.MIRROR -> Show.MIRROR
        else -> Show.IDLE
    }
}
