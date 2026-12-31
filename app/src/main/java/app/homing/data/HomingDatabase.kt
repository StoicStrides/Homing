package app.homing.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.homing.security.DatabaseKeyStore
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Dao
interface HomingDao {
    @Query("SELECT * FROM identity WHERE id = 0")
    suspend fun identity(): IdentityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveIdentity(identity: IdentityEntity)

    @Query("SELECT * FROM partner WHERE id = 0")
    fun partnerFlow(): Flow<PartnerEntity?>

    @Query("SELECT * FROM partner WHERE id = 0")
    suspend fun partner(): PartnerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePartner(partner: PartnerEntity)

    @Query("DELETE FROM partner")
    suspend fun deletePartner()

    @Query("SELECT * FROM lock_config WHERE id = 0")
    suspend fun lockConfig(): LockConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveLockConfig(config: LockConfigEntity)

    @Query("UPDATE lock_config SET failedAttempts = :failed, lockedUntil = :lockedUntil WHERE id = 0")
    suspend fun updateAttempts(failed: Int, lockedUntil: Long)

    @Query("UPDATE lock_config SET duressSalt = :salt, duressHash = :hash, duressEnabled = :enabled WHERE id = 0")
    suspend fun setDuress(salt: ByteArray, hash: ByteArray, enabled: Boolean)

    @Query("UPDATE lock_config SET allowScreenshots = :allowed WHERE id = 0")
    suspend fun setAllowScreenshots(allowed: Boolean)

    @Query("UPDATE lock_config SET biometricEnabled = :enabled WHERE id = 0")
    suspend fun setBiometric(enabled: Boolean)

    @Insert
    suspend fun addEvent(event: EventEntity)

    @Insert
    suspend fun addPoint(point: LocationPointEntity)

    @Query("SELECT * FROM location_points WHERE owner = :owner$ON_EARTH ORDER BY time DESC LIMIT 1")
    fun latestPointFlow(owner: String): Flow<LocationPointEntity?>

    @Query("SELECT * FROM location_points WHERE owner = :owner AND time >= :since$ON_EARTH ORDER BY time")
    suspend fun pointsSince(owner: String, since: Long): List<LocationPointEntity>

    @Query("DELETE FROM location_points WHERE owner = :owner AND time > :after")
    suspend fun deletePointsAfter(owner: String, after: Long)

    @Query("DELETE FROM location_points WHERE owner = :owner")
    suspend fun deletePointsOf(owner: String)

    @Query("DELETE FROM location_points WHERE time < :before")
    suspend fun deletePointsBefore(before: Long): Int

    @Insert
    suspend fun addOutbox(item: OutboxEntity): Long

    @Query("SELECT * FROM outbox ORDER BY id LIMIT :limit")
    suspend fun pendingOutbox(limit: Int): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun outboxAfter(afterId: Long, limit: Int): List<OutboxEntity>

    @Query("DELETE FROM outbox WHERE id IN (:ids)")
    suspend fun deleteOutbox(ids: List<Long>)

    /** Only old locations are dropped unsent. Everything else waits as long as it takes. */
    @Query("DELETE FROM outbox WHERE createdAt < :before AND substr(body, 1, 1) = x'01'")
    suspend fun deleteOldLocationsFromOutbox(before: Long)

    @Query("SELECT * FROM outbox WHERE id > :afterId AND substr(body, 1, 1) = x'03' ORDER BY id")
    suspend fun outboxEventsAfter(afterId: Long): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE id > :afterId ORDER BY id DESC LIMIT 1")
    suspend fun newestInOutbox(afterId: Long): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE id = :id")
    suspend fun outboxItem(id: Long): OutboxEntity?

    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun outboxCount(): Int

