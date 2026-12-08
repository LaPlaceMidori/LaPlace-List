package com.laplacelist.android.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.CombinedVibration
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.laplacelist.android.MainActivity
import com.laplacelist.android.R
import java.util.Locale

object NotificationHelper {
    const val CHANNEL_REMINDER_SOUND = "laplace_schedule_reminders_sound_v2"
    private const val LEGACY_CHANNEL_REMINDER_SOUND = "laplace_schedule_reminders_sound"
    const val CHANNEL_REMINDER_SILENT = "laplace_schedule_reminders_silent"
    const val CHANNEL_DAEMON_STATUS = "laplace_daemon_status"
    private const val LEGACY_CHANNEL_BACKGROUND_SYNC = "laplace_background_sync_status"

    private val REMINDER_VIBRATION_PATTERN = longArrayOf(0L, 220L, 140L, 260L)
    private val ringtoneLock = Any()
    private var activeDirectRingtone: Ringtone? = null

    const val DAEMON_NOTIFICATION_ID = 1001
    private const val TEST_NOTIFICATION_ID = 1002
    const val EXTRA_ENTITY_KIND = "lp_entity_kind"
    const val EXTRA_ENTITY_ID = "lp_entity_id"
    const val EXTRA_EVENT_TITLE = "lp_event_title"
    const val EXTRA_TITLE = "lp_title"
    const val EXTRA_SUBTITLE = "lp_subtitle"
    const val EXTRA_BODY = "lp_body"
    const val EXTRA_PLAY_SOUND = "lp_play_sound"
    const val EXTRA_NOTIFICATION_ID = "lp_notification_id"
    const val EXTRA_ACTION_TYPE = "lp_action_type"

    const val ACTION_SNOOZE_5M = "com.laplacelist.android.ACTION_SNOOZE_5M"
    const val ACTION_DISMISS = "com.laplacelist.android.ACTION_DISMISS"

    fun isXiaomiHyperOsBrand(manufacturer: String?, brand: String?): Boolean {
        val m = manufacturer?.trim()?.lowercase(Locale.US).orEmpty()
        val b = brand?.trim()?.lowercase(Locale.US).orEmpty()
        if (m.isEmpty() && b.isEmpty()) return false
        return listOf("xiaomi", "redmi", "poco", "blackshark").any { token ->
            m.contains(token) || b.contains(token)
        }
    }

    fun isXiaomiHyperOsDevice(): Boolean = isXiaomiHyperOsBrand(Build.MANUFACTURER, Build.BRAND)

    fun isDndSilencingNotifications(interruptionFilter: Int): Boolean =
        interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

