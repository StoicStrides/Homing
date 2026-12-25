package app.homing.transport

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import app.homing.data.DatabaseHealth
import app.homing.crypto.Identity
import app.homing.data.HomingDatabase
import app.homing.data.PartnerEntity
import app.homing.data.SafetyStore
import app.homing.data.SmsKeysEntity
import app.homing.data.hex
import app.homing.safety.PartnerAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Emergency text messages straight to the partner's phone number, for when the internet isn't working.
 * Used only for safety events (SOS, duress, last-gasp, tests), never for routine location updates.
 *
 * Every text is end-to-end encrypted with [SmsCrypto]: the mobile networks carry it but can't read it,
 * and they see only that a short text passed between the two numbers. Hidden texts are sent to
 * Homing's own port, so they don't appear in either phone's messages app; plain texts are a fallback
 * for networks that drop hidden ones.
 */
object SmsLink {
    const val PORT: Short = 7319
    private val keysLock = Mutex()

    /** Keys moved on but not saved (storage full). Used until they can be, so no key is used twice. */
    private val unsaved = HashMap<String, SmsKeysEntity>()
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + DatabaseHealth.guard)

    fun canSend(context: Context) =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun canReceive(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    /** Seals [payload] and sends it to the partner. Returns false if texts are off or can't be sent. */
    suspend fun send(context: Context, payload: SmsPayload): Boolean {
        val dao = HomingDatabase.get(context).dao()
        // A phone marked lost gets nothing more, except the request to erase itself.
        val partner = dao.partner()?.takeIf { it.status == PartnerEntity.STATUS_ACTIVE || payload.kind == SmsPayload.Kind.WIPE } ?: return false
        val state = SafetyStore.get(context)
        if (!state.textsEnabled) return false
        if (!canSend(context)) return record(context, "Not sent: Homing isn't allowed to send texts")
        val number = partner.phoneNumber.filter { it.isDigit() || it == '+' }
        if (number.length < 6) return record(context, "Not sent: no phone number for ${partner.displayName}")

        val packet = keysLock.withLock {
            val keys = keys(context) ?: return record(context, "Not sent: keys unavailable")
            val (packet, next) = SmsCrypto.seal(SmsChain(keys.sendCounter, keys.sendKey), payload)
            saveKeys(context, SmsKeysEntity(keys.partner, sendCounter = next.counter, sendKey = next.key, receiveCounter = keys.receiveCounter, receiveKey = keys.receiveKey))
            packet
        }
        val sent = PendingIntent.getBroadcast(
            context, payload.kind.code,
            Intent(context, SmsResultReceiver::class.java).putExtra(SmsResultReceiver.EXTRA_KIND, payload.kind.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val manager = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        return runCatching {
            if (state.hiddenTexts) {
                manager.sendDataMessage(number, null, PORT, packet, sent, null)
            } else {
                manager.sendTextMessage(number, null, SmsCrypto.toText(packet), sent, null)
            }
        }.fold(
            onSuccess = { record(context, "Sending ${describe(payload.kind)}…", ok = true) },
            onFailure = { record(context, "Not sent: ${PeerLink.describe(it)}") },
        )
    }

    /** Opens a text that arrived; null if it isn't a genuine, new message from the partner. */
    suspend fun open(context: Context, packet: ByteArray): SmsPayload? = keysLock.withLock {
        val keys = keys(context) ?: return null
        val (payload, next) = SmsCrypto.open(SmsChain(keys.receiveCounter, keys.receiveKey), packet) ?: return null
        saveKeys(context, SmsKeysEntity(keys.partner, sendCounter = keys.sendCounter, sendKey = keys.sendKey, receiveCounter = next.counter, receiveKey = next.key))
        payload
    }

    private const val CATCH_UP = "texts_at:"
    private const val MAX_CATCH_UP = 10_000L

    fun isCatchUp(kind: String) = kind.startsWith(CATCH_UP)

    /**
     * What to tell the partner's phone (over the internet) about how many of its texts have arrived. If it
     * has started counting again from less, its next texts would look like repeats and be refused.
     */
    suspend fun catchUpKind(context: Context): String? = keysLock.withLock { keys(context)?.let { CATCH_UP + it.receiveCounter } }

    /** The partner's phone has had more texts from this one than this one remembers sending: carries on from there. */
    suspend fun onCatchUp(context: Context, kind: String) = keysLock.withLock {
        val reached = kind.removePrefix(CATCH_UP).toLongOrNull() ?: return@withLock
        val keys = keys(context) ?: return@withLock
        if (reached <= keys.sendCounter || reached - keys.sendCounter > MAX_CATCH_UP) return@withLock
        val next = SmsCrypto.skipTo(SmsChain(keys.sendCounter, keys.sendKey), reached)
        saveKeys(context, SmsKeysEntity(keys.partner, sendCounter = next.counter, sendKey = next.key, receiveCounter = keys.receiveCounter, receiveKey = keys.receiveKey))
    }

    private suspend fun saveKeys(context: Context, keys: SmsKeysEntity) {
        unsaved[keys.partner] = keys
        runCatching { HomingDatabase.get(context).dao().saveSmsKeys(keys) }.onSuccess { unsaved -= keys.partner }
    }

    /** The stored ratchet for this partner's phone, or the starting one worked out from the pairing keys. */
    private suspend fun keys(context: Context): SmsKeysEntity? {
        val dao = HomingDatabase.get(context).dao()
        val partner = dao.partner() ?: return null
        val id = partner.x25519Public.hex()
        unsaved[id]?.let { return it }
        dao.smsKeys(id)?.let { return it }
        val me = dao.identity() ?: return null
        val identity = Identity(me.x25519Private, me.ed25519Private)
        val (send, receive) = SmsCrypto.initialChains(identity.x25519Private, identity.x25519Public, partner.x25519Public)
        return SmsKeysEntity(id, sendCounter = send.counter, sendKey = send.key, receiveCounter = receive.counter, receiveKey = receive.key)
            .also { saveKeys(context, it) }
    }

    internal suspend fun record(context: Context, result: String, ok: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        runCatching { SafetyStore.update(context) { it.copy(lastTextResult = result, lastTextAt = now) } }
        return ok
    }

    fun describe(kind: SmsPayload.Kind) = when (kind) {
        SmsPayload.Kind.SOS, SmsPayload.Kind.SOS_START -> "SOS text"
        SmsPayload.Kind.SOS_END -> "SOS-ended text"
        SmsPayload.Kind.DURESS -> "alert text"
        SmsPayload.Kind.LAST_GASP -> "low-battery text"
        SmsPayload.Kind.ACK, SmsPayload.Kind.ACK_MUTED -> "receipt"
        SmsPayload.Kind.TEST -> "test text"
        SmsPayload.Kind.WIPE -> "erase request"
    }
}

/** Whether the phone network accepted a text Homing sent. Recorded for Settings; never includes the content. */
class SmsResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(EXTRA_KIND)?.let { runCatching { SmsPayload.Kind.valueOf(it) }.getOrNull() }
        val what = kind?.let(SmsLink::describe) ?: "Text"
        val result = when (resultCode) {
            Activity.RESULT_OK -> "${what.replaceFirstChar { it.uppercase() }} sent"
            SmsManager.RESULT_ERROR_NO_SERVICE -> "Not sent: no mobile signal"
            SmsManager.RESULT_ERROR_RADIO_OFF -> "Not sent: mobile network is off (aeroplane mode?)"
            SmsManager.RESULT_ERROR_NULL_PDU, SmsManager.RESULT_ERROR_GENERIC_FAILURE ->
                "Not sent: the network refused it (try plain texts in Settings)"
            else -> "Not sent: error $resultCode"
        }
        val pending = goAsync()
        SmsLink.scope.launch {
            try {
                SmsLink.record(context, result)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_KIND = "kind"
    }
}

/**
 * Texts arriving from the partner. Only messages that decrypt with the pairing keys are acted on;
 * anything else, including all ordinary texts, is ignored and never stored.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        if (parts.isEmpty()) return
        val packet = when (intent.action) {
            ACTION_DATA_SMS -> parts.fold(ByteArray(0)) { acc, part -> acc + (part.userData ?: ByteArray(0)) }
            Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> {
                val body = parts.joinToString("") { it.messageBody.orEmpty() }
                if (!body.startsWith(SmsCrypto.TEXT_PREFIX)) return
                SmsCrypto.fromText(body) ?: return
            }
            else -> return
        }
        if (packet.size != SmsCrypto.PACKET_SIZE) return
        val pending = goAsync()
        SmsLink.scope.launch {
            try {
                SmsLink.open(context, packet)?.let { PartnerAlerts.onText(context, it) }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val ACTION_DATA_SMS = "android.intent.action.DATA_SMS_RECEIVED"
    }
}
