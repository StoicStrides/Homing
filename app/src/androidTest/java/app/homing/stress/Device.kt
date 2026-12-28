package app.homing.stress

import android.content.Context
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.homing.crypto.Identity
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.LocationPointEntity
import app.homing.data.SafetyStore
import app.homing.location.LocationService
import app.homing.pairing.PairingPayload
import app.homing.safety.LostPhone
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosController
import app.homing.security.DatabaseKeyStore
import app.homing.transport.OnionKeys
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.security.KeyStore

/** Single steps for ci/stress.sh, which kills, reboots and changes the phone between them. Facts go to the log as "STRESS". */
class Device {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dao get() = HomingDatabase.get(context).dao()
    private fun say(text: String) { Log.i("STRESS", text) }

    /** A phone that's set up (PIN 4826), paired with a partner, and sharing. */
    @Test fun prepare() = runBlocking {
        val repo = HomingRepository(dao)
        repo.completeSetup("Toby", "+447700900001", "4826", null, false)
        val liv = Identity.generate()
        repo.confirmPairing(PairingPayload.forIdentity(liv, "Liv", "+447700900002", OnionKeys.generate().address), "123")
        repo.enableSharing()
        val now = System.currentTimeMillis()
        for ((owner, lat) in listOf("me" to 43.7731, "partner" to 43.7741)) {
            dao.addPoint(LocationPointEntity(owner = owner, time = now, latitude = lat, longitude = 11.2560, accuracyM = 8f, speedMps = null, batteryPercent = 70))
        }
        say("prepared")
    }

    @Test fun sos() = runBlocking {
        val began = System.currentTimeMillis()
        SosController.start(context, silent = false)
        say("sos start finished after ${System.currentTimeMillis() - began} ms")
        delay(12_000)
        val s = SafetyStore.get(context)
        say("sos active=${s.sosActive} serviceRunning=${LocationService.status.value.running} tor=${LocationService.torState.value} waiting=${dao.outboxCount()}")
    }

    @Test fun state() = runBlocking {
        val s = SafetyStore.get(context)
        say("state paired=${dao.partner() != null} points=${dao.pointsSince("me", 0).size} sos=${s.sosActive} waiting=${dao.outboxCount()}")
    }

    @Test fun partnerSos() = runBlocking {
        PartnerAlerts.onEvent(context, PartnerAlerts.KIND_SOS_START, System.currentTimeMillis())
        delay(1_500)
    }

    /** Phone on silent, alarm volume low, Homing in the background: the partner's SOS still rings, then puts the volume back. */
    @Test fun partnerSosOnSilent() = runBlocking {
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        val alarm = android.media.AudioManager.STREAM_ALARM
        fun rings() = audio.activePlaybackConfigurations.any { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_ALARM }
        context.startForegroundService(android.content.Intent(context, LocationService::class.java))
        for (i in 1..40) if (!LocationService.status.value.running) delay(250)
        audio.setStreamVolume(alarm, 2, 0)
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_SILENT
        delay(500)
        val before = audio.getStreamVolume(alarm)
        PartnerAlerts.onEvent(context, PartnerAlerts.KIND_SOS_START, System.currentTimeMillis())
        delay(4_000)
        val channel = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.firstOrNull { it.id == 10 }?.notification?.channelId
        val now = "silent=${audio.ringerMode == android.media.AudioManager.RINGER_MODE_SILENT} rings=${rings()} full=${audio.getStreamVolume(alarm) == audio.getStreamMaxVolume(alarm)} muted=${audio.isStreamMute(alarm)} channel=$channel"
        PartnerAlerts.onEvent(context, PartnerAlerts.KIND_SOS_END, System.currentTimeMillis() + 1_000)
        delay(1_500)
        say("alarm $now afterwards rings=${rings()} volumeBack=${audio.getStreamVolume(alarm) == before}")
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
    }

    @Test fun badPosition() = runBlocking {
        dao.addPoint(LocationPointEntity(owner = "partner", time = System.currentTimeMillis() + 1000, latitude = 200.0, longitude = 11.0, accuracyM = 8f, speedMps = null, batteryPercent = 70))
    }

    @Test fun silentWhilePaused() = runBlocking {
        fun titles() = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications
            .map { it.notification.extras.getString("android.title") + "@" + it.notification.channelId }
        fun act(action: String?) = context.startForegroundService(android.content.Intent(context, LocationService::class.java).setAction(action))
        act(null); delay(4_000); act(LocationService.ACTION_PAUSE); delay(4_000)
        say("before: ${titles()}")
        SosController.start(context, silent = true); delay(5_000)
        say("after: ${titles()}")
    }

    /** What's left if the phone's secure storage loses Homing's key (it can, after some system updates). */
    @Test fun loseKey() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("homing_db_wrapping_key")
    }

    /** Erasing, cut off after its first step (battery pulled). */
    @Test fun halfErase() {
        LostPhone.markErasing(context)
        DatabaseKeyStore(context).destroy()
    }

    /** What's waiting to go to the partner, and whether this phone thinks it's paired. */
    @Test fun outbox() = runBlocking {
        val kinds = dao.pendingOutbox(100).map { app.homing.transport.WireMessage.decode(it.body) }.filterIsInstance<app.homing.transport.WireMessage.Event>().map { it.kind.substringBefore(':') }
        say("outbox $kinds paired=${dao.partner() != null}")
    }

    @Test fun erase() = LostPhone.erase(context)

    @Test fun damageDatabase() {
        HomingDatabase.get(context).close()
        java.io.RandomAccessFile(context.getDatabasePath("homing.db"), "rw").use { it.seek(0); it.write(ByteArray(4096) { 7 }) }
        context.getDatabasePath("homing.db-wal").delete()
    }

    @Test fun files() {
        fun walk(f: File): List<String> = if (f.isDirectory) f.listFiles().orEmpty().flatMap(::walk) else listOf(f.path.removePrefix(context.applicationInfo.dataDir) + ":" + f.length())
        say("files " + walk(File(context.applicationInfo.dataDir)).filter { "code_cache" !in it }.joinToString(" "))
    }

    /** Runs Homing's own checks on each APK the script made. */
    @Test fun checkApks() {
        val phone = Class.forName("app.homing.updates.Updates\$Phone").declaredConstructors.first().apply { isAccessible = true }.newInstance(context)
        val check = phone.javaClass.getMethod("check", String::class.java, Long::class.javaPrimitiveType, File::class.java)
        File(context.filesDir, "apks").listFiles()!!.sortedBy { it.name }.forEach { file ->
            val claimed = file.name.substringAfter('-').substringBefore('.').toLong()
            val answer = runCatching { check.invoke(phone, "app.homing", claimed, file) }
            say("apk ${file.name} -> ${answer.getOrElse { "threw $it" } ?: "ACCEPTED"}")
        }
    }
}
