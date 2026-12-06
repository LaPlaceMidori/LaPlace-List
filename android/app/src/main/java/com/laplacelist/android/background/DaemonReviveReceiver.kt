package com.laplacelist.android.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.laplacelist.android.data.LocalStateStore

/**
 * Revives `LaPlaceDaemonService` inside `:daemon` if the OS unexpectedly killed it after UI task removal.
 */
class DaemonReviveReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_REVIVE = "com.laplacelist.android.ACTION_REVIVE_DAEMON"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (LocalStateStore(context).activeProfile() != null) {
            LaPlaceDaemonService.start(context)
        }
    }
}
