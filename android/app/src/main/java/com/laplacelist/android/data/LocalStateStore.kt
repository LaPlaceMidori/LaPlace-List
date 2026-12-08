package com.laplacelist.android.data

import android.content.Context
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/**
 * Atomic on-device storage inside `context.filesDir` so UI, Background Foreground Service,
 * AlarmManager Receivers, BootReceiver, and WorkManager all share the exact same profiles,
 * cached BootstrapResponse snapshot, AI config, and scheduled alarm registry — even after app exit or reboot.
 */
class LocalStateStore(context: Context) {
    private val baseDir: File = File(context.applicationContext.filesDir, "laplace_state").apply { mkdirs() }
    private val localOnlyAiDir: File = File(context.applicationContext.noBackupFilesDir, "laplace_local_ai").apply { mkdirs() }
    private val profilesFile = File(baseDir, "profiles.json")
    private val aiConfigFile = File(baseDir, "ai_config.json")
    private val aiChatHistoryFile = File(localOnlyAiDir, "ai_chat_history.json")
    private val snapshotFile = File(baseDir, "snapshot_cache.json")
    private val firedRemindersFile = File(baseDir, "fired_reminders.json")
    private val daemonHeartbeatFile = File(baseDir, "daemon_heartbeat.txt")
    private val oledTrueDarkFile = File(baseDir, "oled_true_dark.txt")

    private val lock = Any()

    companion object {
        internal fun writeAtomicToFile(file: File, text: String) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.${UUID.randomUUID()}.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }

        fun readAiChatHistoryFromFile(file: File): LocalAiChatHistory {
            if (!file.exists()) return LocalAiChatHistory()
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return LocalAiChatHistory()
            return runCatching { AppJson.decodeFromString<LocalAiChatHistory>(raw) }
                .getOrDefault(LocalAiChatHistory())
        }

        fun writeAiChatHistoryToFile(file: File, history: LocalAiChatHistory) {
            if (history.messages.isEmpty() && history.wireMessages.isEmpty()) {
                deleteAiChatHistoryFile(file)
                return
            }
            runCatching { writeAtomicToFile(file, AppJson.encodeToString(history)) }
        }

        fun deleteAiChatHistoryFile(file: File): Boolean {
            return if (file.exists()) runCatching { file.delete() }.getOrDefault(false) else true
        }
    }

    private fun writeAtomic(file: File, text: String) {
        synchronized(lock) {
            writeAtomicToFile(file, text)
        }
    }

    private fun readSafe(file: File): String? = synchronized(lock) {
        if (!file.exists()) null else runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun loadProfilesPayload(): ServerProfilesPayload {
        val raw = readSafe(profilesFile) ?: return ServerProfilesPayload()
        return runCatching { AppJson.decodeFromString<ServerProfilesPayload>(raw) }
            .getOrDefault(ServerProfilesPayload())
    }

    fun saveProfilesPayload(payload: ServerProfilesPayload) {
        runCatching { writeAtomic(profilesFile, AppJson.encodeToString(payload)) }
    }

    fun activeProfile(): ServerProfile? {
        val p = loadProfilesPayload()
        val id = p.activeProfileId ?: return null
        return p.profiles.firstOrNull { it.id == id }
    }

    fun loadAiConfig(): LocalAiConfig {
        val raw = readSafe(aiConfigFile) ?: return LocalAiConfig()
        return runCatching { AppJson.decodeFromString<LocalAiConfig>(raw) }.getOrDefault(LocalAiConfig())
    }

    fun saveAiConfig(cfg: LocalAiConfig) {
        runCatching { writeAtomic(aiConfigFile, AppJson.encodeToString(cfg)) }
    }

    fun loadAiChatHistory(): LocalAiChatHistory = synchronized(lock) {
        readAiChatHistoryFromFile(aiChatHistoryFile)
    }

    fun saveAiChatHistory(history: LocalAiChatHistory) = synchronized(lock) {
        writeAiChatHistoryToFile(aiChatHistoryFile, history)
    }

    fun clearAiChatHistory() {
        synchronized(lock) {
            deleteAiChatHistoryFile(aiChatHistoryFile)
        }
    }

    fun loadCachedSnapshot(): BootstrapResponse? {
        val raw = readSafe(snapshotFile) ?: return null
        return runCatching { AppJson.decodeFromString<BootstrapResponse>(raw) }.getOrNull()
    }

    fun saveCachedSnapshot(snapshot: BootstrapResponse) {
        runCatching { writeAtomic(snapshotFile, AppJson.encodeToString(snapshot)) }
    }

    fun clearCachedSnapshot() {
        synchronized(lock) {
            snapshotFile.delete()
            firedRemindersFile.delete()
        }
    }

    fun loadFiredReminderIds(): Set<String> {
        val raw = readSafe(firedRemindersFile) ?: return emptySet()
        return runCatching { AppJson.decodeFromString<List<String>>(raw).toSet() }.getOrDefault(emptySet())
    }

    fun saveFiredReminderIds(ids: Set<String>) {
        runCatching { writeAtomic(firedRemindersFile, AppJson.encodeToString(ids.toList())) }
    }

    fun loadDaemonHeartbeat(): Long {
        return readSafe(daemonHeartbeatFile)?.trim()?.toLongOrNull() ?: 0L
    }

    fun saveDaemonHeartbeat(tsMillis: Long) {
        runCatching { writeAtomic(daemonHeartbeatFile, tsMillis.toString()) }
    }

    fun loadOledTrueDark(): Boolean {
        return readSafe(oledTrueDarkFile)?.trim()?.equals("true", ignoreCase = true) ?: false
    }

    fun saveOledTrueDark(enabled: Boolean) {
        runCatching { writeAtomic(oledTrueDarkFile, if (enabled) "true" else "false") }
    }
}
