package app.homing.stress

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import app.homing.data.HomingDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Opens a database from every past version of Homing with today's app. */
class MigrationStress {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), HomingDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    private val all = HomingDatabase.Companion.run {
        arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15)
    }

    @Test fun everyOldVersionUpgradesAndKeepsThePairing() {
        for (from in 1..14) {
            helper.createDatabase("m$from", from).use { db ->
                db.execSQL("INSERT INTO partner (id,displayName,phoneNumber,onionAddress,x25519Public,ed25519Public,safetyNumber,pairedAt,status) VALUES (0,'Liv','+44','a',x'01',x'02','1',5,'active')")
                // From version 13 the keys belong to a phone (named by its public key) instead of there being just one set.
                val whose = if (from >= 13) "partner" to "'01'" else "id" to "0"
                if (from >= 7) db.execSQL("INSERT INTO sms_keys (${whose.first},sendCounter,sendKey,receiveCounter,receiveKey) VALUES (${whose.second},7,x'03',9,x'04')")
            }
            helper.runMigrationsAndValidate("m$from", 15, true, *all).use { db ->
                db.query("SELECT displayName FROM partner").use { it.moveToFirst(); assertEquals("from version $from", "Liv", it.getString(0)) }
                if (from >= 7) db.query("SELECT partner, sendCounter, receiveCounter FROM sms_keys").use {
                    it.moveToFirst()
                    assertEquals("text keys from version $from", "01/7/9", it.getString(0) + "/" + it.getInt(1) + "/" + it.getInt(2))
                }
            }
        }
    }
}
