package com.badminton.wear.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.badminton.wear.BadmintonApp
import com.badminton.wear.R
import com.badminton.wear.data.db.HeartRateSampleEntity
import com.badminton.wear.data.db.ShotEventEntity
import com.badminton.wear.data.db.WorkoutSessionEntity
import com.badminton.wear.data.logging.RawImuCsvLogger
import com.badminton.wear.data.preferences.UserSettings
import com.badminton.wear.dsp.BadmintonShotDetector
import com.badminton.wear.dsp.CoordinateNormalizer
import com.badminton.wear.dsp.DetectorConfig
import com.badminton.wear.dsp.HeartRateAnalyzer
import com.badminton.wear.dsp.HeartRatePoint
import com.badminton.wear.dsp.RallyAnalyzer
import com.badminton.wear.dsp.RestBreakInterval
import com.badminton.wear.dsp.ShotEventData
import com.badminton.wear.dsp.ShotType
import com.badminton.wear.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Foreground Health Service that runs the 200 Hz hardware-FIFO-batched IMU pipeline,
 * Health Services ExerciseClient HR/elapsed-time tracking, Room persistence,
 * optional non-blocking CSV debug logging, and new-max-speed haptics.
 */
class BadmintonTrackingService : LifecycleService(), SensorEventListener {

    companion object {
        private const val TAG = "BadmintonTrackingSvc"
        private const val NOTIFICATION_CHANNEL_ID = "badminton_workout_channel"
        private const val NOTIFICATION_ID = 1001

        // 200 Hz target sampling period (5,000 us) with 750 ms hardware FIFO batch latency
        private const val TARGET_SAMPLING_PERIOD_US = 5_000
        private const val TARGET_FIFO_LATENCY_US = 750_000

        const val ACTION_START = "com.badminton.wear.action.START"
        const val ACTION_PAUSE = "com.badminton.wear.action.PAUSE"
        const val ACTION_RESUME = "com.badminton.wear.action.RESUME"
        const val ACTION_STOP = "com.badminton.wear.action.STOP"

        fun sendCommand(context: Context, action: String) {
            val intent = Intent(context, BadmintonTrackingService::class.java).apply {
                this.action = action
            }
            if (action == ACTION_START) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private lateinit var sensorManager: SensorManager
    private lateinit var stateHolder: SessionStateHolder
    private lateinit var csvLogger: RawImuCsvLogger
    private lateinit var healthController: HealthExerciseController

    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null

    private var detector: BadmintonShotDetector? = null
    private var activeSessionId: Long? = null
    private var activeSettings: UserSettings = UserSettings()
    private var sessionStartEpochMs: Long = 0L
    private var sessionStartElapsedRealtimeMs: Long = 0L

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var isDebugCsvEnabled: Boolean = false

    // Session aggregates (updated on sensor thread / main scope)
    private var totalShots = 0
    private var forehandCount = 0
    private var backhandCount = 0
    private var maxSwingSpeedKmh = 0f
    private var speedSumKmh = 0f
    private var hrSum = 0L
    private var hrCount = 0
    private var maxHrBpm = 0
    private var totalCaloriesKcal = 0
    private var lastHrSampleElapsedMs = -10_000L

    // Break / rest tracking (manual pauses + automatic bench/water breaks >= 45s without shots)
    private val manualBreaks = mutableListOf<RestBreakInterval>()
    private var manualBreakStartElapsedMs: Long? = null
    @Volatile
    private var lastShotElapsedRealtimeMs: Long = 0L
    private var autoBreakCountedForCurrentIdle: Boolean = false

    private var timerJob: Job? = null
    @Volatile
    private var lastShotInsertJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as BadmintonApp
        stateHolder = app.sessionStateHolder
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        csvLogger = RawImuCsvLogger(applicationContext)

        healthController = HealthExerciseController(
            context = applicationContext,
            onHeartRateUpdate = { bpm ->
                hrSum += bpm
                hrCount++
                if (bpm > maxHrBpm) maxHrBpm = bpm
                stateHolder.update { it.copy(heartRateBpm = bpm) }

                val sessionId = activeSessionId
                if (sessionId != null) {
                    val elapsedMs = (SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs).coerceAtLeast(0L)
                    if (elapsedMs - lastHrSampleElapsedMs >= 5_000L) {
                        lastHrSampleElapsedMs = elapsedMs
                        lifecycleScope.launch(Dispatchers.IO) {
                            app.database.sessionDao().insertHeartRateSample(
                                HeartRateSampleEntity(
                                    sessionId = sessionId,
                                    elapsedSessionMs = elapsedMs,
                                    bpm = bpm
                                )
                            )
                        }
                    }
                }
            },
            onCaloriesUpdate = { kcal ->
                totalCaloriesKcal = kcal
            },
            onActiveDurationUpdate = { activeSec ->
                stateHolder.update { state ->
                    if (activeSec > state.elapsedSeconds) state.copy(elapsedSeconds = activeSec) else state
                }
            }
        )

        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> startSession()
            ACTION_PAUSE -> pauseSession()
            ACTION_RESUME -> resumeSession()
            ACTION_STOP -> stopSession()
        }
        return START_STICKY
    }