    @Query("SELECT COUNT(*) FROM received_ids WHERE remoteId = :remoteId")
    suspend fun countReceived(remoteId: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markReceived(item: ReceivedIdEntity): Long

    @Query("DELETE FROM received_ids WHERE receivedAt < :before")
    suspend fun deleteReceivedBefore(before: Long)

    @Query("UPDATE identity SET onionSeed = :seed WHERE id = 0")
    suspend fun setOnionSeed(seed: ByteArray)

    /** The last to arrive, whatever the time on it: the other phone's clock may have been wrong. */
    @Query("SELECT * FROM events WHERE type IN (:types) ORDER BY id DESC LIMIT 1")
    fun latestEventOfTypesFlow(types: List<String>): Flow<EventEntity?>

    @Query("DELETE FROM outbox")
    suspend fun clearOutbox()

    @Query("DELETE FROM received_ids")
    suspend fun clearReceived()

    @Insert
    suspend fun addDiagnostic(event: DiagnosticEventEntity)

    @Query("SELECT * FROM diagnostics WHERE time >= :since ORDER BY time")
    suspend fun diagnosticsSince(since: Long): List<DiagnosticEventEntity>

    @Query("DELETE FROM diagnostics WHERE time < :before")
    suspend fun deleteDiagnosticsBefore(before: Long)

    @Query("SELECT * FROM sharing_state WHERE id = 0")
    suspend fun sharingState(): SharingStateEntity?

    @Query("SELECT * FROM sharing_state WHERE id = 0")
    fun sharingStateFlow(): Flow<SharingStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSharingState(state: SharingStateEntity)

    @Query("SELECT * FROM safety_state WHERE id = 0")
    suspend fun safetyState(): SafetyStateEntity?

    @Query("SELECT * FROM safety_state WHERE id = 0")
    fun safetyStateFlow(): Flow<SafetyStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSafetyState(state: SafetyStateEntity)

    @Query("SELECT * FROM sms_keys WHERE partner = :partner")
    suspend fun smsKeys(partner: String): SmsKeysEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSmsKeys(keys: SmsKeysEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePastPartner(partner: PastPartnerEntity)

    @Query("SELECT * FROM past_partners ORDER BY replacedAt DESC LIMIT 1")
    suspend fun lastPastPartner(): PastPartnerEntity?

    @Query("SELECT * FROM past_partners WHERE eraseBody IS NOT NULL")
    fun erasesWaitingFlow(): Flow<List<PastPartnerEntity>>

    @Query("SELECT * FROM past_partners WHERE eraseBody IS NOT NULL")
    suspend fun erasesWaiting(): List<PastPartnerEntity>

    @Query("SELECT COUNT(*) FROM past_partners WHERE partner = :partner")
    suspend fun countPastPartner(partner: String): Int

    @Query("UPDATE past_partners SET eraseBody = NULL WHERE partner = :partner")
    suspend fun eraseDelivered(partner: String)

    @Query("DELETE FROM past_partners WHERE partner = :partner")
    suspend fun deletePastPartner(partner: String)

    @Query("DELETE FROM past_partners WHERE replacedAt < :before")
    suspend fun deletePastPartnersBefore(before: Long)

    /** What the partner's phone reported (paused, SOS, arrivals…). */
    @Query("DELETE FROM events WHERE substr(type, 1, 8) = 'partner_'")
    suspend fun clearPartnerEvents()

    @Query("SELECT COUNT(*) FROM events WHERE type = :type AND createdAt = :createdAt")
    suspend fun countEvents(type: String, createdAt: Long): Int

    /** The last to arrive, whatever the time on it: the other phone's clock may have been wrong. */
    @Query("SELECT * FROM events WHERE type IN (:types) ORDER BY id DESC LIMIT 1")
    suspend fun latestEventOfTypes(types: List<String>): EventEntity?

    @Query("SELECT * FROM location_points WHERE owner = :owner$ON_EARTH ORDER BY time DESC LIMIT 1")
    suspend fun latestPoint(owner: String): LocationPointEntity?

    @Query("SELECT * FROM location_points WHERE owner = :owner AND time >= :from AND time < :to$ON_EARTH ORDER BY time")
    suspend fun pointsBetween(owner: String, from: Long, to: Long): List<LocationPointEntity>

    @Query("SELECT * FROM places WHERE deleted = 0 ORDER BY name COLLATE NOCASE")
    fun placesFlow(): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM places WHERE deleted = 0")
    suspend fun places(): List<PlaceEntity>

    @Query("SELECT * FROM places")
    suspend fun allPlaces(): List<PlaceEntity>

    @Query("SELECT * FROM places WHERE id = :id")
    suspend fun place(id: String): PlaceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePlace(place: PlaceEntity)

    @Query("SELECT * FROM presence")
    fun presenceFlow(): Flow<List<PresenceEntity>>

    @Query("SELECT * FROM presence WHERE owner = :owner")
    suspend fun presence(owner: String): PresenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePresence(presence: PresenceEntity)

    @Query("DELETE FROM presence WHERE owner = :owner")
    suspend fun deletePresence(owner: String)

    @Query("SELECT * FROM pictures")
    fun picturesFlow(): Flow<List<PictureEntity>>

    @Query("SELECT * FROM pictures WHERE `key` = :key")
    suspend fun picture(key: String): PictureEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePicture(picture: PictureEntity)

    @Query("DELETE FROM pictures WHERE `key` = :key")
    suspend fun deletePicture(key: String)

    @Query("SELECT * FROM pictures")
    suspend fun pictures(): List<PictureEntity>

    @Query("SELECT * FROM items WHERE deleted = 0 ORDER BY name COLLATE NOCASE")
    fun itemsFlow(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE deleted = 0")
    suspend fun items(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun item(id: String): ItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveItem(item: ItemEntity)

    @Query("SELECT * FROM items")
    suspend fun allItems(): List<ItemEntity>

    @Query("SELECT * FROM corrections WHERE owner = :owner AND deleted = 0 AND `end` >= :from AND start < :to")
    suspend fun correctionsBetween(owner: String, from: Long, to: Long): List<CorrectionEntity>

    @Query("SELECT * FROM corrections WHERE id = :id")
    suspend fun correction(id: String): CorrectionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCorrection(correction: CorrectionEntity)

    @Query("SELECT * FROM corrections")
    suspend fun allCorrections(): List<CorrectionEntity>

    @Query("DELETE FROM corrections WHERE owner = :owner")
    suspend fun deleteCorrectionsOf(owner: String)

    /** Plain corrections go with the history; ones that taught a false spot are kept longer, as learning. */
    @Query("DELETE FROM corrections WHERE (`end` < :before AND spotLat IS NULL) OR `end` < :learnedBefore")
    suspend fun deleteCorrectionsBefore(before: Long, learnedBefore: Long)

    @Query("SELECT * FROM corrections WHERE owner = :owner AND deleted = 0 AND spotLat IS NOT NULL")
    suspend fun learnedCorrections(owner: String): List<CorrectionEntity>

    @Query("SELECT * FROM arrival_spots WHERE placeId = :placeId ORDER BY learnedAt DESC")
    suspend fun arrivalSpots(placeId: String): List<ArrivalSpotEntity>

    @Insert
    suspend fun addArrivalSpot(spot: ArrivalSpotEntity)

    @Query("DELETE FROM arrival_spots WHERE id = :id")
    suspend fun deleteArrivalSpot(id: Long)

    @Query("SELECT * FROM closed_roads WHERE deleted = 0$ON_EARTH")
    fun closedRoads(): Flow<List<ClosedRoadEntity>>

    @Query("SELECT * FROM closed_roads")
    suspend fun allClosedRoads(): List<ClosedRoadEntity>

    @Query("SELECT * FROM closed_roads WHERE id = :id")
    suspend fun closedRoad(id: String): ClosedRoadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveClosedRoad(road: ClosedRoadEntity)

    @Query("DELETE FROM events WHERE createdAt < :before")
    suspend fun deleteEventsBefore(before: Long)

    /** Saves everything [block] changes together, or nothing if it's interrupted. */
    @Transaction
    suspend fun together(block: suspend () -> Unit) = block()
}

/** Leaves out positions that can't exist, which would crash the map. */
private const val ON_EARTH = " AND latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180"

@Database(
    entities = [
        IdentityEntity::class, PartnerEntity::class, LockConfigEntity::class, EventEntity::class,
        LocationPointEntity::class, SharingStateEntity::class, DiagnosticEventEntity::class,
        OutboxEntity::class, ReceivedIdEntity::class, SafetyStateEntity::class, SmsKeysEntity::class,
        PlaceEntity::class, PresenceEntity::class, PictureEntity::class, ItemEntity::class, CorrectionEntity::class,
        PastPartnerEntity::class, ClosedRoadEntity::class, ArrivalSpotEntity::class,
    ],
    version = 15,
    exportSchema = true,
)
abstract class HomingDatabase : RoomDatabase() {
    abstract fun dao(): HomingDao

    companion object {
        /** Version 2 makes the duress PIN optional. Existing installs keep theirs switched on. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lock_config ADD COLUMN duressEnabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** Version 3 adds the screenshot setting, off by default. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lock_config ADD COLUMN allowScreenshots INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Version 4 adds location history and the sharing switch. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `location_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`owner` TEXT NOT NULL, `time` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, " +
                        "`accuracyM` REAL NOT NULL, `speedMps` REAL, `batteryPercent` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_location_points_owner_time` ON `location_points` (`owner`, `time`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sharing_state` (`id` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, " +
                        "`paused` INTEGER NOT NULL, `historyDays` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }

        /** Version 5 records where each fix came from, and adds the diagnostics log. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `location_points` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'gps'")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `diagnostics` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`time` INTEGER NOT NULL, `kind` TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_diagnostics_time` ON `diagnostics` (`time`)")
            }
        }

        /** Version 6 adds the outbox for the partner's phone, received-message ids and the onion key. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `identity` ADD COLUMN `onionSeed` BLOB")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `outbox` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `body` BLOB NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_createdAt` ON `outbox` (`createdAt`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `received_ids` (`remoteId` INTEGER NOT NULL, " +
                        "`receivedAt` INTEGER NOT NULL, PRIMARY KEY(`remoteId`))",
                )
            }
        }

        /** Version 7 adds SOS and alert state, and the emergency-text key ratchet. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SAFETY_STATE_SQL)
                db.execSQL(SMS_KEYS_SQL)
            }
        }

        private const val SAFETY_STATE_SQL =
            "CREATE TABLE IF NOT EXISTS `safety_state` (`id` INTEGER NOT NULL, `sosActive` INTEGER NOT NULL, `sosSilent` INTEGER NOT NULL, `sosStartedAt` INTEGER NOT NULL, `sosOutboxId` INTEGER NOT NULL, `sosDeliveredAt` INTEGER NOT NULL, `sosDeliveredVia` TEXT NOT NULL, `lastSosTextAt` INTEGER NOT NULL, `textsEnabled` INTEGER NOT NULL, `hiddenTexts` INTEGER NOT NULL, `lastTextResult` TEXT NOT NULL, `lastTextAt` INTEGER NOT NULL, `testTextSentAt` INTEGER NOT NULL, `testTextConfirmedAt` INTEGER NOT NULL, `lostContactMinutes` INTEGER NOT NULL, `partnerLastHeardAt` INTEGER NOT NULL, `lostContactAlertedAt` INTEGER NOT NULL, `partnerSosActive` INTEGER NOT NULL, `partnerSosStartedAt` INTEGER NOT NULL, `partnerSosDuress` INTEGER NOT NULL, `lastGaspAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        private const val SMS_KEYS_SQL =
            "CREATE TABLE IF NOT EXISTS `sms_keys` (`id` INTEGER NOT NULL, `sendCounter` INTEGER NOT NULL, `sendKey` BLOB NOT NULL, `receiveCounter` INTEGER NOT NULL, `receiveKey` BLOB NOT NULL, PRIMARY KEY(`id`))"

        /** Version 8 adds marked places and who is at which place. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(PLACES_SQL)
                db.execSQL(PRESENCE_SQL)
            }
        }
        private const val PLACES_SQL =
            "CREATE TABLE IF NOT EXISTS `places` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `radiusM` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `notifyArrive` INTEGER NOT NULL, `notifyLeave` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        private const val PRESENCE_SQL =
            "CREATE TABLE IF NOT EXISTS `presence` (`owner` TEXT NOT NULL, `placeId` TEXT, `since` INTEGER NOT NULL, PRIMARY KEY(`owner`))"

        /** Version 9 lets a place be made of several circles, and adds pictures and items. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE places ADD COLUMN extraAreas TEXT NOT NULL DEFAULT ''")
                db.execSQL(PICTURES_SQL)
                db.execSQL(ITEMS_SQL)
            }
        }
        private const val PICTURES_SQL =
            "CREATE TABLE IF NOT EXISTS `pictures` (`key` TEXT NOT NULL, `image` BLOB NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))"
        private const val ITEMS_SQL =
            "CREATE TABLE IF NOT EXISTS `items` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `emoji` TEXT NOT NULL, `holder` TEXT NOT NULL, `leftPlaceId` TEXT, `leftLatitude` REAL, `leftLongitude` REAL, `remind` INTEGER NOT NULL, `hasPicture` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))"

        /** Version 10 adds Walk me home and erasing a lost phone. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE safety_state ADD COLUMN wipeRequestedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN wipeOutboxId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN wipeConfirmedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN walkActive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN walkStartedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN walkDestinationId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN walkLastMoveAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN walkCheckAskedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN partnerWalkActive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN partnerWalkStartedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN partnerWalkDestinationId TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Version 11 adds timeline corrections. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CORRECTIONS_SQL)
            }
        }
        private const val CORRECTIONS_SQL =
            "CREATE TABLE IF NOT EXISTS `corrections` (`id` TEXT NOT NULL, `owner` TEXT NOT NULL, `start` INTEGER NOT NULL, `end` INTEGER NOT NULL, `placeId` TEXT, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))"

        /** Version 12 lets corrections teach Homing false spots. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE corrections ADD COLUMN spotLat REAL")
                db.execSQL("ALTER TABLE corrections ADD COLUMN spotLon REAL")
            }
        }

        /** Version 13 keeps text keys per phone, remembers past partners, and tracks finished SOSs and erases better. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE safety_state ADD COLUMN wipeReachedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN partnerSosOverFrom INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE safety_state ADD COLUMN partnerSosOverTo INTEGER NOT NULL DEFAULT 0")
                db.execSQL(PAST_PARTNERS_SQL)
                db.execSQL("ALTER TABLE sms_keys RENAME TO sms_keys_old")
                db.execSQL(SMS_KEYS_13_SQL)
                db.execSQL(
                    "INSERT INTO sms_keys (partner, sendCounter, sendKey, receiveCounter, receiveKey) " +
                        "SELECT lower(hex(p.x25519Public)), k.sendCounter, k.sendKey, k.receiveCounter, k.receiveKey FROM sms_keys_old k, partner p",
                )
                db.execSQL("DROP TABLE sms_keys_old")
            }
        }

        /** Version 14 adds closed roads. */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `closed_roads` (`id` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            }
        }

        /** Version 15 adds what's learned from "I've arrived". */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `arrival_spots` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `placeId` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `radiusM` INTEGER NOT NULL, `learnedAt` INTEGER NOT NULL)")
            }
        }
        private const val PAST_PARTNERS_SQL =
            "CREATE TABLE IF NOT EXISTS `past_partners` (`partner` TEXT NOT NULL, `displayName` TEXT NOT NULL, `phoneNumber` TEXT NOT NULL, `onionAddress` TEXT NOT NULL, `x25519Public` BLOB NOT NULL, `replacedAt` INTEGER NOT NULL, `eraseBody` BLOB, `eraseId` INTEGER NOT NULL, PRIMARY KEY(`partner`))"
        private const val SMS_KEYS_13_SQL =
            "CREATE TABLE IF NOT EXISTS `sms_keys` (`partner` TEXT NOT NULL, `sendCounter` INTEGER NOT NULL, `sendKey` BLOB NOT NULL, `receiveCounter` INTEGER NOT NULL, `receiveKey` BLOB NOT NULL, PRIMARY KEY(`partner`))"

        @Volatile private var instance: HomingDatabase? = null

        fun get(context: Context): HomingDatabase = instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }

        /** Closes it, for good. The next [get] opens it again from scratch. */
        fun close() = synchronized(this) {
            runCatching { instance?.close() }
            instance = null
        }

        private fun build(context: Context): HomingDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = DatabaseKeyStore(context).databasePassphrase()
            return Room.databaseBuilder(context, HomingDatabase::class.java, "homing.db")
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15)
                .build()
        }
    }
}
