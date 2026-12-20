package com.badminton.wear.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [MobileSessionEntity::class, MobileShotEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MobileBadmintonDatabase : RoomDatabase() {
    abstract fun sessionDao(): MobileSessionDao

    companion object {
        @Volatile
        private var instance: MobileBadmintonDatabase? = null

        fun getInstance(context: Context): MobileBadmintonDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MobileBadmintonDatabase::class.java,
                    "badminton_mobile.db"
                ).build().also { instance = it }
            }
    }
}