    private fun startSession() {
        if (activeSessionId != null) return

        startForegroundCompat()

        lifecycleScope.launch {
            val app = application as BadmintonApp
            val settings = app.settingsRepository.settingsFlow.first()
            activeSettings = settings
            isDebugCsvEnabled = settings.debugCsvEnabled
            isPaused = false

            totalShots = 0
            forehandCount = 0
            backhandCount = 0
            maxSwingSpeedKmh = 0f
            speedSumKmh = 0f
            hrSum = 0L
            hrCount = 0
            maxHrBpm = 0
            totalCaloriesKcal = 0
            lastHrSampleElapsedMs = -10_000L
            manualBreaks.clear()
            manualBreakStartElapsedMs = null
            autoBreakCountedForCurrentIdle = false

            sessionStartEpochMs = System.currentTimeMillis()
            sessionStartElapsedRealtimeMs = SystemClock.elapsedRealtime()
            lastShotElapsedRealtimeMs = sessionStartElapsedRealtimeMs

            val dao = app.database.sessionDao()
            val sessionId = dao.insertSession(
                WorkoutSessionEntity(
                    startedAtEpochMs = sessionStartEpochMs,
                    racketHand = settings.racketHand.name,
                    crownOrientation = settings.crownOrientation.name,
                    sweetSpotRadiusMeters = settings.sweetSpotRadiusMeters
                )
            )
            activeSessionId = sessionId

            if (settings.debugCsvEnabled) {
                csvLogger.startSession(sessionId)
            }

            val accelMaxRange = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                ?.maximumRange?.takeIf { it > 10f } ?: (16.0f * DetectorConfig.GRAVITY_MS2)
            val gyroMaxRange = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
                ?.maximumRange?.takeIf { it > 5f } ?: 34.906586f

            detector = BadmintonShotDetector(
                normalizer = CoordinateNormalizer(settings.racketHand, settings.crownOrientation),
                config = DetectorConfig(
                    sweetSpotRadiusMeters = settings.sweetSpotRadiusMeters,
                    shuttleType = settings.shuttleType,
                    stringTensionLbs = settings.stringTensionLbs,
                    accelMaxRangeMs2 = accelMaxRange,
                    gyroMaxRangeRadPerSec = gyroMaxRange
                ),
                onShotDetected = { shot -> handleDetectedShot(shot) }
            )

            val fifoNote = registerImuSensors()
            stateHolder.resetForNewSession(
                sessionId = sessionId,
                debugCsvActive = settings.debugCsvEnabled,
                fifoNote = fifoNote
            )

            healthController.start()
            startElapsedTimer()
        }
    }

    private fun pauseSession() {
        if (activeSessionId == null || isPaused) return
        isPaused = true
        manualBreakStartElapsedMs = (SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs).coerceAtLeast(0L)
        autoBreakCountedForCurrentIdle = false
        stateHolder.update {
            it.copy(
                isPaused = true,
                isOnBreak = true,
                currentBreakSeconds = 0L,
                breakCount = it.breakCount + 1
            )
        }
        lifecycleScope.launch { healthController.pause() }
    }

