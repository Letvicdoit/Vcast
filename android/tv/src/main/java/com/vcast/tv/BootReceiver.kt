package com.vcast.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Optional "Start when the TV turns on": starts the receiver service after boot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        if (Prefs(context).startOnBoot) ReceiverService.start(context)
    }
}
