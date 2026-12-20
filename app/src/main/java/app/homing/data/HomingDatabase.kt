package app.homing.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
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

    @Query("SELECT * FROM location_points WHERE owner = :owner ORDER BY time DESC LIMIT 1")
    fun latestPointFlow(owner: String): Flow<LocationPointEntity?>

    @Query("SELECT * FROM location_points WHERE owner = :owner AND time >= :since ORDER BY time")
    suspend fun pointsSince(owner: String, since: Long): List<LocationPointEntity>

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

    @Query("DELETE FROM outbox WHERE createdAt < :before")
    suspend fun deleteOutboxBefore(before: Long)

    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun outboxCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markReceived(item: ReceivedIdEntity): Long

    @Query("DELETE FROM received_ids WHERE receivedAt < :before")
    suspend fun deleteReceivedBefore(before: Long)

    @Query("UPDATE identity SET onionSeed = :seed WHERE id = 0")
    suspend fun setOnionSeed(seed: ByteArray)

    @Query("SELECT * FROM events WHERE type IN (:types) ORDER BY createdAt DESC, id DESC LIMIT 1")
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
}

@Database(
    entities = [
        IdentityEntity::class, PartnerEntity::class, LockConfigEntity::class, EventEntity::class,
        LocationPointEntity::class, SharingStateEntity::class, DiagnosticEventEntity::class,
        OutboxEntity::class, ReceivedIdEntity::class,
    ],
    version = 6,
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

        @Volatile private var instance: HomingDatabase? = null

        fun get(context: Context): HomingDatabase = instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }

        private fun build(context: Context): HomingDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = DatabaseKeyStore(context).databasePassphrase()
            return Room.databaseBuilder(context, HomingDatabase::class.java, "homing.db")
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .build()
        }
    }
}