    private fun resumeSession() {
        if (activeSessionId == null || !isPaused) return
        val startMs = manualBreakStartElapsedMs
        val nowElapsedMs = (SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs).coerceAtLeast(0L)
        if (startMs != null && nowElapsedMs > startMs) {
            manualBreaks.add(
                RestBreakInterval(
                    startElapsedMs = startMs,
                    endElapsedMs = nowElapsedMs,
                    durationMs = nowElapsedMs - startMs,
                    isManual = true
                )
            )
        }
        manualBreakStartElapsedMs = null
        lastShotElapsedRealtimeMs = SystemClock.elapsedRealtime()
        autoBreakCountedForCurrentIdle = false
        isPaused = false
        stateHolder.update {
            it.copy(
                isPaused = false,
                isOnBreak = false,
                currentBreakSeconds = 0L
            )
        }
        lifecycleScope.launch { healthController.resume() }
    }

    private fun stopSession() {
        val sessionId = activeSessionId ?: run {
            stopSelf()
            return
        }
        timerJob?.cancel()
        unregisterImuSensors()

        // Close any open manual break at stop time
        val openBreakStart = manualBreakStartElapsedMs
        if (isPaused && openBreakStart != null) {
            val stopElapsedMs = (SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs).coerceAtLeast(openBreakStart)
            if (stopElapsedMs > openBreakStart) {
                manualBreaks.add(
                    RestBreakInterval(
                        startElapsedMs = openBreakStart,
                        endElapsedMs = stopElapsedMs,
                        durationMs = stopElapsedMs - openBreakStart,
                        isManual = true
                    )
                )
            }
            manualBreakStartElapsedMs = null
        }

        lifecycleScope.launch {
            detector?.flush()
            activeSessionId = null
            lastShotInsertJob?.join()
            healthController.stop()
            val csvFile = if (isDebugCsvEnabled) csvLogger.stopSession() else null

            val endEpoch = System.currentTimeMillis()
            val elapsedSec = stateHolder.state.value.elapsedSeconds
                .coerceAtLeast((endEpoch - sessionStartEpochMs) / 1000L)

            val avgSpeed = if (totalShots > 0) speedSumKmh / totalShots else 0f
            val avgHr = if (hrCount > 0) (hrSum / hrCount).toInt() else 0

            val app = application as BadmintonApp
            val sessionShots = app.database.sessionDao().getShotsForSession(sessionId)
            val hrSamples = app.database.sessionDao().getHeartRateSamplesForSession(sessionId)
            val rallySummary = RallyAnalyzer.analyze(
                elapsedShotTimestampsMs = sessionShots.map { it.elapsedSessionMs },
                totalSessionDurationMs = elapsedSec * 1000L,
                manualBreaks = manualBreaks.toList()
            )
            val hrSummary = HeartRateAnalyzer.analyze(
                samples = hrSamples.map { HeartRatePoint(it.elapsedSessionMs, it.bpm) },
                breaks = rallySummary.breaks
            )
            val totalBreakSec = rallySummary.totalBreakSeconds.toLong().coerceAtMost(elapsedSec)
            val activePlaySec = (elapsedSec - totalBreakSec).coerceAtLeast(0L)
            val resolvedMaxHr = maxOf(maxHrBpm, hrSummary.maxBpm)

            val completedSession = WorkoutSessionEntity(
                id = sessionId,
                startedAtEpochMs = sessionStartEpochMs,
                endedAtEpochMs = endEpoch,
                durationSeconds = elapsedSec,
                racketHand = activeSettings.racketHand.name,
                crownOrientation = activeSettings.crownOrientation.name,
                sweetSpotRadiusMeters = activeSettings.sweetSpotRadiusMeters,
                totalShots = totalShots,
                forehandCount = forehandCount,
                backhandCount = backhandCount,
                maxSwingSpeedKmh = maxSwingSpeedKmh,
                avgSwingSpeedKmh = avgSpeed,
                avgHeartRateBpm = avgHr,
                maxHeartRateBpm = resolvedMaxHr,
                hrRecoveryBpm = hrSummary.hrRecoveryBpm,
                caloriesKcal = totalCaloriesKcal,
                breakCount = rallySummary.breakCount,
                totalBreakSeconds = totalBreakSec,
                activePlaySeconds = activePlaySec,
                csvFilePath = csvFile?.absolutePath
            )
            app.database.sessionDao().updateSession(completedSession)

            // Automatically sync completed session + all shot & HR events to paired Android phone
            app.dataLayerExporter.syncSessionToPhone(completedSession, sessionShots, hrSamples)

            stateHolder.markCompleted(sessionId)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun registerImuSensors(): String {
        val thread = HandlerThread("BadmintonImuThread").apply { start() }
        val handler = Handler(thread.looper)
        sensorThread = thread
        sensorHandler = handler

        val sensors = listOf(
            Sensor.TYPE_ACCELEROMETER to "ACC",
            Sensor.TYPE_GYROSCOPE to "GYR",
            Sensor.TYPE_GAME_ROTATION_VECTOR to "ROT",
            Sensor.TYPE_GRAVITY to "GRV",
            Sensor.TYPE_LINEAR_ACCELERATION to "LIN"
        )

        val notes = mutableListOf<String>()
        for ((type, label) in sensors) {
            val sensor = sensorManager.getDefaultSensor(type)
            if (sensor == null) {
                Log.w(TAG, "Sensor $label (type=$type) unavailable on device")
                notes.add("$label:N/A")
                continue
            }

            val samplingUs = maxOf(TARGET_SAMPLING_PERIOD_US, sensor.minDelay)
            val fifoMax = sensor.fifoMaxEventCount
            val latencyUs = computeSafeBatchLatencyUs(fifoMax, samplingUs)

            val registered = sensorManager.registerListener(
                this,
                sensor,
                samplingUs,
                latencyUs,
                handler
            )
            Log.i(
                TAG,
                "Registered $label (${sensor.name}): samplingUs=$samplingUs, " +
                    "fifoMax=$fifoMax, batchLatencyUs=$latencyUs, ok=$registered"
            )
            if (fifoMax == 0) {
                notes.add("$label:noFIFO")
            } else if (latencyUs < TARGET_FIFO_LATENCY_US) {
                notes.add("$label:${latencyUs / 1000}ms")
            }
        }

        return if (notes.isEmpty()) "FIFO 750ms @ 200Hz" else notes.joinToString(" ")
    }

    /**
     * Checks `sensor.fifoMaxEventCount` and gracefully scales down `maxReportLatencyUs`
     * if a sensor has a small or absent hardware FIFO buffer.
     */
    private fun computeSafeBatchLatencyUs(fifoMaxEventCount: Int, samplingPeriodUs: Int): Int {
        if (fifoMaxEventCount <= 0) {
            Log.w(TAG, "Hardware FIFO unsupported (fifoMaxEventCount=0); falling back to streaming mode")
            return 0
        }
        // Keep 20% headroom so hardware FIFO never overflows between CPU wakes
        val maxSafeLatencyUs = (fifoMaxEventCount.toLong() * samplingPeriodUs * 80L) / 100L
        return minOf(TARGET_FIFO_LATENCY_US.toLong(), maxSafeLatencyUs).toInt().coerceAtLeast(0)
    }

    private fun unregisterImuSensors() {
        sensorManager.unregisterListener(this)
        sensorThread?.quitSafely()
        sensorThread = null
        sensorHandler = null
    }

    /**
     * Zero-allocation sensor hot path running on [BadmintonImuThread].
     */
    override fun onSensorChanged(event: SensorEvent) {
        if (isPaused) return
        val det = detector ?: return
        val ts = event.timestamp
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]

        var detectedShot: ShotEventData? = null
        val typeTag: String

        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                typeTag = "ACC"
                detectedShot = det.onAccelerometer(ts, x, y, z)
            }
            Sensor.TYPE_GYROSCOPE -> {
                typeTag = "GYR"
                detectedShot = det.onGyroscope(ts, x, y, z)
                if (det.isGyroCalibrated && !stateHolder.state.value.isGyroCalibrated) {
                    stateHolder.update { it.copy(isGyroCalibrated = true) }
                }
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                typeTag = "ROT"
                val qw = if (event.values.size >= 4) {
                    event.values[3]
                } else {
                    val rem = 1f - (x * x + y * y + z * z)
                    if (rem > 0f) sqrt(rem) else 0f
                }
                detectedShot = det.onRotationVector(ts, x, y, z, qw)
            }
            Sensor.TYPE_GRAVITY -> {
                typeTag = "GRV"
                detectedShot = det.onGravity(ts, x, y, z)
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                typeTag = "LIN"
                detectedShot = det.onLinearAcceleration(ts, x, y, z)
            }
            else -> return
        }

