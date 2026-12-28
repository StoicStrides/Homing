package app.homing.stress

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosAlarm
import app.homing.safety.SosAlarmReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowMediaPlayer
import java.util.concurrent.TimeUnit

/** The partner's SOS rings like an alarm clock, whatever the ringer is set to, and leaves the volume as it was. */
@RunWith(RobolectricTestRunner::class)
class SosAlarmTest {
    private val players = ArrayList<ShadowMediaPlayer>()
    private lateinit var w: World
    private val audio get() = w.context.getSystemService(AudioManager::class.java)
    private val ringing get() = players.any { runCatching { it.state == ShadowMediaPlayer.State.STARTED }.getOrDefault(false) }
    private val volume get() = audio.getStreamVolume(AudioManager.STREAM_ALARM)
    private val most get() = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)

    @Before fun setUp() {
        w = World()
        // (A long sound: the imitation player gets stuck going round a short one.)
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(3_600_000, 0) }
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 2, 0)
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
    }

    @After fun tearDown() = SosAlarm.stop(w.context)

    private fun sos(at: Long = 1_800_000_000_000L) = runBlocking { PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, at) }

    @Test fun ringsAtFullVolumeOnSilentUntilTheSosEnds() {
        sos()
        assertTrue(ringing)
        assertEquals(most, volume)
        assertEquals(AudioManager.RINGER_MODE_SILENT, audio.ringerMode)
        runBlocking { PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_END, 1_800_000_060_000L) }
        assertFalse(ringing)
        assertEquals(2, volume)
    }

    @Test fun stopsWhenAnsweredFromTheNotificationOrInHoming() {
        sos()
        SosAlarmReceiver().onReceive(w.context, android.content.Intent())
        assertFalse(ringing)
        assertEquals(2, volume)
        sos(1_800_000_100_000L)
        assertTrue(ringing)
        SosAlarm.answered(w.context)
        assertFalse(ringing)
    }

    @Test fun givesUpInTheEnd() {
        sos()
        ShadowLooper.idleMainLooper(SosAlarm.LASTS_MS - 1_000, TimeUnit.MILLISECONDS)
        assertTrue(ringing)
        ShadowLooper.idleMainLooper(2_000, TimeUnit.MILLISECONDS)
        assertFalse(ringing)
        assertEquals(2, volume)
    }

    @Test fun aVolumeChosenMeanwhileIsLeftAlone() {
        sos()
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 4, 0)
        SosAlarm.stop(w.context)
        assertEquals(4, volume)
    }

    @Test fun aTestIsShortAndNeverCutsARealAlarm() {
        SosAlarm.start(w.context, SosAlarm.TEST_MS, test = true)
        assertTrue(ringing)
        ShadowLooper.idleMainLooper(SosAlarm.TEST_MS + 100, TimeUnit.MILLISECONDS)
        assertFalse(ringing)
        sos()
        SosAlarm.start(w.context, SosAlarm.TEST_MS, test = true)
        ShadowLooper.idleMainLooper(SosAlarm.TEST_MS * 5, TimeUnit.MILLISECONDS)
        assertTrue(ringing)
    }

    @Test fun carriesOnAfterHomingIsRestartedUnlessAnsweredOrOver() {
        fun leftover(volumeBefore: Int) = w.context.getSharedPreferences("sos_alarm", Context.MODE_PRIVATE).edit()
            .putLong("until", System.currentTimeMillis() + 300_000).putInt("volumeBefore", volumeBefore).commit()
        leftover(3)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, most, 0)
        SosAlarm.resume(w.context, sosActive = true)
        assertTrue(ringing)
        SosAlarm.stop(w.context)
        assertEquals(3, volume)
        SosAlarm.resume(w.context, sosActive = true)
        assertFalse(ringing)
        leftover(3)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, most, 0)
        SosAlarm.resume(w.context, sosActive = false)
        assertFalse(ringing)
        assertEquals(3, volume)
    }

    /** With notifications off there'd be no telling what the noise is; the other phone is told instead. */
    @Test fun notificationsOffStaysQuietAndSaysSo() {
        shadowOf(w.context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        sos()
        assertFalse(ringing)
        assertFalse(PartnerAlerts.canAlert(w.context))
    }

    /** Without the sharing service Homing could be stopped any moment, so the notification makes the sound too. */
    @Test fun theNotificationBacksItUpWhenHomingMayNotKeepRunning() {
        sos()
        val shown = w.context.getSystemService(NotificationManager::class.java).activeNotifications.single { it.id == 10 }
        assertEquals("partner_sos", shown.notification.channelId)
    }
}
