package com.badminton.wear.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {

    @Insert
    suspend fun insertSession(session: WorkoutSessionEntity): Long

    @Update
    suspend fun updateSession(session: WorkoutSessionEntity)

    @Insert
    suspend fun insertShot(shot: ShotEventEntity): Long

    @Insert
    suspend fun insertHeartRateSample(sample: HeartRateSampleEntity): Long

    @Query("SELECT * FROM heart_rate_samples WHERE sessionId = :sessionId ORDER BY elapsedSessionMs ASC")
    suspend fun getHeartRateSamplesForSession(sessionId: Long): List<HeartRateSampleEntity>

    @Query("SELECT * FROM workout_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: Long): WorkoutSessionEntity?

    @Query("SELECT * FROM workout_sessions ORDER BY startedAtEpochMs DESC LIMIT 1")
    fun observeLatestSession(): Flow<WorkoutSessionEntity?>

    @Query("SELECT * FROM shot_events WHERE sessionId = :sessionId ORDER BY shotIndex ASC")
    suspend fun getShotsForSession(sessionId: Long): List<ShotEventEntity>

    @Query("SELECT * FROM shot_events WHERE sessionId = :sessionId ORDER BY shotIndex ASC")
    fun observeShotsForSession(sessionId: Long): Flow<List<ShotEventEntity>>
}
