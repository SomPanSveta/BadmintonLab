package com.badminton.wear.mobile.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "mobile_sessions",
    indices = [Index(value = ["watchSessionId", "startedAtEpochMs"], unique = true)]
)
data class MobileSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val watchSessionId: Long,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val durationSeconds: Long,
    val racketHand: String,
    val crownOrientation: String,
    val sweetSpotRadiusMeters: Float,
    val totalShots: Int,
    val forehandCount: Int,
    val backhandCount: Int,
    val maxSwingSpeedKmh: Float,
    val avgSwingSpeedKmh: Float,
    val avgHeartRateBpm: Int,
    val maxHeartRateBpm: Int = 0,
    val hrRecoveryBpm: Int? = null,
    val caloriesKcal: Int = 0,
    val breakCount: Int = 0,
    val totalBreakSeconds: Long = 0L,
    val activePlaySeconds: Long = 0L,
    val receivedCsvPath: String? = null,
    val syncedAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "mobile_shots",
    foreignKeys = [
        ForeignKey(
            entity = MobileSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["sessionId"])]
)
data class MobileShotEntity(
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
    tableName = "mobile_heart_rate_samples",
    foreignKeys = [
        ForeignKey(
            entity = MobileSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["sessionId"])]
)
data class MobileHeartRateSampleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val sessionId: Long,
    val elapsedSessionMs: Long,
    val bpm: Int
)
