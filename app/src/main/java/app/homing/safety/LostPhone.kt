package app.homing.safety

import android.content.Context
import android.os.Process
import app.homing.data.DatabaseHealth
import app.homing.crypto.Identity
import app.homing.data.HomingDatabase
import app.homing.data.OutboxEntity
import app.homing.data.PartnerEntity
import app.homing.data.SafetyStore
import app.homing.location.LocationService
import app.homing.security.DatabaseKeyStore
import app.homing.transport.SmsLink
import app.homing.transport.SmsPayload
import app.homing.transport.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Base64

/**
 * The partner's phone is lost or stolen: stop sending to it, ignore anything from it, and optionally
 * erase Homing on it. The erase request is signed with this phone's Ed25519 key and names the phone
 * it's for, so it can't be forged or reused; by text it's protected by the text encryption instead.
 */
object LostPhone {
    private const val PREFIX = "wipe:"

    /** The lost phone's last message: it's erasing itself, as asked at this time. */
    private const val ERASING = "erasing:"
    private const val MARKER = "erasing"
    private const val MAX_AGE_MS = 30L * 24 * 60 * 60_000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + DatabaseHealth.guard)

    /** Marks the partner's phone lost. With [erase], also asks it to erase Homing. */
    suspend fun markLost(context: Context, erase: Boolean) {
        val dao = HomingDatabase.get(context).dao()
        val partner = dao.partner() ?: return
        val me = dao.identity() ?: return
        val lost = PartnerEntity(
            partner.id, partner.displayName, partner.phoneNumber, partner.onionAddress, partner.x25519Public,
            partner.ed25519Public, partner.safetyNumber, partner.pairedAt, status = PartnerEntity.STATUS_LOST,
        )
        // Nothing still waiting to go out should reach whoever has the phone now.
        dao.together {
            dao.savePartner(lost)
            dao.clearOutbox()
        }
        if (erase) {
            val now = System.currentTimeMillis() / 1000 * 1000
            val identity = Identity(me.x25519Private, me.ed25519Private)
            val signature = identity.sign(signedBytes(now, partner.ed25519Public))
            val kind = PREFIX + now + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
            val outboxId = dao.addOutbox(OutboxEntity(createdAt = now, body = WireMessage.Event(0, now, kind).encode()))
            SafetyStore.update(context) { it.copy(wipeRequestedAt = now, wipeOutboxId = outboxId, wipeConfirmedAt = 0, wipeReachedAt = 0) }
            SmsLink.send(context, SmsPayload(SmsPayload.Kind.WIPE, time = now))
        }
        LocationService.kickLink()
    }

    fun isLost(partner: PartnerEntity?) = partner?.status == PartnerEntity.STATUS_LOST

    fun isEraseRequest(kind: String) = kind.startsWith(PREFIX)

    fun isErasing(kind: String) = kind.startsWith(ERASING)

    /**
     * The request reached the lost phone (its outbox row was confirmed), or it was accepted (that's when it
     * replies by text). Reaching it isn't erasing it: see [onErasing].
     */
    suspend fun onConfirmed(context: Context, outboxIds: List<Long>? = null, textRef: Long? = null) {
        val now = System.currentTimeMillis()
        SafetyStore.update(context) {
            when {
                it.wipeRequestedAt == 0L -> it
                outboxIds != null && it.wipeOutboxId in outboxIds && it.wipeReachedAt == 0L -> it.copy(wipeReachedAt = now)
                textRef != null && textRef == it.wipeRequestedAt && it.wipeConfirmedAt == 0L -> it.copy(wipeConfirmedAt = now)
                else -> it
            }
        }
    }

    /** The lost phone says it's erasing itself now. */
    suspend fun onErasing(context: Context, kind: String) {
        val time = kind.removePrefix(ERASING).toLongOrNull() ?: return
        SafetyStore.update(context) {
            if (it.wipeRequestedAt == time && it.wipeConfirmedAt == 0L) it.copy(wipeConfirmedAt = System.currentTimeMillis()) else it
        }
    }

    /** An erase request arrived over the internet: checked against the partner's signing key. */
    suspend fun onEraseRequest(context: Context, kind: String) {
        val parts = kind.removePrefix(PREFIX).split(':')
        if (parts.size != 2) return
        val time = parts[0].toLongOrNull() ?: return
        val signature = runCatching { Base64.getUrlDecoder().decode(parts[1]) }.getOrNull() ?: return
        val dao = HomingDatabase.get(context).dao()
        val partner = dao.partner() ?: return
        val me = dao.identity() ?: return
        val myPublic = Identity(me.x25519Private, me.ed25519Private).ed25519Public
        if (!Identity.verify(partner.ed25519Public, signedBytes(time, myPublic), signature)) return
        if (!fresh(time)) return
        markErasing(context)
        // Best effort: the partner's phone shows "erased" once this arrives.
        val sent = runCatching {
            dao.addOutbox(OutboxEntity(createdAt = System.currentTimeMillis(), body = WireMessage.Event(0, time, ERASING + time).encode()))
        }.getOrNull()
        eraseSoon(context, sent)
    }

    /** An erase request arrived by text: already authenticated by the text encryption. */
    suspend fun onEraseText(context: Context, payload: SmsPayload) {
        if (!fresh(payload.time)) return
        markErasing(context)
        // Confirm by text first (best effort), then erase.
        SmsLink.send(context, SmsPayload(SmsPayload.Kind.ACK, time = System.currentTimeMillis(), ref = payload.time))
        eraseSoon(context, null)
    }

    /** Only old requests are refused. One from "the future" is real too: this phone's clock is just slow. */
    private fun fresh(time: Long) = System.currentTimeMillis() - time <= MAX_AGE_MS

    /** Gives the link a few seconds to say so (message [lastMessage]), then erases everything Homing holds. */
    private fun eraseSoon(context: Context, lastMessage: Long?) {
        val app = context.applicationContext
        LocationService.kickLink()
        scope.launch {
            withTimeoutOrNull(10_000) {
                delay(3_000)
                while (lastMessage != null && HomingDatabase.get(app).dao().outboxItem(lastMessage) != null) delay(250)
            }
            erase(app)
        }
    }

    private fun marker(context: Context) = File(context.filesDir, MARKER)

    /** From here on the erase will happen, even if the phone is switched off first: see [finishErase]. */
    internal fun markErasing(context: Context) {
        runCatching { marker(context).createNewFile() }
    }

    /** As Homing starts: finishes an erase that was cut off. */
    fun finishErase(context: Context) {
        if (marker(context).exists()) deleteAll(context)
    }

    /**
     * Deletes Homing's keys, database, Tor files, pictures and settings, then closes the app. The offline
     * map is kept: it's public map data, and saves copying 1 GB again. Next time Homing opens, it starts
     * from setup.
     */
    fun erase(context: Context) {
        markErasing(context)
        runCatching { LocationService.stop(context) }
        runCatching { HomingDatabase.get(context).close() }
        deleteAll(context)
        Process.killProcess(Process.myPid())
    }

    /** Homing's data can't be read any more: clears it, to set up from new. */
    fun startAgain(context: Context) {
        runCatching { LocationService.stop(context) }
        HomingDatabase.close()
        deleteAll(context)
    }

    private fun deleteAll(context: Context) {
        runCatching { DatabaseKeyStore(context).destroy() }
        context.databaseList().forEach { context.deleteDatabase(it) }
        context.filesDir.listFiles()?.forEach { if (it.name != "maps" && it.name != MARKER) it.deleteRecursively() }
        context.cacheDir.deleteRecursively()
        File(context.applicationInfo.dataDir, "shared_prefs").deleteRecursively()
        marker(context).delete()
    }

    /** What's signed: a fixed label, the time, and the public key of the phone being erased. */
    internal fun signedBytes(time: Long, targetEd25519: ByteArray) = "homing/wipe/1|$time|".toByteArray() + targetEd25519
}
