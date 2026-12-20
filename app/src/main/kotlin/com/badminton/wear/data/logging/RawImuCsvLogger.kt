package com.badminton.wear.data.logging

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.Locale

/**
 * Non-blocking raw IMU CSV recorder for offline calibration and future LiteRT (TinyML) training.
 *
 * Uses a bounded [Channel] with [BufferOverflow.DROP_OLDEST] so the high-frequency
 * SensorEventListener callback NEVER blocks waiting for disk I/O.
 *
 * CSV format:
 * `timestamp_ns,sensor_type,x,y,z,shot_event_id,predicted_label`
 */
class RawImuCsvLogger(private val context: Context) {

    companion object {
        private const val TAG = "RawImuCsvLogger"
        private const val CSV_HEADER = "timestamp_ns,sensor_type,x,y,z,shot_event_id,predicted_label"
        private const val CHANNEL_CAPACITY = 4096
    }

    private data class ImuCsvRow(
        val timestampNs: Long,
        val sensorType: String,
        val x: Float,
        val y: Float,
        val z: Float,
        val shotEventId: Int,
        val predictedLabel: String
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var rowChannel: Channel<ImuCsvRow>? = null
    private var writerJob: Job? = null

    @Volatile
    var currentFile: File? = null
        private set

    fun startSession(sessionId: Long): File {
        val dir = File(context.getExternalFilesDir("imu_sessions") ?: context.filesDir, "")
        if (!dir.exists()) dir.mkdirs()

        val file = File(dir, "badminton_session_${sessionId}.csv")
        currentFile = file

        val channel = Channel<ImuCsvRow>(
            capacity = CHANNEL_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        rowChannel = channel

        Log.i(
            TAG,
            "Raw IMU CSV recording started: ${file.absolutePath}\n" +
                "Pixel Watch 3 Wireless ADB pull command:\n" +
                "  adb connect <watch-ip>:<port>\n" +
                "  adb pull \"${file.absolutePath}\" ./badminton_session_${sessionId}.csv"
        )

        writerJob = ioScope.launch {
            BufferedWriter(FileWriter(file, false), 32 * 1024).use { writer ->
                writer.write(CSV_HEADER)
                writer.newLine()
                var linesSinceFlush = 0

                for (row in channel) {
                    writer.write(
                        String.format(
                            Locale.US,
                            "%d,%s,%.5f,%.5f,%.5f,%d,%s",
                            row.timestampNs,
                            row.sensorType,
                            row.x,
                            row.y,
                            row.z,
                            row.shotEventId,
                            row.predictedLabel
                        )
                    )
                    writer.newLine()
                    linesSinceFlush++
                    if (linesSinceFlush >= 200) {
                        writer.flush()
                        linesSinceFlush = 0
                    }
                }
                writer.flush()
            }
            Log.i(TAG, "Raw IMU CSV closed cleanly: ${file.absolutePath} (${file.length()} bytes)")
        }

        return file
    }

    /** Non-blocking enqueue from sensor callback. */
    fun logSample(
        timestampNs: Long,
        sensorType: String,
        x: Float,
        y: Float,
        z: Float,
        shotEventId: Int = -1,
        predictedLabel: String = ""
    ) {
        rowChannel?.trySend(
            ImuCsvRow(
                timestampNs = timestampNs,
                sensorType = sensorType,
                x = x,
                y = y,
                z = z,
                shotEventId = shotEventId,
                predictedLabel = predictedLabel
            )
        )
    }

    suspend fun stopSession(): File? {
        rowChannel?.close()
        writerJob?.join()
        rowChannel = null
        writerJob = null
        return currentFile
    }
}
