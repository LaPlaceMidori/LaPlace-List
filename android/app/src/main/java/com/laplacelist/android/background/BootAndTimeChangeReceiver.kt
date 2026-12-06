package com.laplacelist.android.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.laplacelist.android.data.LocalStateStore

/**
 * Automatically starts `LaPlaceDaemonService` inside `:daemon` after boot, update, or time/date change.
 */
class BootAndTimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (LocalStateStore(context).activeProfile() != null) {
            LaPlaceDaemonService.start(context)
        }
    }
}
