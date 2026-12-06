package com.laplacelist.android.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.laplacelist.android.data.AppJson
import com.laplacelist.android.data.LaPlaceApiClient
import com.laplacelist.android.data.LocalStateStore
import com.laplacelist.android.data.ScheduleReminderPlanner
import com.laplacelist.android.data.WsSyncFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * True Always-On Background Daemon running in its own isolated Linux process (`:daemon`)
 * with `foregroundServiceType="specialUse"` (no 6-hour Android 15+ dataSync timeout)
 * and `stopWithTask="false"`.
 *
 * Responsibilities inside `:daemon`:
 * 1. Maintains persistent WebSocket connection + network-change auto-reconnect to LaPlace Server.
 * 2. Pulls fresh snapshots on every server push, writes atomic cache, and notifies UI process.
 * 3. Runs a real-time in-daemon reminder ticker loop (no AlarmManager exact-alarm clock, no WorkManager).
 * 4. Self-revives via `START_STICKY` + `DaemonReviveReceiver` if unexpectedly terminated by OS.
 */
class LaPlaceDaemonService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wsLoopJob: Job? = null
    private var reminderTickerJob: Job? = null
    private var debounceSyncJob: Job? = null
    private var activeWebSocket: WebSocket? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var timeTickReceiver: BroadcastReceiver? = null
    private var reconnectSignal: CompletableDeferred<Unit>? = null
    private var lastSyncedSeq: Long = 0L
    @Volatile
    private var explicitlyStopped: Boolean = false
    @Volatile
    private var isForegroundActive: Boolean = false
    @Volatile
    private var lastPostedStatusText: String? = null
    @Volatile
    private var currentStatusText: String = "后台连接中…"
    @Volatile
    private var activeProfileSignature: String = ""

    companion object {
        const val ACTION_START = "com.laplacelist.android.DAEMON_START"
        const val ACTION_STOP = "com.laplacelist.android.DAEMON_STOP"
        const val ACTION_REFRESH = "com.laplacelist.android.DAEMON_REFRESH"
        const val ACTION_SNOOZE_5M = "com.laplacelist.android.DAEMON_SNOOZE_5M"
        const val ACTION_SNAPSHOT_UPDATED = "com.laplacelist.android.DAEMON_SNAPSHOT_UPDATED"
        const val EXTRA_FORCE_SYNC = "lp_force_sync"

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val store = LocalStateStore(appCtx)
            if (store.activeProfile() == null) return
            val intent = Intent(appCtx, LaPlaceDaemonService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        fun notifyRefresh(context: Context, forceSync: Boolean = false) {
            val appCtx = context.applicationContext
            if (LocalStateStore(appCtx).activeProfile() == null) return
            val intent = Intent(appCtx, LaPlaceDaemonService::class.java).apply {
                action = ACTION_REFRESH
                putExtra(EXTRA_FORCE_SYNC, forceSync)
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            cancelScheduledRevive(appCtx)
            val intent = Intent(appCtx, LaPlaceDaemonService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                appCtx.startService(intent)
            }.onFailure {
                runCatching { appCtx.stopService(Intent(appCtx, LaPlaceDaemonService::class.java)) }
            }
        }

        fun scheduleSnooze5Minutes(
            context: Context,
            entityKind: String,
            entityId: String,
            eventTitle: String,
            subtitle: String,
            body: String,
            playSound: Boolean
        ) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LaPlaceDaemonService::class.java).apply {
                action = ACTION_SNOOZE_5M
                putExtra(NotificationHelper.EXTRA_ENTITY_KIND, entityKind)
                putExtra(NotificationHelper.EXTRA_ENTITY_ID, entityId)
                putExtra(NotificationHelper.EXTRA_EVENT_TITLE, eventTitle)
                putExtra(NotificationHelper.EXTRA_SUBTITLE, subtitle)
                putExtra(NotificationHelper.EXTRA_BODY, body)
                putExtra(NotificationHelper.EXTRA_PLAY_SOUND, playSound)
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        fun isDaemonAlive(context: Context): Boolean {
            val lastBeat = LocalStateStore(context.applicationContext).loadDaemonHeartbeat()
            return lastBeat > 0L && (System.currentTimeMillis() - lastBeat) < 45_000L
        }

        private fun scheduleRevive(context: Context, delayMs: Long = 1500L) {
            val appCtx = context.applicationContext
            if (LocalStateStore(appCtx).activeProfile() == null) return
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = revivePendingIntent(appCtx, create = true) ?: return
            val triggerAt = SystemClock.elapsedRealtime() + delayMs
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }

        private fun cancelScheduledRevive(context: Context) {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = revivePendingIntent(appCtx, create = false) ?: return
            runCatching {
                am.cancel(pi)
                pi.cancel()
            }
        }

        private fun revivePendingIntent(context: Context, create: Boolean): PendingIntent? {
            val intent = Intent(context, DaemonReviveReceiver::class.java).apply {
                action = DaemonReviveReceiver.ACTION_REVIVE
            }
            val flags = (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
                PendingIntent.FLAG_IMMUTABLE
            return PendingIntent.getBroadcast(context, 7701, intent, flags)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
        promoteToForeground("后台守护启动中…", force = true)
        registerNetworkWatcher()
        registerMinuteTickReceiver()
        startReminderTickerLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                explicitlyStopped = true
                isForegroundActive = false
                lastPostedStatusText = null
                LocalStateStore(this).saveDaemonHeartbeat(0L)
                cancelScheduledRevive(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SNOOZE_5M -> {
                val entityKind = intent.getStringExtra(NotificationHelper.EXTRA_ENTITY_KIND) ?: "event"
                val entityId = intent.getStringExtra(NotificationHelper.EXTRA_ENTITY_ID) ?: ""
                val eventTitle = intent.getStringExtra(NotificationHelper.EXTRA_EVENT_TITLE) ?: "日程提醒"
                val subtitle = intent.getStringExtra(NotificationHelper.EXTRA_SUBTITLE) ?: "5 分钟延后提醒到达"
                val body = intent.getStringExtra(NotificationHelper.EXTRA_BODY) ?: "您延后 5 分钟的日程提醒已到时间"
                val playSound = intent.getBooleanExtra(NotificationHelper.EXTRA_PLAY_SOUND, true)
                serviceScope.launch {
                    delay(5 * 60_000L)
                    fireNotificationWithWakeLock(
                        notifId = ("snooze:$entityId:${System.currentTimeMillis() / 1000}").hashCode() and 0x7FFFFFFF,
                        entityKind = entityKind,
                        entityId = entityId,
                        eventTitle = eventTitle,
                        title = "⏰ 稍后提醒：$eventTitle",
                        subtitle = subtitle,
                        body = body,
                        playSound = playSound
                    )
                }
            }
        }

        val store = LocalStateStore(this)
        val profile = store.activeProfile()
        if (profile == null) {
            explicitlyStopped = true
            isForegroundActive = false
            lastPostedStatusText = null
            store.saveDaemonHeartbeat(0L)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        explicitlyStopped = false
        store.saveDaemonHeartbeat(System.currentTimeMillis())
        promoteToForeground(currentStatusText)

        val sig = "${profile.serverUrl}|${profile.apiKey}"
        val forceSync = intent?.getBooleanExtra(EXTRA_FORCE_SYNC, false) == true
        if (wsLoopJob?.isActive != true) {
            startPersistentWebSocketLoop()
        } else if (sig != activeProfileSignature) {
            reconnectSignal?.complete(Unit)
        } else if (intent?.action == ACTION_REFRESH) {
            if (forceSync) {
                triggerSyncNow()
            } else {
                serviceScope.launch { checkAndFireDueReminders(LocalStateStore(this@LaPlaceDaemonService)) }
            }
        }
        if (reminderTickerJob?.isActive != true) {
            startReminderTickerLoop()
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Main UI task swiped away: keep :daemon alive and schedule safety revival
        if (!explicitlyStopped && LocalStateStore(this).activeProfile() != null) {
            promoteToForeground(currentStatusText)
            scheduleRevive(this, delayMs = 1200L)
        }
    }

    override fun onDestroy() {
        unregisterMinuteTickReceiver()
        unregisterNetworkWatcher()
        activeWebSocket?.close(1000, "daemon_stopped")
        activeWebSocket = null
        serviceScope.cancel()
        isForegroundActive = false
        lastPostedStatusText = null
        if (!explicitlyStopped && LocalStateStore(this).activeProfile() != null) {
            scheduleRevive(this, delayMs = 1500L)
        } else {
            LocalStateStore(this).saveDaemonHeartbeat(0L)
        }
        super.onDestroy()
    }

    private fun promoteToForeground(statusText: String, force: Boolean = false) {
        currentStatusText = statusText
        if (isForegroundActive && !force && lastPostedStatusText == statusText) {
            return
        }
        val notif = NotificationHelper.buildDaemonStatusNotification(
            context = this,
            statusText = statusText
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationHelper.DAEMON_NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NotificationHelper.DAEMON_NOTIFICATION_ID, notif)
            }
            isForegroundActive = true
            lastPostedStatusText = statusText
        }
    }

    private fun registerMinuteTickReceiver() {
        if (timeTickReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                serviceScope.launch {
                    val store = LocalStateStore(this@LaPlaceDaemonService)
                    store.saveDaemonHeartbeat(System.currentTimeMillis())
                    checkAndFireDueReminders(store)
                }
            }
        }
        timeTickReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    private fun unregisterMinuteTickReceiver() {
        timeTickReceiver?.let { runCatching { unregisterReceiver(it) } }
        timeTickReceiver = null
    }

    private fun registerNetworkWatcher() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reconnectSignal?.complete(Unit)
                triggerSyncNow()
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun unregisterNetworkWatcher() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
    }

    private fun startPersistentWebSocketLoop() {
        wsLoopJob?.cancel()
        wsLoopJob = serviceScope.launch {
            var backoffMs = 2_000L
            while (isActive && !explicitlyStopped) {
                val store = LocalStateStore(this@LaPlaceDaemonService)
                val profile = store.activeProfile()
                if (profile == null) {
                    explicitlyStopped = true
                    stopSelf()
                    break
                }

                activeProfileSignature = "${profile.serverUrl}|${profile.apiKey}"
                performSync(profile.serverUrl, profile.apiKey, profile.label)

                val api = LaPlaceApiClient(profile.serverUrl, profile.apiKey)
                val closedSignal = CompletableDeferred<Unit>()
                reconnectSignal = closedSignal

                val ws = api.openWebSocket(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        backoffMs = 2_000L
                        promoteToForeground("实时在线（${profile.label}）")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = runCatching { AppJson.decodeFromString<WsSyncFrame>(text) }.getOrNull()
                        if (frame != null && (frame.type == "hello" || frame.type == "connected")) return
                        val incomingSeq = frame?.seq ?: 0L
                        if (incomingSeq == 0L || incomingSeq > lastSyncedSeq) {
                            scheduleDebouncedSync()
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        promoteToForeground("等待网络重连…")
                        closedSignal.complete(Unit)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        closedSignal.complete(Unit)
                    }
                })
                activeWebSocket = ws

                val periodicCheck = launch {
                    while (isActive) {
                        delay(10 * 60_000L)
                        val p = LocalStateStore(this@LaPlaceDaemonService).activeProfile()
                        if (p != null) {
                            performSync(p.serverUrl, p.apiKey, p.label)
                        }
                    }
                }

                closedSignal.await()
                periodicCheck.cancel()
                runCatching { ws.close(1000, "reconnect") }
                activeWebSocket = null

                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(20_000L)
            }
        }
    }

    private fun startReminderTickerLoop() {
        reminderTickerJob?.cancel()
        reminderTickerJob = serviceScope.launch {
            while (isActive && !explicitlyStopped) {
                val store = LocalStateStore(this@LaPlaceDaemonService)
                store.saveDaemonHeartbeat(System.currentTimeMillis())
                checkAndFireDueReminders(store)
                delay(15_000L)
            }
        }
    }

    private fun checkAndFireDueReminders(store: LocalStateStore) {
        val snap = store.loadCachedSnapshot() ?: return
        if (!snap.preferences.effectiveNotifyEnabled) return

        val now = System.currentTimeMillis()
        // Evaluate upcoming reminders starting 10 minutes in the past to cover brief Doze/CPU sleep windows
        val candidates = ScheduleReminderPlanner.computeUpcomingReminders(
            snapshot = snap,
            nowMillis = now - 600_000L,
            horizonDays = 2
        )
        if (candidates.isEmpty()) return

        val fired = LinkedHashSet(store.loadFiredReminderIds())
        var changed = false

        for (item in candidates) {
            if (item.fireAtMillis > now + 5_000L) break
            if (item.fireAtMillis < now - 600_000L) continue
            if (fired.contains(item.id)) continue

            fired.add(item.id)
            changed = true
            fireNotificationWithWakeLock(
                notifId = (item.id.hashCode() and 0x7FFFFFFF).coerceAtLeast(2000),
                entityKind = item.entityKind,
                entityId = item.entityId,
                eventTitle = item.eventTitle,
                title = item.title,
                subtitle = item.subtitle,
                body = item.body,
                playSound = item.playSound
            )
        }

        if (changed) {
            val trimmed = if (fired.size > 400) LinkedHashSet(fired.toList().takeLast(300)) else fired
            store.saveFiredReminderIds(trimmed)
        }
    }

    private fun fireNotificationWithWakeLock(
        notifId: Int,
        entityKind: String,
        entityId: String,
        eventTitle: String,
        title: String,
        subtitle: String,
        body: String,
        playSound: Boolean
    ) {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LaPlaceList:DaemonReminder")
        runCatching { wl?.acquire(5_000L) }
        try {
            NotificationHelper.showReminderNotification(
                context = this,
                notificationId = notifId,
                entityKind = entityKind,
                entityId = entityId,
                eventTitle = eventTitle,
                title = title,
                subtitle = subtitle,
                body = body,
                playSound = playSound
            )
        } finally {
            if (wl?.isHeld == true) runCatching { wl.release() }
        }
    }

    private fun scheduleDebouncedSync() {
        debounceSyncJob?.cancel()
        debounceSyncJob = serviceScope.launch {
            delay(250L)
            val profile = LocalStateStore(this@LaPlaceDaemonService).activeProfile() ?: return@launch
            performSync(profile.serverUrl, profile.apiKey, profile.label)
        }
    }

    private fun triggerSyncNow() {
        serviceScope.launch {
            val profile = LocalStateStore(this@LaPlaceDaemonService).activeProfile() ?: return@launch
            performSync(profile.serverUrl, profile.apiKey, profile.label)
        }
    }

    private suspend fun performSync(serverUrl: String, apiKey: String, label: String) {
        runCatching {
            val api = LaPlaceApiClient(serverUrl, apiKey)
            val snap = api.bootstrap()
            val seq = snap.syncSeq ?: snap.server.syncSeq ?: 0L
            if (seq > lastSyncedSeq) lastSyncedSeq = seq
            val store = LocalStateStore(this)
            store.saveCachedSnapshot(snap)
            store.saveDaemonHeartbeat(System.currentTimeMillis())
            promoteToForeground("实时在线（$label）")
            checkAndFireDueReminders(store)

            // Notify UI process if open
            sendBroadcast(
                Intent(ACTION_SNAPSHOT_UPDATED).setPackage(packageName)
            )
        }
    }
}
