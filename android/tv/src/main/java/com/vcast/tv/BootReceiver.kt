package com.vcast.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vcast.tv.tif.TifChannels

/**
 * After boot / app update / launcher "initialize programs": registers the "Vcast" TV input
 * channel, and optionally ("Start when the TV turns on") starts the receiver service.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in ACTIONS) return
        val pending = goAsync()
        TifChannels.ensureAsync(context) { pending.finish() }
        if (action != ACTION_INITIALIZE_PROGRAMS && Prefs(context).startOnBoot) ReceiverService.start(context)
    }

    companion object {
        const val ACTION_INITIALIZE_PROGRAMS = "android.media.tv.action.INITIALIZE_PROGRAMS"
        private val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
            ACTION_INITIALIZE_PROGRAMS,
        )
    }
}
