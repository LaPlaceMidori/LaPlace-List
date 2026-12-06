package com.laplacelist.android.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/**
 * Handles interactive notification buttons（「5 分钟后再提醒」and「知道了」）without even launching UI.
 */
class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val notifId = intent.getIntExtra(NotificationHelper.EXTRA_NOTIFICATION_ID, -1)
        if (notifId != -1) {
            NotificationManagerCompat.from(context).cancel(notifId)
        }
        if (intent.action == NotificationHelper.ACTION_SNOOZE_5M) {
            val entityKind = intent.getStringExtra(NotificationHelper.EXTRA_ENTITY_KIND) ?: "event"
            val entityId = intent.getStringExtra(NotificationHelper.EXTRA_ENTITY_ID) ?: ""
            val eventTitle = intent.getStringExtra(NotificationHelper.EXTRA_EVENT_TITLE) ?: "日程提醒"
            val subtitle = intent.getStringExtra(NotificationHelper.EXTRA_SUBTITLE) ?: ""
            val body = intent.getStringExtra(NotificationHelper.EXTRA_BODY) ?: ""
            val playSound = intent.getBooleanExtra(NotificationHelper.EXTRA_PLAY_SOUND, true)
            LaPlaceDaemonService.scheduleSnooze5Minutes(
                context = context,
                entityKind = entityKind,
                entityId = entityId,
                eventTitle = eventTitle,
                subtitle = subtitle,
                body = body,
                playSound = playSound
            )
        }
    }
}
