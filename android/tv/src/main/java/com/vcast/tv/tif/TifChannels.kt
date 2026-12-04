package com.vcast.tv.tif

import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.tv.TvContract
import android.util.Log
import com.vcast.tv.R

/**
 * Registers the single "Vcast" channel (and its always-on program) for the Vcast TV input in
 * the system TvProvider, so the input shows up in Live Channels / the input picker without
 * running setup. Safe to call repeatedly and on devices without the TV Input Framework
 * (e.g. Fire TV): it then does nothing. Call off the main thread.
 */
object TifChannels {
    private const val TAG = "VcastTif"
    private val lock = Any()

    fun inputId(context: Context): String =
        TvContract.buildInputId(ComponentName(context, VcastTvInputService::class.java))

    /** True when the device has the TV Input Framework's provider. */
    fun isSupported(context: Context): Boolean {
        val pm = context.packageManager
        return try {
            pm.hasSystemFeature(PackageManager.FEATURE_LIVE_TV) || pm.resolveContentProvider(TvContract.AUTHORITY, 0) != null
        } catch (e: Exception) {
            false
        }
    }

    /** Inserts or updates the channel; returns its id, or -1 when not possible here. */
    fun ensure(context: Context): Long = synchronized(lock) {
        if (!isSupported(context)) return -1
        return try {
            ensureLocked(context.applicationContext)
        } catch (e: Exception) {
            // SecurityException (no TvProvider access), IllegalArgumentException (no provider)...
            Log.w(TAG, "could not register the Vcast channel", e)
            -1
        }
    }

    /** Runs [ensure] on a background thread. */
    fun ensureAsync(context: Context, done: (() -> Unit)? = null) {
        val app = context.applicationContext
        Thread({
            ensure(app)
            done?.invoke()
        }, "vcast-tif-setup").start()
    }

    private fun ensureLocked(context: Context): Long {
        val resolver = context.contentResolver
        val inputId = inputId(context)
        val values = toContentValues(TifModel.channelValues(inputId, context.getString(R.string.tif_channel_description)))
        var channelId = -1L
        resolver.query(TvContract.buildChannelsUriForInput(inputId), arrayOf(TvContract.Channels._ID), null, null, null)?.use { c ->
            if (c.moveToFirst()) channelId = c.getLong(0)
            // Extra rows (e.g. from an older install) are removed.
            while (c.moveToNext()) resolver.delete(TvContract.buildChannelUri(c.getLong(0)), null, null)
        }
        val created = channelId < 0
        if (created) {
            val uri = resolver.insert(TvContract.Channels.CONTENT_URI, values) ?: return -1
            channelId = ContentUris.parseId(uri)
            Log.i(TAG, "registered Vcast channel $uri for $inputId")
        } else {
            resolver.update(TvContract.buildChannelUri(channelId), values, null, null)
        }
        if (created) writeLogo(context, channelId)
        ensureProgram(context, channelId)
        return channelId
    }

    private fun ensureProgram(context: Context, channelId: Long) {
        val resolver = context.contentResolver
        val now = System.currentTimeMillis()
        val programs = TvContract.buildProgramsUriForChannel(channelId)
        var end: Long? = null
        var count = 0
        resolver.query(programs, arrayOf(TvContract.Programs._ID, TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS), null, null, null)?.use { c ->
            count = c.count
            if (c.moveToFirst()) end = c.getLong(1)
        }
        if (count == 1 && !TifModel.programNeedsRefresh(end, now)) return
        resolver.delete(programs, null, null)
        resolver.insert(
            TvContract.Programs.CONTENT_URI,
            toContentValues(TifModel.programValues(channelId, now, context.getString(R.string.tif_channel_description))),
        )
    }

    private fun writeLogo(context: Context, channelId: Long) {
        try {
            val d = context.getDrawable(R.drawable.ic_launcher_foreground) ?: return
            val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(context.getColor(R.color.icon_background))
            d.setBounds(0, 0, 256, 256)
            d.draw(c)
            context.contentResolver.openOutputStream(TvContract.buildChannelLogoUri(channelId))?.use {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } catch (e: Exception) {
            Log.w(TAG, "channel logo", e)
        }
    }

    private fun toContentValues(map: Map<String, Any>): ContentValues {
        val v = ContentValues()
        for ((k, value) in map) {
            when (value) {
                is String -> v.put(k, value)
                is Int -> v.put(k, value)
                is Long -> v.put(k, value)
                else -> v.put(k, value.toString())
            }
        }
        return v
    }
}
