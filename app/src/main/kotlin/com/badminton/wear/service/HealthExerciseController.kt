package com.badminton.wear.service

import android.content.Context
import android.util.Log
import androidx.health.services.client.ExerciseUpdateCallback
import androidx.health.services.client.HealthServices
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.ExerciseConfig
import androidx.health.services.client.data.ExerciseLapSummary
import androidx.health.services.client.data.ExerciseType
import androidx.health.services.client.data.ExerciseUpdate
import kotlinx.coroutines.guava.await

/**
 * Wraps Wear OS Health Services [androidx.health.services.client.ExerciseClient]
 * to stream live Heart Rate (BPM) and authoritative active exercise duration.
 */
class HealthExerciseController(
    context: Context,
    private val onHeartRateUpdate: (Int) -> Unit,
    private val onCaloriesUpdate: (Int) -> Unit = {},
    private val onActiveDurationUpdate: (Long) -> Unit
) {
    companion object {
        private const val TAG = "HealthExerciseCtrl"
    }

    private val exerciseClient = HealthServices.getClient(context).exerciseClient
    private var isStarted = false

    private val callback = object : ExerciseUpdateCallback {
        override fun onExerciseUpdateReceived(update: ExerciseUpdate) {
            val latestMetrics = update.latestMetrics
            val hrSamples = latestMetrics.getData(DataType.HEART_RATE_BPM)
            val latestHr = hrSamples.lastOrNull()?.value?.toInt()
            if (latestHr != null && latestHr > 0) {
                onHeartRateUpdate(latestHr)
            }

            val totalCalories = latestMetrics.getData(DataType.CALORIES_TOTAL)?.total?.toInt()
            if (totalCalories != null && totalCalories > 0) {
                onCaloriesUpdate(totalCalories)
            }

            val checkpoint = update.activeDurationCheckpoint
            if (checkpoint != null) {
                val activeSec = checkpoint.activeDuration.seconds
                if (activeSec >= 0L) {
                    onActiveDurationUpdate(activeSec)
                }
            }
        }

        override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) {
            // Not used in badminton MVP
        }

        override fun onRegistered() {
            Log.i(TAG, "ExerciseUpdateCallback registered")
        }

        override fun onRegistrationFailed(throwable: Throwable) {
            Log.w(TAG, "ExerciseUpdateCallback registration failed: ${throwable.message}")
        }

        override fun onAvailabilityChanged(dataType: DataType<*, *>, availability: Availability) {
            Log.d(TAG, "Sensor availability changed: ${dataType.name} -> $availability")
        }
    }

    suspend fun start() {
        try {
            val capabilities = exerciseClient.getCapabilitiesAsync().await()
            val exerciseType = when {
                ExerciseType.BADMINTON in capabilities.supportedExerciseTypes -> ExerciseType.BADMINTON
                ExerciseType.WORKOUT in capabilities.supportedExerciseTypes -> ExerciseType.WORKOUT
                else -> capabilities.supportedExerciseTypes.firstOrNull() ?: return
            }

            val typeCaps = capabilities.getExerciseTypeCapabilities(exerciseType)
            val dataTypes = buildSet {
                if (DataType.HEART_RATE_BPM in typeCaps.supportedDataTypes) {
                    add(DataType.HEART_RATE_BPM)
                }
                if (DataType.CALORIES_TOTAL in typeCaps.supportedDataTypes) {
                    add(DataType.CALORIES_TOTAL)
                }
            }

            exerciseClient.setUpdateCallback(callback)

            val config = ExerciseConfig.builder(exerciseType)
                .setDataTypes(dataTypes)
                .setIsAutoPauseAndResumeEnabled(false)
                .setIsGpsEnabled(false)
                .build()

            exerciseClient.startExerciseAsync(config).await()
            isStarted = true
            Log.i(TAG, "Health Services exercise started ($exerciseType, dataTypes=$dataTypes)")
        } catch (t: Throwable) {
            // Gracefully degrade on emulators or devices without Health Services support
            Log.w(TAG, "Health Services startExercise failed (falling back to local timer): ${t.message}")
        }
    }

    suspend fun pause() {
        if (!isStarted) return
        runCatching { exerciseClient.pauseExerciseAsync().await() }
            .onFailure { Log.w(TAG, "pauseExercise failed: ${it.message}") }
    }

    suspend fun resume() {
        if (!isStarted) return
        runCatching { exerciseClient.resumeExerciseAsync().await() }
            .onFailure { Log.w(TAG, "resumeExercise failed: ${it.message}") }
    }

    suspend fun stop() {
        if (isStarted) {
            runCatching { exerciseClient.endExerciseAsync().await() }
                .onFailure { Log.w(TAG, "endExercise failed: ${it.message}") }
            isStarted = false
        }
        runCatching { exerciseClient.clearUpdateCallbackAsync(callback).await() }
    }
}