    fun shouldPlayDirectSound(ringerMode: Int, interruptionFilter: Int): Boolean {
        if (isDndSilencingNotifications(interruptionFilter)) return false
        return ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    fun shouldVibrateDirect(ringerMode: Int, interruptionFilter: Int): Boolean {
        if (isDndSilencingNotifications(interruptionFilter)) return false
        return ringerMode == AudioManager.RINGER_MODE_NORMAL ||
            ringerMode == AudioManager.RINGER_MODE_VIBRATE
    }

    fun resolveReminderChannelId(playSound: Boolean, isXiaomiHyperOs: Boolean): String =
        if (playSound && !isXiaomiHyperOs) CHANNEL_REMINDER_SOUND else CHANNEL_REMINDER_SILENT

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val reminderSound = NotificationChannel(
            CHANNEL_REMINDER_SOUND,
            "日程与待办准时提醒（有声）",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "每日日程提前提醒与准点到达提醒（高优先级横幅 + 提示音 + 振动）"
            enableVibration(true)
            vibrationPattern = REMINDER_VIBRATION_PATTERN
            enableLights(true)
            setSound(soundUri, audioAttrs)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }

        val reminderSilent = NotificationChannel(
            CHANNEL_REMINDER_SILENT,
            "日程与待办提醒（静音）",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "每日日程提醒横幅（无提示音）"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }

        val daemonStatus = NotificationChannel(
            CHANNEL_DAEMON_STATUS,
            "后台守护通知（可关闭隐藏）",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "关闭此通知类别即可彻底隐藏后台常驻条，不影响后台进程运行与正常日程提醒"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }

        nm.createNotificationChannel(reminderSound)
        nm.createNotificationChannel(reminderSilent)
        nm.createNotificationChannel(daemonStatus)
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_BACKGROUND_SYNC) }
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_REMINDER_SOUND) }
    }

    fun playDirectReminderAlert(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val ringerMode = am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        val interruptionFilter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL

        if (shouldPlayDirectSound(ringerMode, interruptionFilter)) {
            runCatching {
                val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                if (soundUri != null) {
                    val ringtone = RingtoneManager.getRingtone(appCtx, soundUri)
                    if (ringtone != null) {
                        ringtone.audioAttributes = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            ringtone.isLooping = false
                        }
                        synchronized(ringtoneLock) {
                            runCatching { activeDirectRingtone?.stop() }
                            activeDirectRingtone = ringtone
                            ringtone.play()
                        }
                    }
                }
            }
        }

        if (shouldVibrateDirect(ringerMode, interruptionFilter)) {
            runCatching {
                val effect = VibrationEffect.createWaveform(REMINDER_VIBRATION_PATTERN, -1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    val combined = CombinedVibration.createParallel(effect)
                    val vibAttrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_NOTIFICATION)
                        .build()
                    vm?.vibrate(combined, vibAttrs)
                } else {
                    @Suppress("DEPRECATION")
                    val vibrator = appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    val audioAttrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(effect, audioAttrs)
                }
            }
        }
    }

    fun isDaemonChannelHidden(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = nm.getNotificationChannel(CHANNEL_DAEMON_STATUS) ?: return false
        return ch.importance == NotificationManager.IMPORTANCE_NONE
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun buildDaemonStatusNotification(
        context: Context,
        statusText: String
    ): Notification {
        ensureChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_DAEMON_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("LaPlace List 后台守护运行中")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(pi)
            .build()
    }

    fun hasPostNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun showReminderNotification(
        context: Context,
        notificationId: Int,
        entityKind: String,
        entityId: String,
        eventTitle: String,
        title: String,
        subtitle: String,
        body: String,
        playSound: Boolean
    ) {
        ensureChannels(context)
        if (!hasPostNotificationPermission(context)) return

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_ENTITY_KIND, entityKind)
            putExtra(EXTRA_ENTITY_ID, entityId)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(context, ReminderActionReceiver::class.java).apply {
            action = ACTION_SNOOZE_5M
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(EXTRA_ENTITY_KIND, entityKind)
            putExtra(EXTRA_ENTITY_ID, entityId)
            putExtra(EXTRA_EVENT_TITLE, eventTitle)
            putExtra(EXTRA_SUBTITLE, subtitle)
            putExtra(EXTRA_BODY, body)
            putExtra(EXTRA_PLAY_SOUND, playSound)
        }
        val snoozePi = PendingIntent.getBroadcast(
            context,
            notificationId * 31 + 1,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(context, ReminderActionReceiver::class.java).apply {
            action = ACTION_DISMISS
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val dismissPi = PendingIntent.getBroadcast(
            context,
            notificationId * 31 + 2,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isXiaomiHyperOs = isXiaomiHyperOsDevice()
        val useDirectAudio = playSound && isXiaomiHyperOs
        val useChannelSound = playSound && !isXiaomiHyperOs
        val channelId = resolveReminderChannelId(playSound = playSound, isXiaomiHyperOs = isXiaomiHyperOs)
        val fullText = if (subtitle.isNotBlank()) "$subtitle\n$body" else body

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(subtitle.ifBlank { body })
            .setStyle(NotificationCompat.BigTextStyle().bigText(fullText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
            .setContentIntent(openPi)
            .addAction(0, "5 分钟后再提醒", snoozePi)
            .addAction(0, "知道了", dismissPi)

        if (useChannelSound) {
            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            builder
                .setDefaults(
                    NotificationCompat.DEFAULT_SOUND or
                        NotificationCompat.DEFAULT_VIBRATE or
                        NotificationCompat.DEFAULT_LIGHTS
                )
                .setVibrate(REMINDER_VIBRATION_PATTERN)
            if (soundUri != null) {
                builder.setSound(soundUri)
            }
        }

        val notification = builder.build()

        val posted = runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }.isSuccess

        if (posted && useDirectAudio) {
            playDirectReminderAlert(context)
        }
    }

    fun sendTestNotification(context: Context, summaryRule: String, playSound: Boolean) {
        showReminderNotification(
            context = context,
            notificationId = TEST_NOTIFICATION_ID,
            entityKind = "event",
            entityId = "",
            eventTitle = "日程提醒测试",
            title = "🔔 日程提醒测试成功",
            subtitle = "LaPlace List 安卓原生系统通知已就绪",
            body = "当前默认规则：$summaryRule。后台守护进程实时在线，到点自动触发系统提醒。",
            playSound = playSound
        )
    }
}
