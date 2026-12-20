package com.badminton.wear.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "workout_sessions")
data class WorkoutSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null,
    val durationSeconds: Long = 0L,
    val racketHand: String,
    val crownOrientation: String,
    val sweetSpotRadiusMeters: Float,
    val totalShots: Int = 0,
    val forehandCount: Int = 0,
    val backhandCount: Int = 0,
    val maxSwingSpeedKmh: Float = 0f,
    val avgSwingSpeedKmh: Float = 0f,
    val avgHeartRateBpm: Int = 0,
    val maxHeartRateBpm: Int = 0,
    val hrRecoveryBpm: Int? = null,
    val caloriesKcal: Int = 0,
    val breakCount: Int = 0,
    val totalBreakSeconds: Long = 0L,
    val activePlaySeconds: Long = 0L,
    val csvFilePath: String? = null
)

@Entity(
    tableName = "shot_events",
    foreignKeys = [
        ForeignKey(
            entity = WorkoutSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["sessionId"])]
)
data class ShotEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val sessionId: Long,
    val shotIndex: Int,
    val timestampNs: Long,
    val elapsedSessionMs: Long,
    val shotType: String,
    val shotHeight: String,
    val shotCategory: String = "DRIVE",
    val swingSpeedKmh: Float,
    val estimatedShuttleSpeedKmh: Float,
    val wristSpeedMs: Float,
    val peakAngularVelocityRadPerSec: Float,
    val peakAccelG: Float,
    val measurementQuality: Float = 1.0f,
    val wasSensorClipped: Boolean = false
)

@Entity(
    tableName = "heart_rate_samples",
    foreignKeys = [
        ForeignKey(
            entity = WorkoutSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["sessionId"])]
)
data class HeartRateSampleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val sessionId: Long,
    val elapsedSessionMs: Long,
    val bpm: Int
)
