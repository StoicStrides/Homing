package app.homing.safety

import android.content.Context
import android.os.BatteryManager
import app.homing.data.DatabaseHealth
import app.homing.data.EventEntity
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.OutboxEntity
import app.homing.data.PartnerEntity
import app.homing.data.SafetyStore
import app.homing.data.SpareSpace
import app.homing.location.LocationService
import app.homing.transport.SmsLink
import app.homing.transport.SmsPayload
import app.homing.transport.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * This phone's SOS. Starting one tells the partner straight away over the internet and by text,
 * then the location service shares every 10 seconds until it's ended with the main PIN.
 */
object SosController {
    /** SOS work runs here rather than in a screen's scope, so closing the screen can't cut it short. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + DatabaseHealth.guard)

    /** Runs [block] in [scope] and waits for it; if the caller is cancelled, the work still finishes. */
    suspend fun run(block: suspend () -> Unit) = scope.launch { block() }.join()

    private val lock = Mutex()

    /** How often a text update is sent during an SOS, when the internet link isn't getting through. */
    const val TEXT_INTERVAL_MS = 2 * 60_000L

    /**
     * Starts an SOS. [silent] SOS (from the duress PIN) shows nothing on this phone. If an SOS is already
     * running, a duress start still tells the partner that the duress PIN was used.
     */
    suspend fun start(context: Context, silent: Boolean, duress: Boolean = false): Unit = lock.withLock {
        SpareSpace.release(context)
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        val current = SafetyStore.get(context)
        if (current.sosActive) {
            if (duress) tellDuress(context, current.sosStartedAt)
            if (!silent && current.sosSilent) SafetyStore.update(context) { it.copy(sosSilent = false) }
            return@withLock
        }
        val kind = if (duress) PartnerAlerts.KIND_DURESS else PartnerAlerts.KIND_SOS_START
        // Each step stands alone: whatever fails, the rest still goes, above all the text.
        val outboxId = runCatching { queue(context, kind, now) }.getOrDefault(0)
        runCatching {
            SafetyStore.update(context) {
                it.copy(
                    sosActive = true, sosSilent = silent, sosStartedAt = now, sosOutboxId = outboxId,
                    sosDeliveredAt = 0, sosDeliveredVia = "", lastSosTextAt = now,
                )
            }
        }
        runCatching { LocationService.start(context) }
        LocationService.kickLink()
        runCatching { text(context, if (duress) SmsPayload.Kind.DURESS else SmsPayload.Kind.SOS_START, time = now, ref = now) }
        runCatching { HomingDatabase.get(context).dao().addEvent(EventEntity(type = kind, createdAt = now)) }
    }

    /** If the SOS couldn't be queued for the internet when it started (or a new phone was paired since), queues it now. */
    suspend fun requeue(context: Context) = lock.withLock {
        val state = SafetyStore.get(context)
        if (!state.sosActive || state.sosOutboxId != 0L) return@withLock
        val id = queue(context, if (state.sosSilent) PartnerAlerts.KIND_DURESS else PartnerAlerts.KIND_SOS_START, state.sosStartedAt)
        if (id != 0L) SafetyStore.update(context) { it.copy(sosOutboxId = id) }
    }

    /** Ends the SOS (after the main PIN) and tells the partner. */
    suspend fun end(context: Context): Unit = lock.withLock {
        val state = SafetyStore.get(context)
        if (!state.sosActive) return@withLock
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        HomingDatabase.get(context).dao().addEvent(EventEntity(type = PartnerAlerts.KIND_SOS_END, createdAt = now))
        queue(context, PartnerAlerts.KIND_SOS_END, now)
        SafetyStore.update(context) { it.copy(sosActive = false, sosSilent = false) }
        LocationService.kickLink()
        text(context, SmsPayload.Kind.SOS_END, time = now, ref = state.sosStartedAt)
        WalkController.onSosEnded(context)
    }

    /**
     * Someone made this phone "end" the SOS with the duress PIN: it looks ended here, but carries on
     * silently and the partner is told the duress PIN was used.
     */
    suspend fun endUnderDuress(context: Context) {
        val state = SafetyStore.get(context)
        if (!state.sosActive) return start(context, silent = true, duress = true)
        SafetyStore.update(context) { it.copy(sosSilent = true) }
        tellDuress(context, state.sosStartedAt)
    }

    /** A routine text update during an SOS, with the latest position. */
    suspend fun textUpdate(context: Context) {
        val state = SafetyStore.get(context)
        if (!state.sosActive) return
        SafetyStore.update(context) { it.copy(lastSosTextAt = System.currentTimeMillis()) }
        text(context, SmsPayload.Kind.SOS, time = System.currentTimeMillis(), ref = state.sosStartedAt)
    }

    /** Sends a test text; the partner's phone replies automatically. */
    suspend fun sendTestText(context: Context): Boolean {
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        SafetyStore.update(context) { it.copy(testTextSentAt = now, testTextConfirmedAt = 0) }
        return SmsLink.send(context, SmsPayload(SmsPayload.Kind.TEST, time = now))
    }

    private suspend fun tellDuress(context: Context, startedAt: Long) {
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        runCatching { queue(context, PartnerAlerts.KIND_DURESS, now) }
        LocationService.kickLink()
        runCatching { text(context, SmsPayload.Kind.DURESS, time = now, ref = startedAt) }
        runCatching { HomingDatabase.get(context).dao().addEvent(EventEntity(type = PartnerAlerts.KIND_DURESS, createdAt = now)) }
    }

    /** Events that go ahead of any backlog. */
    fun isUrgent(kind: String) = kind == PartnerAlerts.KIND_SOS_START || kind == PartnerAlerts.KIND_SOS_END || kind == PartnerAlerts.KIND_DURESS ||
        kind == PartnerAlerts.KIND_SOS_MUTED || kind == PartnerAlerts.KIND_LAST_GASP || WalkController.isWalkEvent(kind)

    /** Puts an event in the outbox for the internet link. Returns its row id, or 0 if not paired. */
    internal suspend fun queue(context: Context, kind: String, time: Long): Long {
        val dao = HomingDatabase.get(context).dao()
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return 0
        return dao.addOutbox(OutboxEntity(createdAt = time, body = WireMessage.Event(0, time, kind).encode()))
    }

    /** Sends an emergency text with this phone's latest position. */
    internal suspend fun text(context: Context, kind: SmsPayload.Kind, time: Long, ref: Long) {
        val point = HomingDatabase.get(context).dao().latestPoint(LocationPointEntity.OWNER_ME)
        SmsLink.send(
            context,
            SmsPayload(
                kind, time = time, latitude = point?.latitude, longitude = point?.longitude,
                accuracyM = point?.accuracyM?.toInt() ?: 0, batteryPercent = battery(context), ref = ref,
            ),
        )
    }

    private fun battery(context: Context) =
        context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
}
