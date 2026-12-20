package com.badminton.wear.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [WorkoutSessionEntity::class, ShotEventEntity::class],
    version = 1,
    exportSchema = false
)
abstract class BadmintonDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao

    companion object {
        @Volatile
        private var instance: BadmintonDatabase? = null

        fun getInstance(context: Context): BadmintonDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BadmintonDatabase::class.java,
                    "badminton_wear.db"
                ).build().also { instance = it }
            }
    }
}
