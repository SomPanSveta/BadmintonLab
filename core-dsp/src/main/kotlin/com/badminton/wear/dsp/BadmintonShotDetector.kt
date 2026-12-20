package com.badminton.wear.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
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
    // 256 samples @ 200 Hz = 1.28 s sliding window (zero allocation; safely covers 750 ms hardware FIFO batches)
    private val accelBuffer = ImuRingBuffer(BUFFER_CAPACITY)
    private val gyroBuffer = ImuRingBuffer(BUFFER_CAPACITY)
    private val linearAccelBuffer = ImuRingBuffer(BUFFER_CAPACITY)
    private val gravityBuffer = ImuRingBuffer(BUFFER_CAPACITY)
    private val gyroBiasEstimator = GyroBiasEstimator()

    // Pre-allocated scratch buffers for zero-allocation 3D wrist velocity integration & peak refinement
    private val wristVelTs = LongArray(BUFFER_CAPACITY)
    private val wristVelX = FloatArray(BUFFER_CAPACITY)
    private val wristVelY = FloatArray(BUFFER_CAPACITY)
    private val wristVelZ = FloatArray(BUFFER_CAPACITY)
    private val headSpeedSeries = FloatArray(BUFFER_CAPACITY)
    private val scratchGravity = FloatArray(3)
    private val scratchWristVel = FloatArray(3)

    val isGyroCalibrated: Boolean
        get() = gyroBiasEstimator.isCalibrated

    val gyroBiasNormRadPerSec: Float
        get() = gyroBiasEstimator.biasMagnitudeRadPerSec

    // Latest canonical gravity vector (default neutral upright/horizontal ready stance)
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = DetectorConfig.GRAVITY_MS2
    private var hasGravity = false
    private var hasRotationVector = false

    // Fixed-size zero-allocation FIFO queue of pending impact candidates (handles multiple triggers
    // and false-positive bumps inside a single un-interleaved 750 ms ACC-first hardware FIFO batch).
    private val pendingTriggerTs = LongArray(MAX_PENDING_IMPACTS)
    private val pendingPeakTs = LongArray(MAX_PENDING_IMPACTS)
    private val pendingPeakMag = FloatArray(MAX_PENDING_IMPACTS)
    private val pendingSoft = BooleanArray(MAX_PENDING_IMPACTS)
    private var pendingHead = 0
    private var pendingCount = 0

    // Previous accelerometer sample for zero-allocation 3D jerk ||da/dt|| computation
    private var hasPrevAccel = false
    private var prevAccelTsNs = 0L
    private var prevAccelX = 0f
    private var prevAccelY = 0f
    private var prevAccelZ = 0f

    private var lastConfirmedShotTimestampNs = Long.MIN_VALUE / 2
    private var shotCounter = 0

    fun updateSettings(normalizer: CoordinateNormalizer, config: DetectorConfig) {
        val frameChanged = this.normalizer.hand != normalizer.hand ||
            this.normalizer.crownOrientation != normalizer.crownOrientation
        this.normalizer = normalizer
        this.config = config
        if (frameChanged) {
            accelBuffer.clear()
            gyroBuffer.clear()
            linearAccelBuffer.clear()
            gravityBuffer.clear()
            gyroBiasEstimator.reset()
            hasGravity = false
            hasRotationVector = false
            gravityX = 0f
            gravityY = 0f
            gravityZ = DetectorConfig.GRAVITY_MS2
            pendingHead = 0
            pendingCount = 0
            hasPrevAccel = false
        }
    }

    fun reset() {
        accelBuffer.clear()
        gyroBuffer.clear()
        linearAccelBuffer.clear()
        gravityBuffer.clear()
        gyroBiasEstimator.reset()
        hasGravity = false
        hasRotationVector = false
        gravityX = 0f
        gravityY = 0f
        gravityZ = DetectorConfig.GRAVITY_MS2
        pendingHead = 0
        pendingCount = 0
        hasPrevAccel = false
        prevAccelTsNs = 0L
        prevAccelX = 0f
        prevAccelY = 0f
        prevAccelZ = 0f
        lastConfirmedShotTimestampNs = Long.MIN_VALUE / 2
        shotCounter = 0
    }

    /**
     * Ingest raw `TYPE_GAME_ROTATION_VECTOR` unit quaternion `(qx, qy, qz, qw)`. Zero allocation.
     *
     * Computes instantaneous, lag-free gravity in the hardware body frame directly from the
     * quaternion (`R(q)^T * [0, 0, g]`), transforms it to the canonical wrist frame, and buffers it.
     * Once active, supersedes the slower low-pass `TYPE_GRAVITY` sensor.
     */
    fun onRotationVector(timestampNs: Long, qx: Float, qy: Float, qz: Float, qw: Float): ShotEventData? {
        val normSq = qx * qx + qy * qy + qz * qz + qw * qw
        if (normSq < 1e-6f) return null
        val invNorm = 1f / sqrt(normSq)
        val x = qx * invNorm
        val y = qy * invNorm
        val z = qz * invNorm
        val w = qw * invNorm

        // World +Z unit vector [0, 0, 1] rotated into device/body frame, scaled by g
        val rawGx = 2f * (x * z - w * y) * DetectorConfig.GRAVITY_MS2
        val rawGy = 2f * (y * z + w * x) * DetectorConfig.GRAVITY_MS2
        val rawGz = (1f - 2f * (x * x + y * y)) * DetectorConfig.GRAVITY_MS2

        gravityX = normalizer.linearX(rawGx)
        gravityY = normalizer.linearY(rawGy)
        gravityZ = normalizer.linearZ(rawGz)
        hasGravity = true
        hasRotationVector = true
        gravityBuffer.push(timestampNs, gravityX, gravityY, gravityZ)
        return drainReadyPendingImpacts(timestampNs)
    }

    /**
     * Ingest raw `TYPE_GRAVITY` sample (m/s^2). Zero allocation.
     * Ignored when lag-free `TYPE_GAME_ROTATION_VECTOR` is already providing orientation.
     */
    fun onGravity(timestampNs: Long, rawX: Float, rawY: Float, rawZ: Float): ShotEventData? {
        if (hasRotationVector) return null
        gravityX = normalizer.linearX(rawX)
        gravityY = normalizer.linearY(rawY)
        gravityZ = normalizer.linearZ(rawZ)
        hasGravity = true
        gravityBuffer.push(timestampNs, gravityX, gravityY, gravityZ)
        return drainReadyPendingImpacts(timestampNs)
    }

    /**
     * Ingest raw `TYPE_LINEAR_ACCELERATION` sample (m/s^2). Zero allocation.
     */
    fun onLinearAcceleration(timestampNs: Long, rawX: Float, rawY: Float, rawZ: Float): ShotEventData? {
        val cx = normalizer.linearX(rawX)
        val cy = normalizer.linearY(rawY)
        val cz = normalizer.linearZ(rawZ)
        linearAccelBuffer.push(timestampNs, cx, cy, cz)
        return drainReadyPendingImpacts(timestampNs)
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
        if (config.enableOnlineGyroBiasCalibration) {
            gyroBiasEstimator.onAccelerometer(cx, cy, cz)
        }

        val mag = sqrt(cx * cx + cy * cy + cz * cz)

        // Compute instantaneous 3D jerk ||da/dt|| (m/s^3) for soft/net shot detection
        var jerkMs3 = 0f
        if (hasPrevAccel) {
            val dtSec = (timestampNs - prevAccelTsNs) * 1e-9f
            if (dtSec in 0.001f..0.05f) {
                val dax = cx - prevAccelX
                val day = cy - prevAccelY
                val daz = cz - prevAccelZ
                jerkMs3 = sqrt(dax * dax + day * day + daz * daz) / dtSec
            }
        }
        hasPrevAccel = true
        prevAccelTsNs = timestampNs
        prevAccelX = cx
        prevAccelY = cy
        prevAccelZ = cz

        val tailIdx = if (pendingCount > 0) (pendingHead + pendingCount - 1) and PENDING_MASK else -1
        val tailCaptureOpen = tailIdx >= 0 &&
            (timestampNs - pendingTriggerTs[tailIdx]) <= config.peakCaptureWindowNs

        if (tailCaptureOpen) {
            // Update peak within capture window (promote soft trigger to power hit if accel crosses power threshold)
            if (pendingSoft[tailIdx] && mag >= config.impactAccelThresholdMs2) {
                pendingSoft[tailIdx] = false
                pendingTriggerTs[tailIdx] = timestampNs
                pendingPeakTs[tailIdx] = timestampNs
                pendingPeakMag[tailIdx] = mag
            } else if (mag > pendingPeakMag[tailIdx]) {
                pendingPeakMag[tailIdx] = mag
                pendingPeakTs[tailIdx] = timestampNs
            }
        } else {
            val cooldownElapsed = (timestampNs - lastConfirmedShotTimestampNs) >= config.cooldownNs
            if (cooldownElapsed) {
                val powerHit = mag >= config.impactAccelThresholdMs2
                val softJerkHit = config.enableSoftShotJerkDetection &&
                    mag >= config.softImpactAccelThresholdMs2 &&
                    jerkMs3 >= config.softShotJerkThresholdMs3
                if (powerHit || softJerkHit) {
                    enqueuePendingImpact(
                        triggerTs = timestampNs,
                        peakTs = timestampNs,
                        peakMag = mag,
                        isSoft = !powerHit
                    )
                }
            }
        }

        return drainReadyPendingImpacts(timestampNs)
    }

    /**
     * Ingest raw `TYPE_GYROSCOPE` sample (rad/s).
     * Also checks whether any pending accelerometer impacts can now be finalized.
     */
    fun onGyroscope(timestampNs: Long, rawGx: Float, rawGy: Float, rawGz: Float): ShotEventData? {
        val rawCanonGx = normalizer.gyroX(rawGx)
        val rawCanonGy = normalizer.gyroY(rawGy)
        val rawCanonGz = normalizer.gyroZ(rawGz)
        val gx: Float
        val gy: Float
        val gz: Float
        if (config.enableOnlineGyroBiasCalibration) {
            gyroBiasEstimator.onGyroscope(rawCanonGx, rawCanonGy, rawCanonGz)
            gx = rawCanonGx - gyroBiasEstimator.biasX
            gy = rawCanonGy - gyroBiasEstimator.biasY
            gz = rawCanonGz - gyroBiasEstimator.biasZ
        } else {
            gx = rawCanonGx
            gy = rawCanonGy
            gz = rawCanonGz
        }
        gyroBuffer.push(timestampNs, gx, gy, gz)

        return drainReadyPendingImpacts(timestampNs)
    }

    /**
     * Forces evaluation of all pending impacts (useful at end of session or discrete test traces).
     * Invokes [onShotDetected] for each confirmed shot and returns the last confirmed [ShotEventData].
     */
    fun flush(): ShotEventData? {
        var lastShot: ShotEventData? = null
        while (pendingCount > 0) {
            val idx = pendingHead
            val impactTs = pendingPeakTs[idx]
            val peakMag = pendingPeakMag[idx]
            val isSoft = pendingSoft[idx]
            pendingHead = (pendingHead + 1) and PENDING_MASK
            pendingCount--
            finalizePendingImpact(impactTs, peakMag, isSoft)?.let { lastShot = it }
        }
        return lastShot
    }

    private fun enqueuePendingImpact(triggerTs: Long, peakTs: Long, peakMag: Float, isSoft: Boolean) {
        if (pendingCount == MAX_PENDING_IMPACTS) {
            // Queue is sized at 64 (>= 960 ms at 15 ms capture window); if saturated, drop oldest stale slot
            pendingHead = (pendingHead + 1) and PENDING_MASK
            pendingCount--
        }
        val writeIdx = (pendingHead + pendingCount) and PENDING_MASK
        pendingTriggerTs[writeIdx] = triggerTs
        pendingPeakTs[writeIdx] = peakTs
        pendingPeakMag[writeIdx] = peakMag
        pendingSoft[writeIdx] = isSoft
        pendingCount++
    }

    private fun drainReadyPendingImpacts(currentTsNs: Long): ShotEventData? {
        var lastConfirmed: ShotEventData? = null
        while (pendingCount > 0) {
            val idx = pendingHead
            val triggerTs = pendingTriggerTs[idx]
            val peakTs = pendingPeakTs[idx]
            val finalizeTargetNs = peakTs + config.peakCaptureWindowNs

            val accelLatest = if (accelBuffer.size > 0) accelBuffer.latestTimestampNs() else Long.MIN_VALUE
            val gyroLatest = if (gyroBuffer.size > 0) gyroBuffer.latestTimestampNs() else Long.MIN_VALUE
            val latestClockNs = maxOf(currentTsNs, maxOf(accelLatest, gyroLatest))
            val timedOut = (latestClockNs - triggerTs) >= FIFO_SYNC_TIMEOUT_NS

            val accelReady = accelLatest >= finalizeTargetNs
            val gyroReady = gyroLatest >= finalizeTargetNs
            // If orientation/linear-accel streams are active (>= 2 samples), wait for them to catch up
            // to finalizeTargetNs as well so ACC+GYR-first FIFO flushes never evaluate against stale gravity.
            val gravityReady = gravityBuffer.size < 2 || gravityBuffer.latestTimestampNs() >= finalizeTargetNs
            val linearReady = linearAccelBuffer.size < 2 || linearAccelBuffer.latestTimestampNs() >= finalizeTargetNs

            val allReady = accelReady && gyroReady && gravityReady && linearReady
            if (!allReady && !timedOut) {
                break
            }

            val peakMag = pendingPeakMag[idx]
            val isSoft = pendingSoft[idx]
            pendingHead = (pendingHead + 1) and PENDING_MASK
            pendingCount--

            finalizePendingImpact(peakTs, peakMag, isSoft)?.let { lastConfirmed = it }
        }
        return lastConfirmed
    }

    private fun finalizePendingImpact(
        impactTs: Long,
        peakAccelMagMs2: Float,
        isSoftTrigger: Boolean
    ): ShotEventData? {
        if ((impactTs - lastConfirmedShotTimestampNs) < config.cooldownNs) {
            return null
        }
        val peakAccelG = peakAccelMagMs2 / DetectorConfig.GRAVITY_MS2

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
        var gyroWinFirstIdx = -1
        var gyroWinLastIdx = -1

        for (i in 0 until gyroCount) {
            val ts = gyroBuffer.timestampAt(i)
            val gx = gyroBuffer.xAt(i)
            val gy = gyroBuffer.yAt(i)
            val gz = gyroBuffer.zAt(i)
            val mag = sqrt(gx * gx + gy * gy + gz * gz)

            if (ts in peakWindowStart..peakWindowEnd) {
                if (gyroWinFirstIdx < 0) gyroWinFirstIdx = i
                gyroWinLastIdx = i
                if (mag > peakGyroMag) {
                    peakGyroMag = mag
                }
            }
            if (ts in preEnergyStart..preEnergyEnd) {
                preEnergySum += mag
                preEnergyCount++
            }
        }

        // Check for hardware gyroscope rail clipping and reconstruct unclipped axis peaks
        val reconGx = if (gyroWinFirstIdx >= 0) {
            PeakReconstructor.reconstructClippedAxisPeak(
                gyroBuffer, 0, gyroWinFirstIdx, gyroWinLastIdx, config.gyroMaxRangeRadPerSec
            )
        } else 0f
        val reconGy = if (gyroWinFirstIdx >= 0) {
            PeakReconstructor.reconstructClippedAxisPeak(
                gyroBuffer, 1, gyroWinFirstIdx, gyroWinLastIdx, config.gyroMaxRangeRadPerSec
            )
        } else 0f
        val reconGz = if (gyroWinFirstIdx >= 0) {
            PeakReconstructor.reconstructClippedAxisPeak(
                gyroBuffer, 2, gyroWinFirstIdx, gyroWinLastIdx, config.gyroMaxRangeRadPerSec
            )
        } else 0f
        val gyroClipped = (reconGx != 0f) || (reconGy != 0f) || (reconGz != 0f)

        // Check for hardware accelerometer rail clipping
        var accelWinFirstIdx = -1
        var accelWinLastIdx = -1
        val accelCount = accelBuffer.size
        for (i in 0 until accelCount) {
            val ts = accelBuffer.timestampAt(i)
            if (ts in peakWindowStart..peakWindowEnd) {
                if (accelWinFirstIdx < 0) accelWinFirstIdx = i
                accelWinLastIdx = i
            }
        }
        val accelClipped = if (accelWinFirstIdx >= 0 && config.accelMaxRangeMs2 > 0f) {
            PeakReconstructor.reconstructClippedAxisPeak(accelBuffer, 0, accelWinFirstIdx, accelWinLastIdx, config.accelMaxRangeMs2) != 0f ||
                PeakReconstructor.reconstructClippedAxisPeak(accelBuffer, 1, accelWinFirstIdx, accelWinLastIdx, config.accelMaxRangeMs2) != 0f ||
                PeakReconstructor.reconstructClippedAxisPeak(accelBuffer, 2, accelWinFirstIdx, accelWinLastIdx, config.accelMaxRangeMs2) != 0f
        } else false
        val wasClipped = gyroClipped || accelClipped

        val requiredPeakGyro = if (isSoftTrigger) {
            config.softMinPeakGyroRadPerSec
        } else {
            config.minPeakGyroRadPerSec
        }
        val requiredPreSwingGyro = if (isSoftTrigger) {
            config.softMinPreSwingMeanGyroRadPerSec
        } else {
            config.minPreSwingMeanGyroRadPerSec
        }

        if (peakGyroMag < requiredPeakGyro) {
            return null
        }

        val meanPreSwingGyro = if (preEnergyCount > 0) preEnergySum / preEnergyCount else 0f
        if (meanPreSwingGyro < requiredPreSwingGyro) {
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

        // 3. Classify Height / Plane using time-matched canonical gravity_x at impact
        lookupGravityAt(impactTs, scratchGravity)
        val impactGravityX = scratchGravity[0]
        val shotHeight = when {
            impactGravityX < -config.heightGravityThresholdMs2 -> ShotHeight.OVERHEAD
            impactGravityX > config.heightGravityThresholdMs2 -> ShotHeight.UNDERHAND
            else -> ShotHeight.DRIVE
        }

        // 4. Integrate 3D wrist translational velocity vector over [classStart, peakWindowEnd]
        val wristSamples = computeWristVelocitySeries(classStart, peakWindowEnd)

        // 5. True 3D vector kinematics: v_head(t) = ||v_wrist(t) + (omega(t) x r)||
        //    Lever arm r in canonical wrist frame: distal (-X_c) + radial (-Y_c) at wristCockAngleDeg.
        val betaRad = (config.wristCockAngleDeg * PI / 180.0).toFloat()
        val rx = -config.sweetSpotRadiusMeters * cos(betaRad)
        val ry = -config.sweetSpotRadiusMeters * sin(betaRad)

        var peakHeadSpeedMs = 0f
        var peakHeadSeriesIdx = -1
        var headSeriesCount = 0
        var wristSpeedAtPeakMs = 0f
        val gyroClipThreshold = config.gyroMaxRangeRadPerSec * 0.98f

        for (i in 0 until gyroCount) {
            val ts = gyroBuffer.timestampAt(i)
            if (ts < peakWindowStart || ts > peakWindowEnd) continue

            var gx = gyroBuffer.xAt(i)
            var gy = gyroBuffer.yAt(i)
            var gz = gyroBuffer.zAt(i)

            // Substitute reconstructed unclipped peak only on same-polarity clipped rail samples
            if (reconGx != 0f && gx * reconGx > 0f && abs(gx) >= gyroClipThreshold) gx = reconGx
            if (reconGy != 0f && gy * reconGy > 0f && abs(gy) >= gyroClipThreshold) gy = reconGy
            if (reconGz != 0f && gz * reconGz > 0f && abs(gz) >= gyroClipThreshold) gz = reconGz

            val effGyroMag = sqrt(gx * gx + gy * gy + gz * gz)
            if (effGyroMag > peakGyroMag) {
                peakGyroMag = effGyroMag
            }

            // Cross product omega x r (with rz = 0):
            // v_rot = (-gz * ry, gz * rx, gx * ry - gy * rx)
            val vRotX = -gz * ry
            val vRotY = gz * rx
            val vRotZ = gx * ry - gy * rx

            lookupWristVelocityAt(ts, wristSamples, scratchWristVel)
            val vHeadX = scratchWristVel[0] + vRotX
            val vHeadY = scratchWristVel[1] + vRotY
            val vHeadZ = scratchWristVel[2] + vRotZ
            val headSpeed = sqrt(vHeadX * vHeadX + vHeadY * vHeadY + vHeadZ * vHeadZ)

            if (headSeriesCount < headSpeedSeries.size) {
                headSpeedSeries[headSeriesCount] = headSpeed
                if (headSpeed > peakHeadSpeedMs) {
                    peakHeadSpeedMs = headSpeed
                    peakHeadSeriesIdx = headSeriesCount
                    wristSpeedAtPeakMs = sqrt(
                        scratchWristVel[0] * scratchWristVel[0] +
                            scratchWristVel[1] * scratchWristVel[1] +
                            scratchWristVel[2] * scratchWristVel[2]
                    )
                }
                headSeriesCount++
            }
        }

        // Sub-sample parabolic refinement on unclipped discrete 200 Hz peak
        if (!gyroClipped && peakHeadSeriesIdx > 0 && peakHeadSeriesIdx < headSeriesCount - 1) {
            peakHeadSpeedMs = PeakReconstructor.refineDiscretePeak(
                headSpeedSeries[peakHeadSeriesIdx - 1],
                headSpeedSeries[peakHeadSeriesIdx],
                headSpeedSeries[peakHeadSeriesIdx + 1]
            )
        }

        val wristSpeedMs = wristSpeedAtPeakMs.coerceIn(0f, config.maxWristSpeedMs)
        val swingSpeedKmh = peakHeadSpeedMs * 3.6f
        val estimatedShuttleSpeedKmh = swingSpeedKmh * config.effectiveShuttleMultiplier()

        // 5b. Classify granular ShotCategory using plane, speed, and forearm pitch change through impact
        lookupGravityAt(impactTs - 20_000_000L, scratchGravity)
        val preImpactGravityX = scratchGravity[0]
        lookupGravityAt(impactTs + config.peakCaptureWindowNs, scratchGravity)
        val postImpactGravityX = scratchGravity[0]
        val deltaGravityX = postImpactGravityX - preImpactGravityX
        val shotCategory = classifyShotCategory(
            shotHeight = shotHeight,
            swingSpeedKmh = swingSpeedKmh,
            deltaGravityX = deltaGravityX,
            isSoftTrigger = isSoftTrigger
        )

        // 6. Estimate measurement quality (penalize loose-strap high-frequency ringing)
        val quality = estimateMeasurementQuality(impactTs, peakAccelMagMs2)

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
            classificationScore = classificationScore,
            measurementQuality = quality,
            wasSensorClipped = wasClipped,
            shotCategory = shotCategory
        )
        onShotDetected?.invoke(event)
        return event
    }

    /**
     * Integrates 3D wrist translational velocity `(vx, vy, vz)` across `[windowStartNs, windowEndNs]`
     * into pre-allocated [wristVelTs]/[wristVelX]/[wristVelY]/[wristVelZ] arrays.
     * Uses per-sample time-matched gravity subtraction when `TYPE_LINEAR_ACCELERATION` is absent.
     * Returns the number of velocity samples populated.
     */
    private fun computeWristVelocitySeries(windowStartNs: Long, windowEndNs: Long): Int {
        val useLinear = linearAccelBuffer.size >= 2 &&
            linearAccelBuffer.latestTimestampNs() >= windowStartNs

        val buf = if (useLinear) linearAccelBuffer else accelBuffer
        val subtractGravity = !useLinear && hasGravity
        val count = buf.size
        if (count < 2) return 0

        var vx = 0f
        var vy = 0f
        var vz = 0f
        var prevTs = Long.MIN_VALUE
        var prevAx = 0f
        var prevAy = 0f
        var prevAz = 0f
        var outCount = 0
        val maxV = config.maxWristSpeedMs

        for (i in 0 until count) {
            val ts = buf.timestampAt(i)
            if (ts < windowStartNs || ts > windowEndNs) continue

            val ax: Float
            val ay: Float
            val az: Float
            if (subtractGravity) {
                lookupGravityAt(ts, scratchGravity)
                ax = buf.xAt(i) - scratchGravity[0]
                ay = buf.yAt(i) - scratchGravity[1]
                az = buf.zAt(i) - scratchGravity[2]
            } else {
                ax = buf.xAt(i)
                ay = buf.yAt(i)
                az = buf.zAt(i)
            }

            if (prevTs != Long.MIN_VALUE) {
                val dtSec = (ts - prevTs) * 1e-9f
                if (dtSec > 0f && dtSec < 0.05f) {
                    vx += 0.5f * (prevAx + ax) * dtSec
                    vy += 0.5f * (prevAy + ay) * dtSec
                    vz += 0.5f * (prevAz + az) * dtSec

                    // Clamp translational speed magnitude while preserving 3D direction
                    val speed = sqrt(vx * vx + vy * vy + vz * vz)
                    if (speed > maxV && speed > 1e-6f) {
                        val scale = maxV / speed
                        vx *= scale
                        vy *= scale
                        vz *= scale
                    }
                }
            }

            if (outCount < wristVelTs.size) {
                wristVelTs[outCount] = ts
                wristVelX[outCount] = vx
                wristVelY[outCount] = vy
                wristVelZ[outCount] = vz
                outCount++
            }

            prevTs = ts
            prevAx = ax
            prevAy = ay
            prevAz = az
        }

        return outCount
    }

    /** Zero-allocation linear interpolation of canonical gravity at [targetTsNs]. */
    private fun lookupGravityAt(targetTsNs: Long, out: FloatArray) {
        val count = gravityBuffer.size
        if (count == 0) {
            out[0] = gravityX
            out[1] = gravityY
            out[2] = gravityZ
            return
        }
        if (count == 1 || targetTsNs <= gravityBuffer.timestampAt(0)) {
            out[0] = gravityBuffer.xAt(0)
            out[1] = gravityBuffer.yAt(0)
            out[2] = gravityBuffer.zAt(0)
            return
        }
        val lastIdx = count - 1
        if (targetTsNs >= gravityBuffer.timestampAt(lastIdx)) {
            out[0] = gravityBuffer.xAt(lastIdx)
            out[1] = gravityBuffer.yAt(lastIdx)
            out[2] = gravityBuffer.zAt(lastIdx)
            return
        }
        for (i in 1 until count) {
            val t1 = gravityBuffer.timestampAt(i)
            if (t1 >= targetTsNs) {
                val t0 = gravityBuffer.timestampAt(i - 1)
                val span = (t1 - t0).toFloat()
                val alpha = if (span > 0f) ((targetTsNs - t0) / span).coerceIn(0f, 1f) else 0f
                out[0] = gravityBuffer.xAt(i - 1) + alpha * (gravityBuffer.xAt(i) - gravityBuffer.xAt(i - 1))
                out[1] = gravityBuffer.yAt(i - 1) + alpha * (gravityBuffer.yAt(i) - gravityBuffer.yAt(i - 1))
                out[2] = gravityBuffer.zAt(i - 1) + alpha * (gravityBuffer.zAt(i) - gravityBuffer.zAt(i - 1))
                return
            }
        }
        out[0] = gravityX
        out[1] = gravityY
        out[2] = gravityZ
    }

    /** Zero-allocation linear interpolation of integrated 3D wrist velocity at [targetTsNs]. */
    private fun lookupWristVelocityAt(targetTsNs: Long, sampleCount: Int, out: FloatArray) {
        if (sampleCount <= 0) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return
        }
        if (sampleCount == 1 || targetTsNs <= wristVelTs[0]) {
            out[0] = wristVelX[0]; out[1] = wristVelY[0]; out[2] = wristVelZ[0]
            return
        }
        val lastIdx = sampleCount - 1
        if (targetTsNs >= wristVelTs[lastIdx]) {
            out[0] = wristVelX[lastIdx]; out[1] = wristVelY[lastIdx]; out[2] = wristVelZ[lastIdx]
            return
        }
        for (i in 1 until sampleCount) {
            val t1 = wristVelTs[i]
            if (t1 >= targetTsNs) {
                val t0 = wristVelTs[i - 1]
                val span = (t1 - t0).toFloat()
                val alpha = if (span > 0f) ((targetTsNs - t0) / span).coerceIn(0f, 1f) else 0f
                out[0] = wristVelX[i - 1] + alpha * (wristVelX[i] - wristVelX[i - 1])
                out[1] = wristVelY[i - 1] + alpha * (wristVelY[i] - wristVelY[i - 1])
                out[2] = wristVelZ[i - 1] + alpha * (wristVelZ[i] - wristVelZ[i - 1])
                return
            }
        }
        out[0] = wristVelX[lastIdx]; out[1] = wristVelY[lastIdx]; out[2] = wristVelZ[lastIdx]
    }

    /**
     * Estimates signal quality in [0.0, 1.0] by measuring high-frequency acceleration
     * sign reversals (strap ringing / watch bounce) around impact.
     */
    private fun estimateMeasurementQuality(impactTs: Long, peakAccelMag: Float): Float {
        val count = accelBuffer.size
        if (count < 6 || peakAccelMag <= 1f) return 0.85f

        val winStart = impactTs - 20_000_000L
        val winEnd = impactTs + config.peakCaptureWindowNs
        var prevMag = -1f
        var prevDiff = 0f
        var reversals = 0
        var highAmpReversals = 0
        var samples = 0
        val ringAmpThreshold = peakAccelMag * 0.12f

        for (i in 0 until count) {
            val ts = accelBuffer.timestampAt(i)
            if (ts < winStart || ts > winEnd) continue
            val ax = accelBuffer.xAt(i)
            val ay = accelBuffer.yAt(i)
            val az = accelBuffer.zAt(i)
            val mag = sqrt(ax * ax + ay * ay + az * az)
            if (prevMag >= 0f) {
                val diff = mag - prevMag
                if (prevDiff != 0f && ((diff > 0f && prevDiff < 0f) || (diff < 0f && prevDiff > 0f))) {
                    reversals++
                    if (abs(diff) >= ringAmpThreshold && abs(prevDiff) >= ringAmpThreshold) {
                        highAmpReversals++
                    }
                }
                prevDiff = diff
            }
            prevMag = mag
            samples++
        }

        if (samples < 4) return 0.9f
        // A clean single impact peak has 1 reversal (rise -> fall).
        // Loose-strap watch bounce creates multiple large alternating reversals.
        val excessHighAmp = (highAmpReversals - 1).coerceAtLeast(0)
        val excessTotal = (reversals - 2).coerceAtLeast(0)
        val penalty = excessHighAmp * 0.22f + excessTotal * 0.05f
        return (1.0f - penalty).coerceIn(0.2f, 1.0f)
    }

    /**
     * Classifies tactical stroke category (SMASH, CLEAR, DROP, DRIVE, LIFT, NET)
     * from impact plane, swing speed, and post-impact arm elevation change (`deltaGravityX`).
     *
     * Positive `deltaGravityX` indicates arm plunging downward through follow-through (Smash),
     * while neutral/negative `deltaGravityX` at high speed indicates high-arc follow-through (Clear).
     */
    private fun classifyShotCategory(
        shotHeight: ShotHeight,
        swingSpeedKmh: Float,
        deltaGravityX: Float,
        isSoftTrigger: Boolean
    ): ShotCategory = when (shotHeight) {
        ShotHeight.OVERHEAD -> when {
            isSoftTrigger || swingSpeedKmh < 68f -> ShotCategory.DROP
            deltaGravityX >= 1.2f -> ShotCategory.SMASH
            deltaGravityX <= -0.8f -> ShotCategory.CLEAR
            swingSpeedKmh >= 105f -> ShotCategory.SMASH
            else -> ShotCategory.CLEAR
        }
        ShotHeight.DRIVE -> if (isSoftTrigger || swingSpeedKmh < 45f) ShotCategory.NET else ShotCategory.DRIVE
        ShotHeight.UNDERHAND -> if (isSoftTrigger || swingSpeedKmh < 48f) ShotCategory.NET else ShotCategory.LIFT
    }

    companion object {
        /** Power-of-two capacity: 256 samples @ 200 Hz = 1.28 s (> 750 ms hardware FIFO batch window). */
        internal const val BUFFER_CAPACITY = 256

        /** Power-of-two pending impact candidate queue (>= 64 * 15 ms = 960 ms > 750 ms FIFO batch). */
        private const val MAX_PENDING_IMPACTS = 64
        private const val PENDING_MASK = MAX_PENDING_IMPACTS - 1

        /**
         * Maximum wait for companion sensors' un-interleaved FIFO batches to catch up before
         * timing out a pending impact (900 ms > 750 ms Wear OS FIFO latency, < 1.28 s ring retention).
         */
        private const val FIFO_SYNC_TIMEOUT_NS = 900_000_000L
    }
}
