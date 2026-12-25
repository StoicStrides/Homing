package app.homing.stress

import android.telephony.SmsManager
import androidx.room.Room
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.IdentityEntity
import app.homing.pairing.PairingPayload
import app.homing.transport.OnionKeys
import app.homing.transport.SmsLink
import app.homing.transport.SmsPayload
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

/** Lets Homing send texts in the test, and reads what it sent. */
class Texts(private val w: World) {
    init {
        shadowOf(w.context.packageManager).setSystemFeature("android.hardware.telephony.messaging", true)
        shadowOf(w.context as android.app.Application).grantPermissions(android.Manifest.permission.SEND_SMS, android.Manifest.permission.RECEIVE_SMS)
    }

    private val shadow get() = shadowOf(w.context.getSystemService(SmsManager::class.java))
    private var count = 0

    /** The last hidden text's contents. */
    fun last(): ByteArray = shadow.lastSentDataMessageParams!!.data

    fun sent(): Int = if (runCatching { shadow.lastSentDataMessageParams }.getOrNull() != null) 1 else 0
}

/** The partner's phone, with its own database, so the same code can be run as either side. */
class OtherPhone(private val w: World) {
    private val db: HomingDatabase = Room.inMemoryDatabaseBuilder(w.context, HomingDatabase::class.java).allowMainThreadQueries().build()

    init {
        runBlocking {
            db.dao().saveIdentity(IdentityEntity(displayName = "Liv", phoneNumber = "+447700900002", x25519Private = w.partner.x25519Private, ed25519Private = w.partner.ed25519Private, createdAt = 1, onionSeed = OnionKeys.generate().seed))
            db.dao().savePartner(w.partnerRow(w.me, "Toby"))
        }
    }

    private fun <T> here(block: suspend () -> T): T {
        World.use(db)
        try {
            return runBlocking { block() }
        } finally {
            World.use(w.db)
        }
    }

    fun opens(packet: ByteArray): SmsPayload? = here { SmsLink.open(w.context, packet) }

    /** What it tells the first phone about the texts it's had. */
    fun catchUp(): String = here { SmsLink.catchUpKind(w.context)!! }

    /** Scans the first phone's code again, as pairing asks for. */
    fun scansAgain(other: World) = here {
        HomingRepository(db.dao()).confirmPairing(PairingPayload.forIdentity(other.me, "Toby", "+447700900001", OnionKeys.generate().address), "0")
    }
}
