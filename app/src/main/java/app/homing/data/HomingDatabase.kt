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
}

@Database(
    entities = [IdentityEntity::class, PartnerEntity::class, LockConfigEntity::class, EventEntity::class],
    version = 3,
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

        @Volatile private var instance: HomingDatabase? = null

        fun get(context: Context): HomingDatabase = instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }

        private fun build(context: Context): HomingDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = DatabaseKeyStore(context).databasePassphrase()
            return Room.databaseBuilder(context, HomingDatabase::class.java, "homing.db")
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
        }
    }
}
