package com.badminton.wear.dsp

import kotlin.math.sqrt

/**
 * Deterministic, zero-allocation-on-hot-path badminton shot detection and physics engine.
 *
 * Feed raw hardware sensor events via [onAccelerometer], [onGyroscope], [onLinearAcceleration],
 * and [onGravity]. Events are normalized into the canonical wrist frame via [normalizer]
 * and buffered in primitive [ImuRingBuffer]s.
 *
 * When a confirmed shot is detected, [onShotDetected] is invoked (or returned from the
 * triggering method) with the computed [ShotEventData].
 */
class BadmintonShotDetector(
    private var normalizer: CoordinateNormalizer,
    private var config: DetectorConfig = DetectorConfig(),
    private val onShotDetected: ((ShotEventData) -> Unit)? = null
) {
    // 64 samples @ 200 Hz = 320 ms sliding window (zero allocation)
    private val accelBuffer = ImuRingBuffer(64)
    private val gyroBuffer = ImuRingBuffer(64)
    private val linearAccelBuffer = ImuRingBuffer(64)

    // Latest canonical gravity vector (default neutral upright/horizontal ready stance)
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = DetectorConfig.GRAVITY_MS2
    private var hasGravity = false

    // Impact candidate state machine (primitive fields only)
    private var pendingImpact = false
    private var triggerTimestampNs = 0L
    private var peakAccelTimestampNs = 0L
    private var peakAccelMagMs2 = 0f

    private var lastConfirmedShotTimestampNs = Long.MIN_VALUE / 2
    private var shotCounter = 0

    fun updateSettings(normalizer: CoordinateNormalizer, config: DetectorConfig) {
        this.normalizer = normalizer
        this.config = config
    }

    fun reset() {
        accelBuffer.clear()
        gyroBuffer.clear()
        linearAccelBuffer.clear()
        hasGravity = false
        gravityX = 0f
        gravityY = 0f
        gravityZ = DetectorConfig.GRAVITY_MS2
        pendingImpact = false
        triggerTimestampNs = 0L
        peakAccelTimestampNs = 0L
        peakAccelMagMs2 = 0f
        lastConfirmedShotTimestampNs = Long.MIN_VALUE / 2
        shotCounter = 0
    }

    /**
     * Ingest raw `TYPE_GRAVITY` sample (m/s^2). Zero allocation.
     */
    fun onGravity(timestampNs: Long, rawX: Float, rawY: Float, rawZ: Float) {
        gravityX = normalizer.linearX(rawX)
        gravityY = normalizer.linearY(rawY)
        gravityZ = normalizer.linearZ(rawZ)
        hasGravity = true
    }

    /**
     * Ingest raw `TYPE_LINEAR_ACCELERATION` sample (m/s^2). Zero allocation.
     */
    fun onLinearAcceleration(timestampNs: Long, rawX: Float, rawY: Float, rawZ: Float) {
        val cx = normalizer.linearX(rawX)
        val cy = normalizer.linearY(rawY)
        val cz = normalizer.linearZ(rawZ)
        linearAccelBuffer.push(timestampNs, cx, cy, cz)
    }

    /**
     * Ingest raw `TYPE_ACCELEROMETER` sample (m/s^2).
     * Returns a [ShotEventData] only when a pending impact window finalizes into a valid shot.
     */
    fun onAccelerometer(timestampNs: Long, rawX: Float, rawY: Float, rawZ: Float): ShotEventData? {
        val cx = normalizer.linearX(rawX)
        val cy = normalizer.linearY(rawY)
        val cz = normalizer.linearZ(rawZ)
        accelBuffer.push(timestampNs, cx, cy, cz)

        val mag = sqrt(cx * cx + cy * cy + cz * cz)

        if (!pendingImpact) {
            val cooldownElapsed = (timestampNs - lastConfirmedShotTimestampNs) >= config.cooldownNs
            if (cooldownElapsed && mag >= config.impactAccelThresholdMs2) {
                pendingImpact = true
                triggerTimestampNs = timestampNs
                peakAccelTimestampNs = timestampNs
                peakAccelMagMs2 = mag
            }
            return null
        }

        // Update peak within capture window
        if (mag > peakAccelMagMs2 && (timestampNs - triggerTimestampNs) <= config.peakCaptureWindowNs) {
            peakAccelMagMs2 = mag
            peakAccelTimestampNs = timestampNs
        }

        // Finalize once peak capture window has passed and gyro caught up (or timeout at 2x window)
        val elapsedSinceTrigger = timestampNs - triggerTimestampNs
        val gyroCaughtUp = gyroBuffer.size > 0 &&
            gyroBuffer.latestTimestampNs() >= triggerTimestampNs + config.peakCaptureWindowNs
        val timedOut = elapsedSinceTrigger >= config.peakCaptureWindowNs * 2L

        if (elapsedSinceTrigger >= config.peakCaptureWindowNs && (gyroCaughtUp || timedOut)) {
            return finalizePendingImpact()
        }
        return null
    }

    /**
     * Ingest raw `TYPE_GYROSCOPE` sample (rad/s).
     * Also checks whether a pending accelerometer impact can now be finalized.
     */
    fun onGyroscope(timestampNs: Long, rawGx: Float, rawGy: Float, rawGz: Float): ShotEventData? {
        val gx = normalizer.gyroX(rawGx)
        val gy = normalizer.gyroY(rawGy)
        val gz = normalizer.gyroZ(rawGz)
        gyroBuffer.push(timestampNs, gx, gy, gz)

        if (pendingImpact && timestampNs >= triggerTimestampNs + config.peakCaptureWindowNs) {
            return finalizePendingImpact()
        }
        return null
    }

    /**
     * Forces evaluation of any pending impact (useful at end of session or discrete test traces).
     */
    fun flush(): ShotEventData? {
        return if (pendingImpact) finalizePendingImpact() else null
    }

    private fun finalizePendingImpact(): ShotEventData? {
        val impactTs = peakAccelTimestampNs
        val peakAccelG = peakAccelMagMs2 / DetectorConfig.GRAVITY_MS2
        pendingImpact = false

        val gyroCount = gyroBuffer.size
        if (gyroCount < 2) return null

        // 1. Evaluate peak angular velocity in [impactTs - 60ms, impactTs + 15ms]
        //    and sustained pre-impact swing energy in [impactTs - 100ms, impactTs - 15ms].
        val peakWindowStart = impactTs - 60_000_000L
        val peakWindowEnd = impactTs + config.peakCaptureWindowNs
        val preEnergyStart = impactTs - 100_000_000L
        val preEnergyEnd = impactTs - 15_000_000L

        var peakGyroMag = 0f
        var preEnergySum = 0f
        var preEnergyCount = 0

        for (i in 0 until gyroCount) {
            val ts = gyroBuffer.timestampAt(i)
            val gx = gyroBuffer.xAt(i)
            val gy = gyroBuffer.yAt(i)
            val gz = gyroBuffer.zAt(i)
            val mag = sqrt(gx * gx + gy * gy + gz * gz)

            if (ts in peakWindowStart..peakWindowEnd && mag > peakGyroMag) {
                peakGyroMag = mag
            }
            if (ts in preEnergyStart..preEnergyEnd) {
                preEnergySum += mag
                preEnergyCount++
            }
        }

        if (peakGyroMag < config.minPeakGyroRadPerSec) {
            return null
        }

        val meanPreSwingGyro = if (preEnergyCount > 0) preEnergySum / preEnergyCount else 0f
        if (meanPreSwingGyro < config.minPreSwingMeanGyroRadPerSec) {
            return null
        }

        // 2. Classify Forehand vs Backhand by integrating canonical pronation (omega_x)
        //    and horizontal swing (omega_y) over [impactTs - preImpactWindowNs, impactTs].
        val classStart = impactTs - config.preImpactWindowNs
        var deltaThetaX = 0f
        var deltaThetaY = 0f
        var prevTs = Long.MIN_VALUE
        var prevGx = 0f
        var prevGy = 0f

        for (i in 0 until gyroCount) {
            val ts = gyroBuffer.timestampAt(i)
            if (ts < classStart || ts > impactTs) continue
            val gx = gyroBuffer.xAt(i)
            val gy = gyroBuffer.yAt(i)
            if (prevTs != Long.MIN_VALUE) {
                val dtSec = (ts - prevTs) * 1e-9f
                if (dtSec > 0f && dtSec < 0.05f) {
                    deltaThetaX += 0.5f * (prevGx + gx) * dtSec
                    deltaThetaY += 0.5f * (prevGy + gy) * dtSec
                }
            }
            prevTs = ts
            prevGx = gx
            prevGy = gy
        }

        // +deltaThetaX = pronation (FH), -deltaThetaY = forward forehand sweep (FH)
        val classificationScore = 0.70f * deltaThetaX + 0.30f * (-deltaThetaY)
        val shotType = if (classificationScore >= 0f) ShotType.FOREHAND else ShotType.BACKHAND

        // 3. Classify Height / Plane using canonical gravity_x at impact
        val shotHeight = when {
            gravityX < -config.heightGravityThresholdMs2 -> ShotHeight.OVERHEAD
            gravityX > config.heightGravityThresholdMs2 -> ShotHeight.UNDERHAND
            else -> ShotHeight.DRIVE
        }

        // 4. Compute wrist translational velocity via trapezoidal integration over pre-impact window
        val wristSpeedMs = computeWristSpeedMs(classStart, impactTs)
            .coerceIn(0f, config.maxWristSpeedMs)

        // 5. Racket head velocity: v_head = v_wrist + (omega_peak * r)
        val headSpeedMs = wristSpeedMs + (peakGyroMag * config.sweetSpotRadiusMeters)
        val swingSpeedKmh = headSpeedMs * 3.6f
        val estimatedShuttleSpeedKmh = swingSpeedKmh * config.shuttleSpeedMultiplier

        lastConfirmedShotTimestampNs = impactTs
        shotCounter++

        val event = ShotEventData(
            shotIndex = shotCounter,
            timestampNs = impactTs,
            shotType = shotType,
            shotHeight = shotHeight,
            swingSpeedKmh = swingSpeedKmh,
            estimatedShuttleSpeedKmh = estimatedShuttleSpeedKmh,
            wristSpeedMs = wristSpeedMs,
            peakAngularVelocityRadPerSec = peakGyroMag,
            peakAccelG = peakAccelG,
            classificationScore = classificationScore
        )
        onShotDetected?.invoke(event)
        return event
    }

    private fun computeWristSpeedMs(windowStartNs: Long, windowEndNs: Long): Float {
        // Prefer dedicated TYPE_LINEAR_ACCELERATION buffer if populated in window
        val useLinear = linearAccelBuffer.size >= 2 &&
            linearAccelBuffer.latestTimestampNs() >= windowStartNs

        val buf = if (useLinear) linearAccelBuffer else accelBuffer
        val subtractGravity = !useLinear && hasGravity
        val count = buf.size
        if (count < 2) return 0f

        var vx = 0f
        var vy = 0f
        var vz = 0f
        var prevTs = Long.MIN_VALUE
        var prevAx = 0f
        var prevAy = 0f
        var prevAz = 0f

        for (i in 0 until count) {
            val ts = buf.timestampAt(i)
            if (ts < windowStartNs || ts > windowEndNs) continue

            val ax = if (subtractGravity) buf.xAt(i) - gravityX else buf.xAt(i)
            val ay = if (subtractGravity) buf.yAt(i) - gravityY else buf.yAt(i)
            val az = if (subtractGravity) buf.zAt(i) - gravityZ else buf.zAt(i)

            if (prevTs != Long.MIN_VALUE) {
                val dtSec = (ts - prevTs) * 1e-9f
                if (dtSec > 0f && dtSec < 0.05f) {
                    vx += 0.5f * (prevAx + ax) * dtSec
                    vy += 0.5f * (prevAy + ay) * dtSec
                    vz += 0.5f * (prevAz + az) * dtSec
                }
            }
            prevTs = ts
            prevAx = ax
            prevAy = ay
            prevAz = az
        }

        return sqrt(vx * vx + vy * vy + vz * vz)
    }
}
