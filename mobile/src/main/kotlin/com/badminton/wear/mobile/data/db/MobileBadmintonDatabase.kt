package com.badminton.wear.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MobileSessionEntity::class, MobileShotEntity::class, MobileHeartRateSampleEntity::class],
    version = 4,
    exportSchema = false
)
abstract class MobileBadmintonDatabase : RoomDatabase() {
    abstract fun sessionDao(): MobileSessionDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mobile_shots ADD COLUMN shotCategory TEXT NOT NULL DEFAULT 'DRIVE'")
                db.execSQL("ALTER TABLE mobile_shots ADD COLUMN measurementQuality REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE mobile_shots ADD COLUMN wasSensorClipped INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mobile_sessions ADD COLUMN breakCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE mobile_sessions ADD COLUMN totalBreakSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE mobile_sessions ADD COLUMN activePlaySeconds INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mobile_sessions ADD COLUMN maxHeartRateBpm INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE mobile_sessions ADD COLUMN hrRecoveryBpm INTEGER")
                db.execSQL("ALTER TABLE mobile_sessions ADD COLUMN caloriesKcal INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS mobile_heart_rate_samples (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sessionId INTEGER NOT NULL,
                        elapsedSessionMs INTEGER NOT NULL,
                        bpm INTEGER NOT NULL,
                        FOREIGN KEY(sessionId) REFERENCES mobile_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_mobile_heart_rate_samples_sessionId ON mobile_heart_rate_samples(sessionId)")
            }
        }

        @Volatile
        private var instance: MobileBadmintonDatabase? = null

        fun getInstance(context: Context): MobileBadmintonDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MobileBadmintonDatabase::class.java,
                    "badminton_mobile.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { instance = it }
            }
    }
}