        if (isDebugCsvEnabled) {
            csvLogger.logSample(
                timestampNs = ts,
                sensorType = typeTag,
                x = x,
                y = y,
                z = z,
                shotEventId = detectedShot?.shotIndex ?: -1,
                predictedLabel = detectedShot?.detailedLabel() ?: ""
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op on hot path
    }

    private fun handleDetectedShot(shot: ShotEventData) {
        val sessionId = activeSessionId ?: return

        totalShots++
        if (shot.shotType == ShotType.FOREHAND) forehandCount++ else backhandCount++
        speedSumKmh += shot.swingSpeedKmh

        val isNewMaxSpeed = shot.swingSpeedKmh > maxSwingSpeedKmh
        if (isNewMaxSpeed) {
            maxSwingSpeedKmh = shot.swingSpeedKmh
            triggerNewRecordHaptic()
        }

        lastShotElapsedRealtimeMs = SystemClock.elapsedRealtime()
        autoBreakCountedForCurrentIdle = false

        stateHolder.update {
            it.copy(
                totalShots = totalShots,
                forehandCount = forehandCount,
                backhandCount = backhandCount,
                maxSwingSpeedKmh = maxSwingSpeedKmh,
                lastShot = shot,
                isOnBreak = false,
                currentBreakSeconds = 0L
            )
        }

        val elapsedMs = SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs
        val app = application as BadmintonApp
        lastShotInsertJob = lifecycleScope.launch(Dispatchers.IO) {
            app.database.sessionDao().insertShot(
                ShotEventEntity(
                    sessionId = sessionId,
                    shotIndex = shot.shotIndex,
                    timestampNs = shot.timestampNs,
                    elapsedSessionMs = elapsedMs,
                    shotType = shot.shotType.name,
                    shotHeight = shot.shotHeight.name,
                    shotCategory = shot.shotCategory.name,
                    swingSpeedKmh = shot.swingSpeedKmh,
                    estimatedShuttleSpeedKmh = shot.estimatedShuttleSpeedKmh,
                    wristSpeedMs = shot.wristSpeedMs,
                    peakAngularVelocityRadPerSec = shot.peakAngularVelocityRadPerSec,
                    peakAccelG = shot.peakAccelG,
                    measurementQuality = shot.measurementQuality,
                    wasSensorClipped = shot.wasSensorClipped
                )
            )
        }
    }

    /**
     * Triggers a short, subtle vibration ONLY when the player sets a new max swing speed.
     */
    private fun triggerNewRecordHaptic() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        if (vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createOneShot(45L, 180))
        }
    }

    private fun startElapsedTimer() {
        timerJob?.cancel()
        val autoBreakThresholdSec = RallyAnalyzer.DEFAULT_REST_BREAK_THRESHOLD_MS / 1000L
        timerJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000L)
                if (isPaused) {
                    stateHolder.update {
                        it.copy(
                            elapsedSeconds = it.elapsedSeconds + 1L,
                            isOnBreak = true,
                            currentBreakSeconds = it.currentBreakSeconds + 1L,
                            totalBreakSeconds = it.totalBreakSeconds + 1L
                        )
                    }
                } else {
                    val idleSec = if (totalShots > 0) {
                        ((SystemClock.elapsedRealtime() - lastShotElapsedRealtimeMs) / 1000L).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val autoBreakActive = idleSec >= autoBreakThresholdSec
                    stateHolder.update { st ->
                        if (autoBreakActive) {
                            val addInitialThreshold = if (!autoBreakCountedForCurrentIdle) {
                                autoBreakCountedForCurrentIdle = true
                                true
                            } else {
                                false
                            }
                            st.copy(
                                elapsedSeconds = st.elapsedSeconds + 1L,
                                isOnBreak = true,
                                currentBreakSeconds = idleSec,
                                breakCount = if (addInitialThreshold) st.breakCount + 1 else st.breakCount,
                                totalBreakSeconds = st.totalBreakSeconds + if (addInitialThreshold) autoBreakThresholdSec else 1L
                            )
                        } else {
                            st.copy(
                                elapsedSeconds = st.elapsedSeconds + 1L,
                                isOnBreak = false,
                                currentBreakSeconds = 0L
                            )
                        }
                    }
                }
            }
        }
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        timerJob?.cancel()
        unregisterImuSensors()
        super.onDestroy()
    }
}
