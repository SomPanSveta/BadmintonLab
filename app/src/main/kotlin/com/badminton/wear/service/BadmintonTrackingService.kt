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
import com.badminton.wear.data.db.ShotEventEntity
import com.badminton.wear.data.db.WorkoutSessionEntity
import com.badminton.wear.data.logging.RawImuCsvLogger
import com.badminton.wear.data.preferences.UserSettings
import com.badminton.wear.dsp.BadmintonShotDetector
import com.badminton.wear.dsp.CoordinateNormalizer
import com.badminton.wear.dsp.DetectorConfig
import com.badminton.wear.dsp.ShotEventData
import com.badminton.wear.dsp.ShotType
import com.badminton.wear.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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

    private var timerJob: Job? = null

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
                stateHolder.update { it.copy(heartRateBpm = bpm) }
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

            sessionStartEpochMs = System.currentTimeMillis()
            sessionStartElapsedRealtimeMs = SystemClock.elapsedRealtime()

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

            detector = BadmintonShotDetector(
                normalizer = CoordinateNormalizer(settings.racketHand, settings.crownOrientation),
                config = DetectorConfig(sweetSpotRadiusMeters = settings.sweetSpotRadiusMeters),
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
        stateHolder.update { it.copy(isPaused = true) }
        lifecycleScope.launch { healthController.pause() }
    }

    private fun resumeSession() {
        if (activeSessionId == null || !isPaused) return
        isPaused = false
        stateHolder.update { it.copy(isPaused = false) }
        lifecycleScope.launch { healthController.resume() }
    }

    private fun stopSession() {
        val sessionId = activeSessionId ?: run {
            stopSelf()
            return
        }
        activeSessionId = null
        timerJob?.cancel()
        unregisterImuSensors()

        lifecycleScope.launch {
            detector?.flush()
            healthController.stop()
            val csvFile = if (isDebugCsvEnabled) csvLogger.stopSession() else null

            val endEpoch = System.currentTimeMillis()
            val elapsedSec = stateHolder.state.value.elapsedSeconds
                .coerceAtLeast((endEpoch - sessionStartEpochMs) / 1000L)

            val avgSpeed = if (totalShots > 0) speedSumKmh / totalShots else 0f
            val avgHr = if (hrCount > 0) (hrSum / hrCount).toInt() else 0

            val app = application as BadmintonApp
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
                csvFilePath = csvFile?.absolutePath
            )
            app.database.sessionDao().updateSession(completedSession)

            // Automatically sync completed session + all shot events to paired Android phone
            val sessionShots = app.database.sessionDao().getShotsForSession(sessionId)
            app.dataLayerExporter.syncSessionToPhone(completedSession, sessionShots)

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
            }
            Sensor.TYPE_GRAVITY -> {
                typeTag = "GRV"
                det.onGravity(ts, x, y, z)
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                typeTag = "LIN"
                det.onLinearAcceleration(ts, x, y, z)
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
                predictedLabel = detectedShot?.shortLabel() ?: ""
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

        stateHolder.update {
            it.copy(
                totalShots = totalShots,
                forehandCount = forehandCount,
                backhandCount = backhandCount,
                maxSwingSpeedKmh = maxSwingSpeedKmh,
                lastShot = shot
            )
        }

        val elapsedMs = SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs
        val app = application as BadmintonApp
        lifecycleScope.launch(Dispatchers.IO) {
            app.database.sessionDao().insertShot(
                ShotEventEntity(
                    sessionId = sessionId,
                    shotIndex = shot.shotIndex,
                    timestampNs = shot.timestampNs,
                    elapsedSessionMs = elapsedMs,
                    shotType = shot.shotType.name,
                    shotHeight = shot.shotHeight.name,
                    swingSpeedKmh = shot.swingSpeedKmh,
                    estimatedShuttleSpeedKmh = shot.estimatedShuttleSpeedKmh,
                    wristSpeedMs = shot.wristSpeedMs,
                    peakAngularVelocityRadPerSec = shot.peakAngularVelocityRadPerSec,
                    peakAccelG = shot.peakAccelG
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
        timerJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000L)
                if (!isPaused) {
                    stateHolder.update { it.copy(elapsedSeconds = it.elapsedSeconds + 1L) }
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
            .setContentTitle("Badminton Session Active")
            .setContentText("200 Hz IMU shot tracking running")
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
            "Badminton Workout Tracking",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps high-frequency IMU tracking active in Ambient mode"
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        timerJob?.cancel()
        unregisterImuSensors()
        super.onDestroy()
    }
}
