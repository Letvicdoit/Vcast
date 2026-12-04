package com.vcast.tv

import android.content.Context
import android.os.Build
import java.util.UUID

/** Persistent settings: receiver name, stable UPnP UDN, start-on-boot. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("vcast_tv", Context.MODE_PRIVATE)

    val defaultName: String
        get() = "Vcast TV (${Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "Android"})"

    var name: String
        get() = sp.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultName
        set(value) {
            sp.edit().putString(KEY_NAME, value.trim().take(MAX_NAME).takeIf { it.isNotEmpty() }).apply()
        }

    /** "uuid:..." generated once per install so OBS keeps recognising this TV. */
    val udn: String
        @Synchronized get() {
            sp.getString(KEY_UDN, null)?.let { return it }
            val id = "uuid:" + UUID.randomUUID().toString()
            sp.edit().putString(KEY_UDN, id).apply()
            return id
        }

    var startOnBoot: Boolean
        get() = sp.getBoolean(KEY_BOOT, false)
        set(value) {
            sp.edit().putBoolean(KEY_BOOT, value).apply()
        }

    var pictureMode: PictureMode
        get() = PictureMode.values().getOrNull(sp.getInt(KEY_PICTURE, 0)) ?: PictureMode.FILL
        set(value) {
            sp.edit().putInt(KEY_PICTURE, value.ordinal).apply()
        }

    companion object {
        private const val KEY_PICTURE = "picture_mode"
        private const val KEY_NAME = "name"
        private const val KEY_UDN = "udn"
        private const val KEY_BOOT = "start_on_boot"
        const val MAX_NAME = 60
    }
}
