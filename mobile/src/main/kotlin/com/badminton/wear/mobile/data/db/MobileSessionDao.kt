package com.badminton.wear.mobile.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface MobileSessionDao {

    @Query("SELECT * FROM mobile_sessions ORDER BY startedAtEpochMs DESC")
    fun observeAllSessions(): Flow<List<MobileSessionEntity>>

    @Query("SELECT * FROM mobile_sessions ORDER BY startedAtEpochMs DESC")
    suspend fun getAllSessions(): List<MobileSessionEntity>

    @Query("SELECT * FROM mobile_sessions WHERE id = :sessionId LIMIT 1")
    fun observeSessionById(sessionId: Long): Flow<MobileSessionEntity?>

    @Query("SELECT * FROM mobile_shots WHERE sessionId = :sessionId ORDER BY shotIndex ASC")
    fun observeShotsForSession(sessionId: Long): Flow<List<MobileShotEntity>>

    @Query("SELECT * FROM mobile_shots WHERE sessionId = :sessionId ORDER BY shotIndex ASC")
    suspend fun getShotsForSession(sessionId: Long): List<MobileShotEntity>

    @Query("SELECT * FROM mobile_heart_rate_samples WHERE sessionId = :sessionId ORDER BY elapsedSessionMs ASC")
    fun observeHeartRateSamplesForSession(sessionId: Long): Flow<List<MobileHeartRateSampleEntity>>

    @Query("SELECT * FROM mobile_heart_rate_samples WHERE sessionId = :sessionId ORDER BY elapsedSessionMs ASC")
    suspend fun getHeartRateSamplesForSession(sessionId: Long): List<MobileHeartRateSampleEntity>

    @Query("SELECT * FROM mobile_sessions WHERE watchSessionId = :watchSessionId AND startedAtEpochMs = :startedAtEpochMs LIMIT 1")
    suspend fun findByWatchKey(watchSessionId: Long, startedAtEpochMs: Long): MobileSessionEntity?

    @Query("SELECT * FROM mobile_sessions WHERE watchSessionId = :watchSessionId ORDER BY syncedAtEpochMs DESC LIMIT 1")
    suspend fun findLatestByWatchSessionId(watchSessionId: Long): MobileSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: MobileSessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShots(shots: List<MobileShotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHeartRateSamples(samples: List<MobileHeartRateSampleEntity>)

    @Query("DELETE FROM mobile_shots WHERE sessionId = :sessionId")
    suspend fun deleteShotsForSession(sessionId: Long)

    @Query("DELETE FROM mobile_heart_rate_samples WHERE sessionId = :sessionId")
    suspend fun deleteHeartRateSamplesForSession(sessionId: Long)

    @Query("UPDATE mobile_sessions SET receivedCsvPath = :csvPath WHERE id = :sessionId")
    suspend fun attachCsvPath(sessionId: Long, csvPath: String)

    @Query("DELETE FROM mobile_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: Long)

    @Transaction
    suspend fun upsertSessionWithShots(
        session: MobileSessionEntity,
        shots: List<MobileShotEntity>,
        heartRateSamples: List<MobileHeartRateSampleEntity> = emptyList()
    ): Long {
        val existing = findByWatchKey(session.watchSessionId, session.startedAtEpochMs)
        val localId = if (existing != null) {
            val updated = session.copy(
                id = existing.id,
                receivedCsvPath = existing.receivedCsvPath ?: session.receivedCsvPath
            )
            insertSession(updated)
            deleteShotsForSession(existing.id)
            deleteHeartRateSamplesForSession(existing.id)
            existing.id
        } else {
            insertSession(session)
        }
        if (shots.isNotEmpty()) {
            insertShots(shots.map { it.copy(id = 0L, sessionId = localId) })
        }
        if (heartRateSamples.isNotEmpty()) {
            insertHeartRateSamples(heartRateSamples.map { it.copy(id = 0L, sessionId = localId) })
        }
        return localId
    }
}
