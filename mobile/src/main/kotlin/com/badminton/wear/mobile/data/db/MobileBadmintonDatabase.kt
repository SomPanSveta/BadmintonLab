package com.badminton.wear.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MobileSessionEntity::class, MobileShotEntity::class],
    version = 3,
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

        @Volatile
        private var instance: MobileBadmintonDatabase? = null

        fun getInstance(context: Context): MobileBadmintonDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MobileBadmintonDatabase::class.java,
                    "badminton_mobile.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
    }
}
