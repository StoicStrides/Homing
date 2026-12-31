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

        /**
         * A reading counts as solid when it came from satellites (Homing's own GPS, or another app's)
         * and claims 30 m or better. Everything else (Wi-Fi and mobile-mast estimates, or poor GPS) is rough.
         */
        fun isSolid(source: String, accuracyM: Float) =
            (source == SOURCE_GPS || source == "$SOURCE_PASSIVE:gps") && accuracyM <= 30f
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

/**
 * SOS, emergency texts and partner alerts. Exactly one row (id = 0). Changed only through [SafetyStore],
 * which reads and writes it as one step so different parts of the app can't overwrite each other.
 */
@Entity(tableName = "safety_state")
data class SafetyStateEntity(
    @PrimaryKey val id: Int = 0,
    // This phone's SOS.
    val sosActive: Boolean = false,
    /** Started by the duress PIN: nothing on this phone shows it. */
    val sosSilent: Boolean = false,
    val sosStartedAt: Long = 0,
    /** The outbox row carrying the SOS start, so its acknowledgement can be spotted. */
    val sosOutboxId: Long = 0,
    /** When the partner's phone confirmed it received the SOS, and how ("internet" or "text"). */
    val sosDeliveredAt: Long = 0,
    val sosDeliveredVia: String = "",
    val lastSosTextAt: Long = 0,
    // Emergency texts.
    val textsEnabled: Boolean = true,
    /** Hidden texts go to Homing directly and don't show in either messages app; plain texts are the fallback. */
    val hiddenTexts: Boolean = true,
    val lastTextResult: String = "",
    val lastTextAt: Long = 0,
    val testTextSentAt: Long = 0,
    val testTextConfirmedAt: Long = 0,
    // Partner alerts.
    /** Minutes of silence before a lost-contact alert; 0 turns it off. */
    val lostContactMinutes: Int = 30,
    val partnerLastHeardAt: Long = 0,
    val lostContactAlertedAt: Long = 0,
    val partnerSosActive: Boolean = false,
    val partnerSosStartedAt: Long = 0,
    /** The partner's SOS came from their duress PIN, so they may not be able to talk freely. */
    val partnerSosDuress: Boolean = false,
    /** The partner's last finished SOS, so a late message from it can't start it again. */
    @ColumnInfo(defaultValue = "0") val partnerSosOverFrom: Long = 0,
    @ColumnInfo(defaultValue = "0") val partnerSosOverTo: Long = 0,
    val lastGaspAt: Long = 0,
    // Lost or stolen partner phone: an erase request, and when that phone confirmed it.
    @ColumnInfo(defaultValue = "0") val wipeRequestedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val wipeOutboxId: Long = 0,
    @ColumnInfo(defaultValue = "0") val wipeConfirmedAt: Long = 0,
    /** When the request reached the lost phone; [wipeConfirmedAt] is only set once it says it's erasing. */
    @ColumnInfo(defaultValue = "0") val wipeReachedAt: Long = 0,
    // Walk me home on this phone.
    @ColumnInfo(defaultValue = "0") val walkActive: Boolean = false,
    @ColumnInfo(defaultValue = "0") val walkStartedAt: Long = 0,
    @ColumnInfo(defaultValue = "") val walkDestinationId: String = "",
    @ColumnInfo(defaultValue = "0") val walkLastMoveAt: Long = 0,
    /** When "Are you OK?" was asked; 0 if not waiting for an answer. */
    @ColumnInfo(defaultValue = "0") val walkCheckAskedAt: Long = 0,
    // The partner's walk.
    @ColumnInfo(defaultValue = "0") val partnerWalkActive: Boolean = false,
    @ColumnInfo(defaultValue = "0") val partnerWalkStartedAt: Long = 0,
    @ColumnInfo(defaultValue = "") val partnerWalkDestinationId: String = "",
)

/**
 * Where each direction of the emergency-text key ratchet has got to, one row per phone ever paired.
 * Kept after unpairing: if the same phone is paired again, both carry on from where they were.
 */
@Entity(tableName = "sms_keys")
class SmsKeysEntity(
    /** Whose: the other phone's X25519 public key, in hex. */
    @PrimaryKey val partner: String,
    val sendCounter: Long,
    val sendKey: ByteArray,
    val receiveCounter: Long,
    val receiveKey: ByteArray,
)

