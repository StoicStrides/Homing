package app.homing.stress

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.homing.crypto.Identity
import app.homing.data.HomingDao
import app.homing.data.HomingDatabase
import app.homing.data.IdentityEntity
import app.homing.data.PartnerEntity
import app.homing.data.SharingStateEntity
import app.homing.transport.OnionKeys
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

/** Homing's real logic and tables with a throwaway, unencrypted database. */
class World(partnerIdentity: Identity = Identity.generate(), paired: Boolean = true) {
    val context: Context = ApplicationProvider.getApplicationContext<Application>()
    val me = Identity.generate()
    val partner = partnerIdentity
    val db: HomingDatabase = Room.inMemoryDatabaseBuilder(context, HomingDatabase::class.java).allowMainThreadQueries().build()
    val dao: HomingDao get() = db.dao()

    init {
        use(db)
        runBlocking {
            dao.saveIdentity(IdentityEntity(displayName = "Toby", phoneNumber = "+447700900001", x25519Private = me.x25519Private, ed25519Private = me.ed25519Private, createdAt = 1, onionSeed = OnionKeys.generate().seed))
            dao.saveSharingState(SharingStateEntity(enabled = true))
            if (paired) dao.savePartner(partnerRow(partner))
        }
    }

    fun partnerRow(p: Identity, name: String = "Liv") = PartnerEntity(
        displayName = name, phoneNumber = "+447700900002", onionAddress = OnionKeys.generate().address,
        x25519Public = p.x25519Public, ed25519Public = p.ed25519Public, safetyNumber = "0", pairedAt = 1,
    )

    fun notifications() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence("android.title").toString() }

    companion object {
        /** Makes [db] the database every part of Homing uses. */
        fun use(db: HomingDatabase?) {
            HomingDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, db)
        }
    }
}
