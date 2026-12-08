package com.laplacelist.android

import android.app.NotificationManager
import android.media.AudioManager
import com.laplacelist.android.background.NotificationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for automatic Android / HyperOS reminder notification sound routing,
 * Xiaomi family detection, and ringer/DND direct audio policy.
 */
class NotificationSoundPolicyTest {

    @Test
    fun xiaomiHyperOsBrandDetection_matchesXiaomiFamilyOnly() {
        assertTrue(NotificationHelper.isXiaomiHyperOsBrand("Xiaomi", "Redmi"))
        assertTrue(NotificationHelper.isXiaomiHyperOsBrand("xiaomi", "xiaomi"))
        assertTrue(NotificationHelper.isXiaomiHyperOsBrand("XIAOMI", "POCO"))
        assertTrue(NotificationHelper.isXiaomiHyperOsBrand("Unknown", "redmi"))
        assertTrue(NotificationHelper.isXiaomiHyperOsBrand("BlackShark", "blackshark"))

        assertFalse(NotificationHelper.isXiaomiHyperOsBrand("Google", "google"))
        assertFalse(NotificationHelper.isXiaomiHyperOsBrand("samsung", "samsung"))
        assertFalse(NotificationHelper.isXiaomiHyperOsBrand("OnePlus", "OnePlus"))
        assertFalse(NotificationHelper.isXiaomiHyperOsBrand("OPPO", "OPPO"))
        assertFalse(NotificationHelper.isXiaomiHyperOsBrand(null, null))
        assertFalse(NotificationHelper.isXiaomiHyperOsBrand("  ", ""))
    }

    @Test
    fun directAudioPolicy_respectsRingerModeAndDndInterruptionFilter() {
        val dndOffFilters = listOf(
            NotificationManager.INTERRUPTION_FILTER_ALL,
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        )
        val dndActiveFilters = listOf(
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS
        )

        for (filter in dndOffFilters) {
            assertFalse(NotificationHelper.isDndSilencingNotifications(filter))

            // Normal ringer -> play sound + vibrate
            assertTrue(NotificationHelper.shouldPlayDirectSound(AudioManager.RINGER_MODE_NORMAL, filter))
            assertTrue(NotificationHelper.shouldVibrateDirect(AudioManager.RINGER_MODE_NORMAL, filter))

            // Vibrate ringer -> skip sound, vibrate only
            assertFalse(NotificationHelper.shouldPlayDirectSound(AudioManager.RINGER_MODE_VIBRATE, filter))
            assertTrue(NotificationHelper.shouldVibrateDirect(AudioManager.RINGER_MODE_VIBRATE, filter))

            // Silent ringer -> neither sound nor vibration
            assertFalse(NotificationHelper.shouldPlayDirectSound(AudioManager.RINGER_MODE_SILENT, filter))
            assertFalse(NotificationHelper.shouldVibrateDirect(AudioManager.RINGER_MODE_SILENT, filter))
        }

        // Any active DND mode suppresses both direct sound and vibration regardless of ringer mode
        val allRingerModes = listOf(
            AudioManager.RINGER_MODE_NORMAL,
            AudioManager.RINGER_MODE_VIBRATE,
            AudioManager.RINGER_MODE_SILENT
        )
        for (filter in dndActiveFilters) {
            assertTrue(NotificationHelper.isDndSilencingNotifications(filter))
            for (ringer in allRingerModes) {
                assertFalse(NotificationHelper.shouldPlayDirectSound(ringer, filter))
                assertFalse(NotificationHelper.shouldVibrateDirect(ringer, filter))
            }
        }
    }

    @Test
    fun reminderChannelRouting_preventsDoubleRingingAndUsesV2SoundChannel() {
        assertEquals("laplace_schedule_reminders_sound_v2", NotificationHelper.CHANNEL_REMINDER_SOUND)

        // Xiaomi/HyperOS with sound enabled -> silent channel + direct audio (zero double-ringing)
        assertEquals(
            NotificationHelper.CHANNEL_REMINDER_SILENT,
            NotificationHelper.resolveReminderChannelId(playSound = true, isXiaomiHyperOs = true)
        )

        // Non-Xiaomi with sound enabled -> v2 sound channel
        assertEquals(
            NotificationHelper.CHANNEL_REMINDER_SOUND,
            NotificationHelper.resolveReminderChannelId(playSound = true, isXiaomiHyperOs = false)
        )

        // Sound disabled -> silent channel on all devices
        assertEquals(
            NotificationHelper.CHANNEL_REMINDER_SILENT,
            NotificationHelper.resolveReminderChannelId(playSound = false, isXiaomiHyperOs = true)
        )
        assertEquals(
            NotificationHelper.CHANNEL_REMINDER_SILENT,
            NotificationHelper.resolveReminderChannelId(playSound = false, isXiaomiHyperOs = false)
        )
    }
}
