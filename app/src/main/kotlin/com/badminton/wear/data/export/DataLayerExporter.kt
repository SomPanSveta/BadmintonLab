package com.badminton.wear.data.export

import android.content.Context
import android.net.Uri
import android.util.Log
import com.badminton.wear.data.db.HeartRateSampleEntity
import com.badminton.wear.data.db.ShotEventEntity
import com.badminton.wear.data.db.WorkoutSessionEntity
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Syncs completed badminton sessions + shot telemetry via Wear OS Data Layer (`DataClient`)
 * and exports raw IMU CSV files via `ChannelClient` to the paired Android phone companion app.
 */
class DataLayerExporter(private val context: Context) {

    companion object {
        private const val TAG = "DataLayerExporter"
        const val DATA_PATH_SESSION_PREFIX = "/badminton/session/"
        const val KEY_SESSION_JSON = "session_json"
        const val KEY_SYNCED_AT_MS = "synced_at_ms"
        const val CHANNEL_PATH_IMU_CSV = "/badminton/imu_csv_export"
    }

    sealed class ExportResult {
        data class SentToPhone(val nodeDisplayName: String, val fileName: String) : ExportResult()
        data class NoPhoneConnected(val adbPullCommand: String) : ExportResult()
        data class Failed(val reason: String, val adbPullCommand: String) : ExportResult()
    }

    /**
     * Publishes a completed [WorkoutSessionEntity] and all its [ShotEventEntity] records
     * to the Wear OS Data Layer (`DataClient`). Google Play Services automatically syncs
     * this payload to the paired Android phone companion app even if temporarily offline.
     */
    suspend fun syncSessionToPhone(
        session: WorkoutSessionEntity,
        shots: List<ShotEventEntity>,
        heartRateSamples: List<HeartRateSampleEntity> = emptyList()
    ): Boolean {
        return try {
            val payloadJson = serializeSessionPayload(session, shots, heartRateSamples)
            val request = PutDataMapRequest.create("$DATA_PATH_SESSION_PREFIX${session.id}").apply {
                dataMap.putString(KEY_SESSION_JSON, payloadJson)
                dataMap.putLong(KEY_SYNCED_AT_MS, System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()

            Wearable.getDataClient(context).putDataItem(request).await()
            Log.i(TAG, "Synced session #${session.id} (${shots.size} shots) to DataClient")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to sync session #${session.id} to phone: ${t.message}", t)
            false
        }
    }

    private fun serializeSessionPayload(
        session: WorkoutSessionEntity,
        shots: List<ShotEventEntity>,
        heartRateSamples: List<HeartRateSampleEntity>
    ): String {
        val shotsArray = JSONArray()
        for (shot in shots) {
            shotsArray.put(
                JSONObject().apply {
                    put("shotIndex", shot.shotIndex)
                    put("timestampNs", shot.timestampNs)
                    put("elapsedSessionMs", shot.elapsedSessionMs)
                    put("shotType", shot.shotType)
                    put("shotHeight", shot.shotHeight)
                    put("shotCategory", shot.shotCategory)
                    put("swingSpeedKmh", shot.swingSpeedKmh.toDouble())
                    put("estimatedShuttleSpeedKmh", shot.estimatedShuttleSpeedKmh.toDouble())
                    put("wristSpeedMs", shot.wristSpeedMs.toDouble())
                    put("peakAngularVelocityRadPerSec", shot.peakAngularVelocityRadPerSec.toDouble())
                    put("peakAccelG", shot.peakAccelG.toDouble())
                    put("measurementQuality", shot.measurementQuality.toDouble())
                    put("wasSensorClipped", shot.wasSensorClipped)
                }
            )
        }

        val hrArray = JSONArray()
        for (sample in heartRateSamples) {
            hrArray.put(
                JSONObject().apply {
                    put("elapsedSessionMs", sample.elapsedSessionMs)
                    put("bpm", sample.bpm)
                }
            )
        }

        return JSONObject().apply {
            put("watchSessionId", session.id)
            put("startedAtEpochMs", session.startedAtEpochMs)
            put("endedAtEpochMs", session.endedAtEpochMs ?: System.currentTimeMillis())
            put("durationSeconds", session.durationSeconds)
            put("racketHand", session.racketHand)
            put("crownOrientation", session.crownOrientation)
            put("sweetSpotRadiusMeters", session.sweetSpotRadiusMeters.toDouble())
            put("totalShots", session.totalShots)
            put("forehandCount", session.forehandCount)
            put("backhandCount", session.backhandCount)
            put("maxSwingSpeedKmh", session.maxSwingSpeedKmh.toDouble())
            put("avgSwingSpeedKmh", session.avgSwingSpeedKmh.toDouble())
            put("avgHeartRateBpm", session.avgHeartRateBpm)
            put("maxHeartRateBpm", session.maxHeartRateBpm)
            if (session.hrRecoveryBpm != null) {
                put("hrRecoveryBpm", session.hrRecoveryBpm)
            }
            put("caloriesKcal", session.caloriesKcal)
            put("breakCount", session.breakCount)
            put("totalBreakSeconds", session.totalBreakSeconds)
            put("activePlaySeconds", session.activePlaySeconds)
            put("csvFileName", session.csvFilePath?.let { File(it).name } ?: "")
            put("shots", shotsArray)
            put("heartRateSamples", hrArray)
        }.toString()
    }

    suspend fun exportCsvToPairedPhone(csvFile: File): ExportResult {
        val adbPullCmd = "adb pull \"${csvFile.absolutePath}\" ./${csvFile.name}"
        Log.i(TAG, "Export requested for ${csvFile.name}. Wireless ADB fallback: $adbPullCmd")

        if (!csvFile.exists()) {
            return ExportResult.Failed("CSV file not found", adbPullCmd)
        }

        return try {
            val nodeClient = Wearable.getNodeClient(context)
            val nodes = nodeClient.connectedNodes.await()
            val phoneNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                ?: return ExportResult.NoPhoneConnected(adbPullCmd)

            val channelClient = Wearable.getChannelClient(context)
            val channel = channelClient
                .openChannel(phoneNode.id, "$CHANNEL_PATH_IMU_CSV/${csvFile.name}")
                .await()

            channelClient.sendFile(channel, Uri.fromFile(csvFile)).await()
            Log.i(TAG, "Dispatched ${csvFile.name} to paired node ${phoneNode.displayName}")
            ExportResult.SentToPhone(phoneNode.displayName, csvFile.name)
        } catch (t: Throwable) {
            Log.w(TAG, "ChannelClient export failed: ${t.message}. Use Wireless ADB: $adbPullCmd", t)
            ExportResult.Failed(t.message ?: "Transfer failed", adbPullCmd)
        }
    }
}
