package com.badminton.wear.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Deterministic, zero-allocation-on-hot-path badminton shot detection and rigid-body physics engine
 * (Physics Core v2).
 *
 * Key physical & mathematical models:
 * 1. **Rotating-Frame Transport Kinematics (`dv_B/dt = a_lin,B - omega_B x v_B`)**: Integrates 3D wrist
 *    velocity using exact Rodrigues rotation at each time step so centripetal acceleration (`omega^2 * R`)
 *    rotates the velocity vector instead of artificially inflating linear wrist speed.
 * 2. **Dynamic Swing-Onset Detection**: Searches backward for the true backswing-to-forward reversal
 *    (`v_wrist ≈ 0`) rather than integrating blindly from a fixed `-90 ms` offset.
 * 3. **Zero-Phase (`filtfilt`) Butterworth Acceleration Smoothing**: Suppresses 60-95 Hz watch-strap
 *    vibration prior to velocity integration without introducing phase lag.
 * 4. **Plane-Adaptive Lever Arm & Shaft/Wrist Elastic Whip**: Models realistic impact un-cocking angle
 *    (`~42 deg` overhead, `~50 deg` drive) plus bounded angular-acceleration (`||d(omega)/dt||`) whip gain.
 * 5. **Watch-Roll-Invariant Forehand/Backhand Projection**: Projects transverse wrist rotation onto the
 *    world-gravity transverse plane so +/-30 deg watch rotation around the forearm does not skew FH/BH.
 * 6. **3D World-Trajectory Elevation Angle (`arcsin(v_head . g_hat / ||v_head||)`)**: Combines racket-head
 *    world vertical velocity component with forearm pitch rate to separate SMASH, CLEAR, and DROP.
 * 7. **Time-Varying Parabolic Rail-Clipping Arch**: Evaluates per-axis parabolic arches across clipped
 *    plateaus so staggered multi-axis saturation peaks keep their true phase offset.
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

    // Pre-allocated scratch buffers for zero-allocation 3D wrist velocity integration & filtering
    private val linWindowTs = LongArray(BUFFER_CAPACITY)
    private val linWindowAx = FloatArray(BUFFER_CAPACITY)
    private val linWindowAy = FloatArray(BUFFER_CAPACITY)
    private val linWindowAz = FloatArray(BUFFER_CAPACITY)

    private val wristVelTs = LongArray(BUFFER_CAPACITY)
    private val wristVelX = FloatArray(BUFFER_CAPACITY)
    private val wristVelY = FloatArray(BUFFER_CAPACITY)
    private val wristVelZ = FloatArray(BUFFER_CAPACITY)
    private val headSpeedSeries = FloatArray(BUFFER_CAPACITY)

    private val scratchGravity = FloatArray(3)
    private val scratchGyro = FloatArray(3)
    private val scratchWristVel = FloatArray(3)
    private val scratchRotOut = FloatArray(3)
    private val scratchPeakHeadDir = FloatArray(3)

    // Pre-allocated clipping arch profiles (x, y, z)
    private val clipProfileX = FloatArray(4)
    private val clipProfileY = FloatArray(4)
    private val clipProfileZ = FloatArray(4)
    private val clipCenterX = LongArray(1)
    private val clipCenterY = LongArray(1)
    private val clipCenterZ = LongArray(1)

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

    // Fixed-size zero-allocation FIFO queue of pending impact candidates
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
     * Forces evaluation of all pending impacts.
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
        rawImpactTs: Long,
        peakAccelMagMs2: Float,
        isSoftTrigger: Boolean
    ): ShotEventData? {
        if ((rawImpactTs - lastConfirmedShotTimestampNs) < config.cooldownNs) {
            return null
        }

        // Refine exact shuttle-contact timestamp via peak high-frequency jerk within [-10 ms, +10 ms]
        val impactTs = refineImpactContactTimestamp(rawImpactTs)
        val peakAccelG = peakAccelMagMs2 / DetectorConfig.GRAVITY_MS2

        val gyroCount = gyroBuffer.size
        if (gyroCount < 2) return null

        // 1. Evaluate peak angular velocity, peak angular acceleration ||d(omega)/dt||,
        //    and sustained pre-impact swing energy.
        val peakWindowStart = impactTs - 60_000_000L
        val peakWindowEnd = impactTs + config.peakCaptureWindowNs
        val preEnergyStart = impactTs - 100_000_000L
        val preEnergyEnd = impactTs - 15_000_000L

        var peakGyroMag = 0f
        var peakGyroIdx = -1
        var peakAlphaRadPerSec2 = 0f
        var preEnergySum = 0f
        var preEnergyCount = 0
        var gyroWinFirstIdx = -1
        var gyroWinLastIdx = -1
        var prevAlphaTs = Long.MIN_VALUE
        var prevAlphaGx = 0f
        var prevAlphaGy = 0f
        var prevAlphaGz = 0f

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
                    peakGyroIdx = i
                }
                if (prevAlphaTs != Long.MIN_VALUE && ts <= impactTs + 5_000_000L) {
                    val dt = (ts - prevAlphaTs) * 1e-9f
                    if (dt in 0.001f..0.04f) {
                        val dgx = gx - prevAlphaGx
                        val dgy = gy - prevAlphaGy
                        val dgz = gz - prevAlphaGz
                        val alpha = sqrt(dgx * dgx + dgy * dgy + dgz * dgz) / dt
                        if (alpha > peakAlphaRadPerSec2) peakAlphaRadPerSec2 = alpha
                    }
                }
                prevAlphaTs = ts
                prevAlphaGx = gx
                prevAlphaGy = gy
                prevAlphaGz = gz
            }
            if (ts in preEnergyStart..preEnergyEnd) {
                preEnergySum += mag
                preEnergyCount++
            }
        }

        // Reconstruct time-varying parabolic arches for any rail-clipped gyroscope axes
        val reconGx = if (gyroWinFirstIdx >= 0) {
            PeakReconstructor.reconstructClippedAxisPeak(
                gyroBuffer, 0, gyroWinFirstIdx, gyroWinLastIdx,
                config.gyroMaxRangeRadPerSec, outProfile = clipProfileX, outCenterTsNs = clipCenterX
            )
        } else {
            clipProfileX[0] = 0f; 0f
        }
        val reconGy = if (gyroWinFirstIdx >= 0) {
            PeakReconstructor.reconstructClippedAxisPeak(
                gyroBuffer, 1, gyroWinFirstIdx, gyroWinLastIdx,
                config.gyroMaxRangeRadPerSec, outProfile = clipProfileY, outCenterTsNs = clipCenterY
            )
        } else {
            clipProfileY[0] = 0f; 0f
        }
        val reconGz = if (gyroWinFirstIdx >= 0) {
            PeakReconstructor.reconstructClippedAxisPeak(
                gyroBuffer, 2, gyroWinFirstIdx, gyroWinLastIdx,
                config.gyroMaxRangeRadPerSec, outProfile = clipProfileZ, outCenterTsNs = clipCenterZ
            )
        } else {
            clipProfileZ[0] = 0f; 0f
        }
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

        val requiredPeakGyro = if (isSoftTrigger) config.softMinPeakGyroRadPerSec else config.minPeakGyroRadPerSec
        val requiredPreSwingGyro = if (isSoftTrigger) config.softMinPreSwingMeanGyroRadPerSec else config.minPreSwingMeanGyroRadPerSec

        if (peakGyroMag < requiredPeakGyro) return null
        val meanPreSwingGyro = if (preEnergyCount > 0) preEnergySum / preEnergyCount else 0f
        if (meanPreSwingGyro < requiredPreSwingGyro) return null

        // 2. Dynamic swing-onset search (backswing transition where v_wrist ≈ 0)
        val swingOnsetNs = findDynamicSwingOnsetNs(impactTs, peakGyroIdx)
        val classStart = impactTs - config.preImpactWindowNs

        // 3. Classify Height / Plane using time-matched canonical gravity_x at impact
        lookupGravityAt(impactTs, scratchGravity)
        val impactGravityX = scratchGravity[0]
        val impactGravityY = scratchGravity[1]
        val impactGravityZ = scratchGravity[2]
        val shotHeight = when {
            impactGravityX < -config.heightGravityThresholdMs2 -> ShotHeight.OVERHEAD
            impactGravityX > config.heightGravityThresholdMs2 -> ShotHeight.UNDERHAND
            else -> ShotHeight.DRIVE
        }

        // 4. Watch-roll-invariant Forehand vs Backhand classification:
        //    Projects transverse angular velocity (gy, gz) onto transverse gravity (grav_y, grav_z)
        //    so +/-30 deg watch strap roll around the forearm does not attenuate horizontal swing!
        var deltaThetaX = 0f
        var deltaThetaSweep = 0f
        var prevTs = Long.MIN_VALUE
        var prevGx = 0f
        var prevSweep = 0f

        for (i in 0 until gyroCount) {
            val ts = gyroBuffer.timestampAt(i)
            if (ts < classStart || ts > impactTs) continue
            val gx = gyroBuffer.xAt(i)
            val gy = gyroBuffer.yAt(i)
            val gz = gyroBuffer.zAt(i)

            lookupGravityAt(ts, scratchGravity)
            val gPerpMag = sqrt(scratchGravity[1] * scratchGravity[1] + scratchGravity[2] * scratchGravity[2])
            // Smoothly blend roll-invariant gravity-projected sweep when transverse gravity is well-defined
            val rollBlend = ((gPerpMag - 3.0f) / 3.5f).coerceIn(0f, 1f)
            val sweepRate = if (rollBlend > 0f && abs(scratchGravity[1]) > 0.5f) {
                val signGy = if (scratchGravity[1] >= 0f) 1f else -1f
                val projected = signGy * (gy * scratchGravity[1] + gz * scratchGravity[2]) / gPerpMag
                (1f - rollBlend) * gy + rollBlend * projected
            } else {
                gy
            }

            if (prevTs != Long.MIN_VALUE) {
                val dtSec = (ts - prevTs) * 1e-9f
                if (dtSec > 0f && dtSec < 0.05f) {
                    deltaThetaX += 0.5f * (prevGx + gx) * dtSec
                    deltaThetaSweep += 0.5f * (prevSweep + sweepRate) * dtSec
                }
            }
            prevTs = ts
            prevGx = gx
            prevSweep = sweepRate
        }

        // +deltaThetaX = pronation (FH), -deltaThetaSweep = forward forehand sweep (FH)
        val classificationScore = 0.70f * deltaThetaX + 0.30f * (-deltaThetaSweep)
        val shotType = if (classificationScore >= 0f) ShotType.FOREHAND else ShotType.BACKHAND

        // 5. Integrate 3D wrist translational velocity in rotating frame (Rodrigues transport)
        //    from dynamic swing onset to peakWindowEnd, after zero-phase Butterworth smoothing.
        val wristSamples = computeWristVelocitySeries(swingOnsetNs, peakWindowEnd)

        // 6. Plane-adaptive biomechanical lever arm r + shaft/wrist elastic whip gain
        val effectiveCockDeg = when (shotHeight) {
            ShotHeight.OVERHEAD -> config.wristCockAngleDeg
            ShotHeight.DRIVE -> (config.wristCockAngleDeg + 8f).coerceAtMost(65f)
            ShotHeight.UNDERHAND -> (config.wristCockAngleDeg + 4f).coerceAtMost(62f)
        }
        val betaRad = (effectiveCockDeg * PI / 180.0).toFloat()
        val rx = -config.sweetSpotRadiusMeters * cos(betaRad)
        val ry = -config.sweetSpotRadiusMeters * sin(betaRad)

        // Bounded elastic whip transfer from peak angular acceleration (graphite shaft flex + wrist snap)
        val whipGain = if (config.maxShaftWhipGain > 0f && peakAlphaRadPerSec2 > 320f) {
            1.0f + config.maxShaftWhipGain * tanh(((peakAlphaRadPerSec2 - 320f) / 850f).toDouble()).toFloat()
        } else {
            1.0f
        }

        var peakHeadSpeedMs = 0f
        var peakHeadSeriesIdx = -1
        var headSeriesCount = 0
        var wristSpeedAtPeakMs = 0f
        val gyroClipThreshold = config.gyroMaxRangeRadPerSec * 0.98f
        scratchPeakHeadDir[0] = 0f; scratchPeakHeadDir[1] = 0f; scratchPeakHeadDir[2] = 0f

        for (i in 0 until gyroCount) {
            val ts = gyroBuffer.timestampAt(i)
            if (ts < peakWindowStart || ts > peakWindowEnd) continue

            var gx = gyroBuffer.xAt(i)
            var gy = gyroBuffer.yAt(i)
            var gz = gyroBuffer.zAt(i)

            // Evaluate time-varying parabolic arch on same-polarity clipped rail samples
            if (reconGx != 0f && gx * reconGx > 0f && abs(gx) >= gyroClipThreshold) {
                gx = PeakReconstructor.evaluateClippedArch(ts, clipCenterX[0], clipProfileX)
            }
            if (reconGy != 0f && gy * reconGy > 0f && abs(gy) >= gyroClipThreshold) {
                gy = PeakReconstructor.evaluateClippedArch(ts, clipCenterY[0], clipProfileY)
            }
            if (reconGz != 0f && gz * reconGz > 0f && abs(gz) >= gyroClipThreshold) {
                gz = PeakReconstructor.evaluateClippedArch(ts, clipCenterZ[0], clipProfileZ)
            }

            val effGyroMag = sqrt(gx * gx + gy * gy + gz * gz)
            if (effGyroMag > peakGyroMag) {
                peakGyroMag = effGyroMag
            }

            // Cross product (omega x r) scaled by elastic whip factor
            val vRotX = (-gz * ry) * whipGain
            val vRotY = (gz * rx) * whipGain
            val vRotZ = (gx * ry - gy * rx) * whipGain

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
                    scratchPeakHeadDir[0] = vHeadX
                    scratchPeakHeadDir[1] = vHeadY
                    scratchPeakHeadDir[2] = vHeadZ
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

        // 7. 3D world-trajectory elevation angle + forearm pitch change for granular ShotCategory
        val gNorm = sqrt(
            impactGravityX * impactGravityX +
                impactGravityY * impactGravityY +
                impactGravityZ * impactGravityZ
        )
        val vNorm = sqrt(
            scratchPeakHeadDir[0] * scratchPeakHeadDir[0] +
                scratchPeakHeadDir[1] * scratchPeakHeadDir[1] +
                scratchPeakHeadDir[2] * scratchPeakHeadDir[2]
        )
        val worldElevationDeg = if (gNorm > 3.0f && vNorm > 0.5f) {
            val sinGamma = (
                (scratchPeakHeadDir[0] * impactGravityX +
                    scratchPeakHeadDir[1] * impactGravityY +
                    scratchPeakHeadDir[2] * impactGravityZ) / (vNorm * gNorm)
                ).coerceIn(-1f, 1f)
            (asin(sinGamma.toDouble()) * 180.0 / PI).toFloat()
        } else {
            0f
        }

        lookupGravityAt(impactTs - 30_000_000L, scratchGravity)
        val preImpactGravityX = scratchGravity[0]
        lookupGravityAt(impactTs + config.peakCaptureWindowNs, scratchGravity)
        val postImpactGravityX = scratchGravity[0]
        val deltaGravityX = postImpactGravityX - preImpactGravityX

        val shotCategory = classifyShotCategory(
            shotHeight = shotHeight,
            swingSpeedKmh = swingSpeedKmh,
            deltaGravityX = deltaGravityX,
            worldElevationDeg = worldElevationDeg,
            isSoftTrigger = isSoftTrigger
        )

        // 8. Category- & speed-dependent collision restitution shuttle speed estimate
        val estimatedShuttleSpeedKmh = config.computeShuttleSpeedKmh(swingSpeedKmh, shotCategory)

        // 9. Signal quality (strap ringing penalty)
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
     * Refines the shuttle-stringbed contact timestamp around [rawImpactTs] (`[-10 ms, +10 ms]`)
     * by locating the sharpest 3D jerk impulse combined with acceleration peak proximity.
     */
    private fun refineImpactContactTimestamp(rawImpactTs: Long): Long {
        val count = accelBuffer.size
        if (count < 3) return rawImpactTs

        val searchStart = rawImpactTs - 10_000_000L
        val searchEnd = rawImpactTs + 10_000_000L
        var bestTs = rawImpactTs
        var bestScore = -1f

        for (i in 1 until count) {
            val ts = accelBuffer.timestampAt(i)
            if (ts < searchStart || ts > searchEnd) continue
            val dt = (ts - accelBuffer.timestampAt(i - 1)) * 1e-9f
            if (dt !in 0.001f..0.03f) continue

            val ax = accelBuffer.xAt(i); val ay = accelBuffer.yAt(i); val az = accelBuffer.zAt(i)
            val dax = ax - accelBuffer.xAt(i - 1)
            val day = ay - accelBuffer.yAt(i - 1)
            val daz = az - accelBuffer.zAt(i - 1)
            val accelMag = sqrt(ax * ax + ay * ay + az * az)
            val jerkMag = sqrt(dax * dax + day * day + daz * daz) / dt
            // Score favors sharp mechanical impact impulse near high total acceleration
            val score = accelMag + 0.012f * jerkMag
            if (score > bestScore) {
                bestScore = score
                bestTs = ts
            }
        }
        return bestTs
    }

    /**
     * Searches backward from [impactTs] (`[-180 ms, -35 ms]`) for the true backswing-to-forward
     * transition (`v_wrist ≈ 0`), identified by zero-crossing against the peak angular velocity
     * direction or a stillness trough (`||omega|| <= 1.8 rad/s`).
     */
    private fun findDynamicSwingOnsetNs(impactTs: Long, peakGyroIdx: Int): Long {
        val fallbackStart = impactTs - config.preImpactWindowNs
        val count = gyroBuffer.size
        if (count < 4 || peakGyroIdx < 0) return fallbackStart

        val pgx = gyroBuffer.xAt(peakGyroIdx)
        val pgy = gyroBuffer.yAt(peakGyroIdx)
        val pgz = gyroBuffer.zAt(peakGyroIdx)
        val pNorm = sqrt(pgx * pgx + pgy * pgy + pgz * pgz)
        if (pNorm < 1e-3f) return fallbackStart

        val ux = pgx / pNorm
        val uy = pgy / pNorm
        val uz = pgz / pNorm

        val latestOnset = impactTs - 35_000_000L
        val earliestOnset = impactTs - 180_000_000L

        for (i in peakGyroIdx downTo 0) {
            val ts = gyroBuffer.timestampAt(i)
            if (ts > latestOnset) continue
            if (ts < earliestOnset) break

            val gx = gyroBuffer.xAt(i)
            val gy = gyroBuffer.yAt(i)
            val gz = gyroBuffer.zAt(i)
            val mag = sqrt(gx * gx + gy * gy + gz * gz)
            val proj = gx * ux + gy * uy + gz * uz

            // Reversal from backswing (proj <= 0) or near-rest transition trough:
            // start at the first forward sample (i + 1) so the negative backswing sample is excluded
            if (proj <= 0f || mag <= 1.6f) {
                val onsetIdx = (i + 1).coerceAtMost(peakGyroIdx)
                return gyroBuffer.timestampAt(onsetIdx)
            }
        }

        return fallbackStart
    }

    /**
     * Integrates 3D wrist translational velocity `(vx, vy, vz)` in the rotating body frame across
     * `[windowStartNs, windowEndNs]` using:
     * 1. Zero-phase (`filtfilt`) Butterworth low-pass smoothing to reject loose-strap oscillation, and
     * 2. Exact Rodrigues rotation (`R(-omega_mid * dt)`) at every time step (`dv_B/dt = a_lin,B - omega_B x v_B`)
     *    so centripetal acceleration rotates the velocity vector instead of inflating its magnitude.
     */
    private fun computeWristVelocitySeries(windowStartNs: Long, windowEndNs: Long): Int {
        val useLinear = linearAccelBuffer.size >= 2 &&
            linearAccelBuffer.latestTimestampNs() >= windowStartNs

        val buf = if (useLinear) linearAccelBuffer else accelBuffer
        val subtractGravity = !useLinear && hasGravity
        val count = buf.size
        if (count < 2) return 0

        var winCount = 0
        for (i in 0 until count) {
            val ts = buf.timestampAt(i)
            if (ts < windowStartNs || ts > windowEndNs) continue
            if (winCount >= BUFFER_CAPACITY) break

            linWindowTs[winCount] = ts
            if (subtractGravity) {
                lookupGravityAt(ts, scratchGravity)
                linWindowAx[winCount] = buf.xAt(i) - scratchGravity[0]
                linWindowAy[winCount] = buf.yAt(i) - scratchGravity[1]
                linWindowAz[winCount] = buf.zAt(i) - scratchGravity[2]
            } else {
                linWindowAx[winCount] = buf.xAt(i)
                linWindowAy[winCount] = buf.yAt(i)
                linWindowAz[winCount] = buf.zAt(i)
            }
            winCount++
        }

        if (winCount < 2) return 0

        // Estimate actual sample rate in window for accurate filter cutoff pre-warping
        val totalSpanSec = (linWindowTs[winCount - 1] - linWindowTs[0]) * 1e-9f
        val estSampleRateHz = if (totalSpanSec > 1e-4f) {
            ((winCount - 1).toFloat() / totalSpanSec).coerceIn(50f, 500f)
        } else {
            200f
        }

        if (config.enableZeroPhaseAccelFilter && winCount >= 4) {
            ZeroPhaseFilter.lowPassInPlace(linWindowAx, winCount, config.accelLowPassCutoffHz, estSampleRateHz)
            ZeroPhaseFilter.lowPassInPlace(linWindowAy, winCount, config.accelLowPassCutoffHz, estSampleRateHz)
            ZeroPhaseFilter.lowPassInPlace(linWindowAz, winCount, config.accelLowPassCutoffHz, estSampleRateHz)
        }

        var vx = 0f
        var vy = 0f
        var vz = 0f
        val maxV = config.maxWristSpeedMs

        wristVelTs[0] = linWindowTs[0]
        wristVelX[0] = 0f
        wristVelY[0] = 0f
        wristVelZ[0] = 0f
        var outCount = 1

        for (k in 1 until winCount) {
            val t0 = linWindowTs[k - 1]
            val t1 = linWindowTs[k]
            val dtSec = (t1 - t0) * 1e-9f
            val ax0 = linWindowAx[k - 1]; val ay0 = linWindowAy[k - 1]; val az0 = linWindowAz[k - 1]
            val ax1 = linWindowAx[k]; val ay1 = linWindowAy[k]; val az1 = linWindowAz[k]

            if (dtSec > 0f && dtSec < 0.05f) {
                val midTs = t0 + (t1 - t0) / 2L
                lookupGyroAt(midTs, scratchGyro)
                val rotDx = -scratchGyro[0] * dtSec
                val rotDy = -scratchGyro[1] * dtSec
                val rotDz = -scratchGyro[2] * dtSec

                // Transport existing body-frame velocity from frame(t0) into frame(t1)
                rotateVectorRodrigues(vx, vy, vz, rotDx, rotDy, rotDz, scratchRotOut)
                val vxRot = scratchRotOut[0]
                val vyRot = scratchRotOut[1]
                val vzRot = scratchRotOut[2]

                // Transport previous acceleration sample into frame(t1) for exact trapezoidal step
                rotateVectorRodrigues(ax0, ay0, az0, rotDx, rotDy, rotDz, scratchRotOut)
                val ax0Rot = scratchRotOut[0]
                val ay0Rot = scratchRotOut[1]
                val az0Rot = scratchRotOut[2]

                vx = vxRot + 0.5f * (ax0Rot + ax1) * dtSec
                vy = vyRot + 0.5f * (ay0Rot + ay1) * dtSec
                vz = vzRot + 0.5f * (az0Rot + az1) * dtSec

                val speed = sqrt(vx * vx + vy * vy + vz * vz)
                if (speed > maxV && speed > 1e-6f) {
                    val scale = maxV / speed
                    vx *= scale
                    vy *= scale
                    vz *= scale
                }
            }

            wristVelTs[outCount] = t1
            wristVelX[outCount] = vx
            wristVelY[outCount] = vy
            wristVelZ[outCount] = vz
            outCount++
        }

        return outCount
    }

    /**
     * Rotates 3D vector `(vx, vy, vz)` by finite rotation vector `(rx, ry, rz)` (radians)
     * using Rodrigues' rotation formula. Preserves Euclidean vector norm exactly. Zero allocation.
     */
    private fun rotateVectorRodrigues(
        vx: Float, vy: Float, vz: Float,
        rx: Float, ry: Float, rz: Float,
        out: FloatArray
    ) {
        val thetaSq = rx * rx + ry * ry + rz * rz
        if (thetaSq < 1e-8f) {
            // First-order small-angle cross product: v + r x v
            out[0] = vx + (ry * vz - rz * vy)
            out[1] = vy + (rz * vx - rx * vz)
            out[2] = vz + (rx * vy - ry * vx)
            return
        }
        val theta = sqrt(thetaSq)
        val invTheta = 1.0f / theta
        val ux = rx * invTheta
        val uy = ry * invTheta
        val uz = rz * invTheta

        val cosT = cos(theta.toDouble()).toFloat()
        val sinT = sin(theta.toDouble()).toFloat()
        val dot = ux * vx + uy * vy + uz * vz
        val oneMinusCos = 1.0f - cosT

        // u x v
        val cx = uy * vz - uz * vy
        val cy = uz * vx - ux * vz
        val cz = ux * vy - uy * vx

        out[0] = vx * cosT + cx * sinT + ux * dot * oneMinusCos
        out[1] = vy * cosT + cy * sinT + uy * dot * oneMinusCos
        out[2] = vz * cosT + cz * sinT + uz * dot * oneMinusCos
    }

    /** Zero-allocation linear interpolation of canonical gyroscope vector at [targetTsNs]. */
    private fun lookupGyroAt(targetTsNs: Long, out: FloatArray) {
        val count = gyroBuffer.size
        if (count == 0) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return
        }
        if (count == 1 || targetTsNs <= gyroBuffer.timestampAt(0)) {
            out[0] = gyroBuffer.xAt(0); out[1] = gyroBuffer.yAt(0); out[2] = gyroBuffer.zAt(0)
            return
        }
        val lastIdx = count - 1
        if (targetTsNs >= gyroBuffer.timestampAt(lastIdx)) {
            out[0] = gyroBuffer.xAt(lastIdx); out[1] = gyroBuffer.yAt(lastIdx); out[2] = gyroBuffer.zAt(lastIdx)
            return
        }
        for (i in 1 until count) {
            val t1 = gyroBuffer.timestampAt(i)
            if (t1 >= targetTsNs) {
                val t0 = gyroBuffer.timestampAt(i - 1)
                val span = (t1 - t0).toFloat()
                val alpha = if (span > 0f) ((targetTsNs - t0) / span).coerceIn(0f, 1f) else 0f
                out[0] = gyroBuffer.xAt(i - 1) + alpha * (gyroBuffer.xAt(i) - gyroBuffer.xAt(i - 1))
                out[1] = gyroBuffer.yAt(i - 1) + alpha * (gyroBuffer.yAt(i) - gyroBuffer.yAt(i - 1))
                out[2] = gyroBuffer.zAt(i - 1) + alpha * (gyroBuffer.zAt(i) - gyroBuffer.zAt(i - 1))
                return
            }
        }
        out[0] = gyroBuffer.xAt(lastIdx); out[1] = gyroBuffer.yAt(lastIdx); out[2] = gyroBuffer.zAt(lastIdx)
    }

    /** Zero-allocation linear interpolation of canonical gravity at [targetTsNs]. */
    private fun lookupGravityAt(targetTsNs: Long, out: FloatArray) {
        val count = gravityBuffer.size
        if (count == 0) {
            out[0] = gravityX; out[1] = gravityY; out[2] = gravityZ
            return
        }
        if (count == 1 || targetTsNs <= gravityBuffer.timestampAt(0)) {
            out[0] = gravityBuffer.xAt(0); out[1] = gravityBuffer.yAt(0); out[2] = gravityBuffer.zAt(0)
            return
        }
        val lastIdx = count - 1
        if (targetTsNs >= gravityBuffer.timestampAt(lastIdx)) {
            out[0] = gravityBuffer.xAt(lastIdx); out[1] = gravityBuffer.yAt(lastIdx); out[2] = gravityBuffer.zAt(lastIdx)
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
        out[0] = gravityX; out[1] = gravityY; out[2] = gravityZ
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
        val excessHighAmp = (highAmpReversals - 1).coerceAtLeast(0)
        val excessTotal = (reversals - 2).coerceAtLeast(0)
        val penalty = excessHighAmp * 0.22f + excessTotal * 0.05f
        return (1.0f - penalty).coerceIn(0.2f, 1.0f)
    }

    /**
     * Classifies tactical stroke category (SMASH, CLEAR, DROP, DRIVE, LIFT, NET)
     * combining impact plane, swing speed, forearm pitch change (`deltaGravityX`),
     * and 3D world-frame racket-head trajectory elevation angle (`worldElevationDeg`).
     */
    private fun classifyShotCategory(
        shotHeight: ShotHeight,
        swingSpeedKmh: Float,
        deltaGravityX: Float,
        worldElevationDeg: Float,
        isSoftTrigger: Boolean
    ): ShotCategory = when (shotHeight) {
        ShotHeight.OVERHEAD -> when {
            isSoftTrigger || swingSpeedKmh < 64f -> ShotCategory.DROP
            deltaGravityX >= 1.1f -> ShotCategory.SMASH
            deltaGravityX <= -0.25f -> ShotCategory.CLEAR
            worldElevationDeg <= -12f && swingSpeedKmh >= 75f -> ShotCategory.SMASH
            worldElevationDeg >= 8f -> ShotCategory.CLEAR
            swingSpeedKmh >= 102f -> ShotCategory.SMASH
            else -> ShotCategory.CLEAR
        }
        ShotHeight.DRIVE -> if (isSoftTrigger || swingSpeedKmh < 45f) ShotCategory.NET else ShotCategory.DRIVE
        ShotHeight.UNDERHAND -> if (isSoftTrigger || swingSpeedKmh < 48f) ShotCategory.NET else ShotCategory.LIFT
    }

    private companion object {
        const val BUFFER_CAPACITY = 256
        const val MAX_PENDING_IMPACTS = 64
        const val PENDING_MASK = MAX_PENDING_IMPACTS - 1
        const val FIFO_SYNC_TIMEOUT_NS = 900_000_000L
    }
}