/**
 * A phone this one used to be paired with. Kept for 30 days, so an erase request still reaches a lost
 * phone after its replacement is paired, and so a replacement for the same person keeps their history.
 */
@Entity(tableName = "past_partners")
class PastPartnerEntity(
    /** Its X25519 public key, in hex. */
    @PrimaryKey val partner: String,
    val displayName: String,
    val phoneNumber: String,
    val onionAddress: String,
    val x25519Public: ByteArray,
    val replacedAt: Long,
    /** An erase request it hasn't confirmed yet, with the message id it was first sent under. */
    val eraseBody: ByteArray? = null,
    val eraseId: Long = 0,
)

/**
 * A marked place, shared between both phones. [updatedAt] decides which edit wins; deleted places are
 * kept (as [deleted]) so the deletion reaches the other phone. The alert choices are this phone's own.
 */
@Entity(tableName = "places")
data class PlaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusM: Int,
    val updatedAt: Long,
    val deleted: Boolean = false,
    /** Notify this phone when the partner arrives at or leaves this place. */
    val notifyArrive: Boolean = true,
    val notifyLeave: Boolean = false,
    /** More circles making up the same place, as "lat,lon,radius;…" (the first circle is latitude/longitude/radiusM). */
    @ColumnInfo(defaultValue = "") val extraAreas: String = "",
)

/** Which marked place each person is at right now ([owner] is "me" or "partner"), and since when. */
@Entity(tableName = "presence")
data class PresenceEntity(
    @PrimaryKey val owner: String,
    val placeId: String?,
    val since: Long,
)

/**
 * A small picture (about 160 px, WebP, no metadata). [key] is "avatar:me", "avatar:partner" or
 * "item:<item id>". Shared only with the partner's phone.
 */
@Entity(tableName = "pictures")
class PictureEntity(
    @PrimaryKey val key: String,
    val image: ByteArray,
    val updatedAt: Long,
)

/**
 * Something you carry, like keys, shared between both phones so you can see who has what.
 * [holder] is "me", "partner" or "none" (left somewhere: a marked place or a spot).
 */
@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey val id: String,
    val name: String,
    val emoji: String,
    val holder: String,
    val leftPlaceId: String? = null,
    val leftLatitude: Double? = null,
    val leftLongitude: Double? = null,
    /** Ask "Got your …?" when leaving the place it was left at. */
    val remind: Boolean = true,
    val hasPicture: Boolean = false,
    val updatedAt: Long,
    val deleted: Boolean = false,
) {
    companion object {
        const val HOLDER_ME = "me"
        const val HOLDER_PARTNER = "partner"
        const val HOLDER_NONE = "none"
    }
}

/**
 * Where this phone thought it was when its owner said they'd arrived at a place, but it didn't show it there.
 * Indoors a phone is often wrong in the same way each time. Stays on this phone, as others are wrong differently.
 */
@Entity(tableName = "arrival_spots")
data class ArrivalSpotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val placeId: String,
    val latitude: Double,
    val longitude: Double,
    val radiusM: Int,
    val learnedAt: Long,
)

/** A spot where a street on the offline map can't be passed any more (see places.ClosedRoads). */
@Entity(tableName = "closed_roads")
data class ClosedRoadEntity(
    @PrimaryKey val id: String,
    val latitude: Double,
    val longitude: Double,
    val updatedAt: Long,
    val deleted: Boolean = false,
)

/**
 * A timeline correction (see places.Correction). [owner] is whose timeline: "me", or "partner" for
 * corrections made on the partner's phone. [placeId] null means the positions were wrong and are left out.
 */
@Entity(tableName = "corrections")
data class CorrectionEntity(
    @PrimaryKey val id: String,
    val owner: String,
    val start: Long,
    val end: Long,
    val placeId: String?,
    val updatedAt: Long,
    val deleted: Boolean = false,
    /**
     * Where the wrong stop appeared, when the correction was for a stop at no marked place. Homing learns
     * these as false spots: rough readings landing there later are treated as being at [placeId].
     */
    val spotLat: Double? = null,
    val spotLon: Double? = null,
)

/** How a phone's key is written where it names a row. */
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
