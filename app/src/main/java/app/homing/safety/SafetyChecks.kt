package app.homing.safety

import android.content.Context
import app.homing.data.HomingDatabase
import app.homing.data.PartnerEntity
import app.homing.data.SafetyStore
import app.homing.transport.SmsPayload

/** Lost-contact alerts: decides from the last time anything arrived from the partner's phone. */
object LostContact {
    enum class Decision { ALERT, CLEAR, NOTHING }

    /** Minutes of silence before an alert while the partner has an SOS running. */
    const val SOS_MINUTES = 5

    fun decide(
        now: Long,
        heardAt: Long,
        alertedAt: Long,
        thresholdMinutes: Int,
        partnerPaused: Boolean,
        partnerSos: Boolean,
    ): Decision {
        val threshold = if (partnerSos) SOS_MINUTES else thresholdMinutes
        val silent = heardAt > 0 && threshold > 0 && (!partnerPaused || partnerSos) &&
            now - heardAt >= threshold * 60_000L
        return when {
            silent && alertedAt < heardAt -> Decision.ALERT
            !silent && alertedAt != 0L -> Decision.CLEAR
            else -> Decision.NOTHING
        }
    }

    suspend fun check(context: Context, thisPhoneOffline: Boolean, now: Long = System.currentTimeMillis()) {
        val dao = HomingDatabase.get(context).dao()
        val partner = dao.partner()?.takeIf { it.status == PartnerEntity.STATUS_ACTIVE } ?: return
        // Heard from "in the future": this phone's clock was wrong then. Count from now instead.
        val state = SafetyStore.update(context) { if (it.partnerLastHeardAt > now + 60_000) it.copy(partnerLastHeardAt = now) else it }
        val paused = dao.latestEventOfTypes(listOf("partner_paused", "partner_resumed"))?.type == "partner_paused"
        // During the partner's SOS or walk, a shorter silence is worth an alert.
        val urgent = state.partnerSosActive || state.partnerWalkActive
        when (decide(now, state.partnerLastHeardAt, state.lostContactAlertedAt, state.lostContactMinutes, paused, urgent)) {
            Decision.ALERT -> {
                SafetyStore.update(context) { it.copy(lostContactAlertedAt = now) }
                PartnerAlerts.lostContact(context, partner.displayName, (now - state.partnerLastHeardAt) / 60_000, thisPhoneOffline)
            }
            Decision.CLEAR -> {
                SafetyStore.update(context) { it.copy(lostContactAlertedAt = 0) }
                PartnerAlerts.clearLostContact(context)
            }
            Decision.NOTHING -> Unit
        }
    }
}

/** A final position for the partner when this phone's battery is nearly flat, or it's switching off. */
object LastGasp {
    const val BATTERY_PERCENT = 5

    /** At most one low-battery message in this long, so a battery hovering at 5% doesn't repeat it. */
    const val REPEAT_MS = 6 * 60 * 60_000L

    fun shouldSendForBattery(percent: Int, charging: Boolean, lastSentAt: Long, now: Long) =
        percent in 1..BATTERY_PERCENT && !charging && (now - lastSentAt >= REPEAT_MS || lastSentAt > now)

    suspend fun send(context: Context) {
        val dao = HomingDatabase.get(context).dao()
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return
        if (dao.sharingState()?.enabled != true) return
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        SafetyStore.update(context) { it.copy(lastGaspAt = now) }
        SosController.queue(context, PartnerAlerts.KIND_LAST_GASP, now)
        app.homing.location.LocationService.kickLink()
        SosController.text(context, SmsPayload.Kind.LAST_GASP, time = now, ref = 0)
    }
}
