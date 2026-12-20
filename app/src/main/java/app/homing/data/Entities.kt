package app.homing.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** This phone's own identity. Exactly one row (id = 0). */
@Entity(tableName = "identity")
class IdentityEntity(
    @PrimaryKey val id: Int = 0,
    val displayName: String,
    val phoneNumber: String,
    val x25519Private: ByteArray,
    val ed25519Private: ByteArray,
    val createdAt: Long,
    /** Seed for this phone's Tor onion service key. Created on first use (milestone 3). */
    val onionSeed: ByteArray? = null,
)

/** The paired partner phone. At most one row (id = 0). */
@Entity(tableName = "partner")
class PartnerEntity(
    @PrimaryKey val id: Int = 0,
    val displayName: String,
    val phoneNumber: String,
    val onionAddress: String,
    val x25519Public: ByteArray,
    val ed25519Public: ByteArray,
    val safetyNumber: String,
    val pairedAt: Long,
    val status: String = STATUS_ACTIVE,
) {
    companion object {
        const val STATUS_ACTIVE = "active"
        const val STATUS_LOST = "lost"
    }
}

/** App lock settings and PIN hashes. Exactly one row (id = 0). */
@Entity(tableName = "lock_config")
class LockConfigEntity(
    @PrimaryKey val id: Int = 0,
    val pinSalt: ByteArray,
    val pinHash: ByteArray,
    val duressSalt: ByteArray,
    val duressHash: ByteArray,
    val failedAttempts: Int = 0,
    val lockedUntil: Long = 0,
    val biometricEnabled: Boolean = false,
    /** False when no duress PIN is set; the stored duress hash is then random and can't match. */
    @ColumnInfo(defaultValue = "1") val duressEnabled: Boolean = true,
    /** Off by default: screenshots, screen recording and the recent-apps preview are blocked. */
    @ColumnInfo(defaultValue = "0") val allowScreenshots: Boolean = false,
)

/** Safety events. Unsent events are delivered once transports exist (milestone 3). */
@Entity(tableName = "events")
class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val createdAt: Long,
    val sent: Boolean = false,
) {
    companion object {
        const val TYPE_DURESS = "duress"
    }
}

/** One GPS fix. [owner] is "me" for this phone, "partner" for fixes received from the partner (milestone 3). */
@Entity(tableName = "location_points", indices = [Index(value = ["owner", "time"])])
class LocationPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val owner: String,
    val time: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float,
    val speedMps: Float?,
    val batteryPercent: Int,
    /** Where the fix came from: "gps", "passive" (worked out for another app) or "seed" (last known at start). */
    @ColumnInfo(defaultValue = "gps") val source: String = SOURCE_GPS,
) {
    companion object {
        const val OWNER_ME = "me"
        const val OWNER_PARTNER = "partner"
        const val SOURCE_GPS = "gps"
        const val SOURCE_PASSIVE = "passive"
        const val SOURCE_SEED = "seed"
    }
}

/** Counts and timings for the diagnostics page: never positions. Kept for 7 days. */
@Entity(tableName = "diagnostics", indices = [Index(value = ["time"])])
class DiagnosticEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val kind: String,
)

/** Whether location sharing has been switched on, and whether it's paused. Exactly one row (id = 0). */
@Entity(tableName = "sharing_state")
class SharingStateEntity(
    @PrimaryKey val id: Int = 0,
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val historyDays: Int = 30,
)

/** Messages waiting to be delivered to the partner's phone. Removed when the partner confirms receipt. */
@Entity(tableName = "outbox", indices = [Index(value = ["createdAt"])])
class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    /** The encoded message; its id field is filled in with this row's id when sent. */
    val body: ByteArray,
)

/** Ids of messages already received from the partner, so a resent message isn't stored twice. */
@Entity(tableName = "received_ids")
class ReceivedIdEntity(
    @PrimaryKey val remoteId: Long,
    val receivedAt: Long,
)
