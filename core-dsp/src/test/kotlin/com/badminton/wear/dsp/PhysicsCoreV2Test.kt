package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

class PhysicsCoreV2Test {

    private val stepNs = 5_000_000L // 200 Hz

    @Test
    fun `zero-phase Butterworth filter suppresses 80 Hz strap ringing while preserving peak phase`() {
        val n = 60
        val clean = FloatArray(n)
        val noisy = FloatArray(n)
        val truePeakIdx = 30

        for (i in 0 until n) {
            val dtMs = (i - truePeakIdx) * 5f
            val biomech = 50f * exp(-(dtMs * dtMs) / (2f * 22f * 22f))
            // 80 Hz loose-strap oscillation (+/- 18 m/s^2)
            val strapNoise = 18f * sin(2.0 * PI * 80.0 * (i * 0.005)).toFloat()
            clean[i] = biomech
            noisy[i] = biomech + strapNoise
        }

        ZeroPhaseFilter.lowPassInPlace(noisy, n, cutoffHz = 38.0f, sampleRateHz = 200.0f)

        // Verify zero phase shift: peak index remains at 30
        val filteredPeakIdx = noisy.indices.maxByOrNull { noisy[it] } ?: -1
        assertEquals(truePeakIdx, filteredPeakIdx, "Zero-phase filtfilt must not shift peak index")

        // Verify high-frequency noise RMS in tail [0..12] is suppressed by > 85%
        var tailMaxAbs = 0f
        for (i in 2..10) {
            if (abs(noisy[i] - clean[i]) > tailMaxAbs) tailMaxAbs = abs(noisy[i] - clean[i])
        }
        assertTrue(tailMaxAbs < 2.5f, "Expected 80 Hz strap noise < 2.5 m/s^2 after filtfilt, got $tailMaxAbs")
    }

    @Test
    fun `gyro bias estimator rejects rotating pendulum swing even when accel magnitude stays 1 G`() {
        val estimator = GyroBiasEstimator()
        // Smooth pendulum motion: ||a|| is constantly 9.80665 m/s^2 and ||omega|| = 0.25 rad/s,
        // which fooled magnitude-only stillness gates, while gravity direction rotates in (X, Z).
        for (i in 0 until 80) {
            val angle = i * 0.025 // 0.25 rad/s * 5ms * 20 -> noticeable directional rotation over 80 ms
            val ax = (DetectorConfig.GRAVITY_MS2 * sin(angle)).toFloat()
            val az = (DetectorConfig.GRAVITY_MS2 * cos(angle)).toFloat()
            estimator.onAccelerometer(ax, 0f, az)
            estimator.onGyroscope(0f, 0.25f, 0f)
        }

        assertFalse(estimator.isCalibrated, "Rotating arm with ||a|| = 1G must not trigger static bias calibration")
        assertEquals(0f, estimator.biasY, 1e-5f)
    }

    @Test
    fun `watch roll invariance keeps FH-BH classification score stable under plus-minus 28 deg strap twist`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)

        fun runDriveWithStrapRoll(rollDeg: Float): ShotEventData {
            val rad = (rollDeg * PI / 180.0).toFloat()
            val c = cos(rad)
            val s = sin(rad)
            val det = BadmintonShotDetector(norm)
            val startTs = 1_000_000_000L
            val impactTs = startTs + 180_000_000L
            var shot: ShotEventData? = null

            for (i in 0 until 60) {
                val ts = startTs + i * stepNs
                val dtMs = (ts - impactTs) / 1_000_000f
                val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
                val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

                // Unrolled horizontal drive frame: grav = (0.4, 9.5, 2.4), pure sweep gy0 = -16, pronation gx0 = +8
                val gravY0 = 9.5f; val gravZ0 = 2.4f
                val gy0 = -16f * swingEnv; val gz0 = 1.5f * swingEnv

                // Rotate watch around forearm X_c by rollDeg
                val gravY = gravY0 * c - gravZ0 * s
                val gravZ = gravY0 * s + gravZ0 * c
                val gy = gy0 * c - gz0 * s
                val gz = gy0 * s + gz0 * c

                val impactMs2 = 9.5f * DetectorConfig.GRAVITY_MS2 * impactEnv
                val laz0 = -35f * swingEnv - impactMs2
                val ay = gravY - laz0 * s
                val az = gravZ + laz0 * c

                det.onGravity(ts, 0.4f, gravY, gravZ)
                det.onAccelerometer(ts, 0.4f, ay, az)?.let { shot = it }
                det.onGyroscope(ts, 8f * swingEnv, gy, gz)?.let { shot = it }
            }
            det.flush()?.let { shot = it }
            return requireNotNull(shot)
        }

        val neutral = runDriveWithStrapRoll(0f)
        val rolledPlus = runDriveWithStrapRoll(+28f)
        val rolledMinus = runDriveWithStrapRoll(-28f)

        assertEquals(ShotType.FOREHAND, neutral.shotType)
        assertEquals(neutral.classificationScore, rolledPlus.classificationScore, 0.005f)
        assertEquals(neutral.classificationScore, rolledMinus.classificationScore, 0.005f)
    }

    @Test
    fun `dynamic swing onset prevents fast backswing from cancelling forward wrist velocity`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val det = BadmintonShotDetector(norm)
        val startTs = 1_000_000_000L
        val impactTs = startTs + 180_000_000L
        var shotWithBackswing: ShotEventData? = null

        // Strong negative backswing at [-110 ms..-62 ms] followed by forward smash at [-58 ms..0 ms]
        for (i in 0 until 60) {
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val backEnv = exp(-((dtMs + 85f) * (dtMs + 85f)) / (2f * 16f * 16f))
            val fwdEnv = exp(-((dtMs + 22f) * (dtMs + 22f)) / (2f * 20f * 20f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 7f * 7f))

            // Opposite acceleration during backswing (+95 m/s^2) vs forward swing (-65 m/s^2)
            val laz = +95f * backEnv - 65f * fwdEnv
            val gx = -24f * backEnv + 34f * fwdEnv
            val gy = +10f * backEnv - 13f * fwdEnv
            val impactMs2 = 11f * DetectorConfig.GRAVITY_MS2 * impactEnv

            det.onGravity(ts, -8.5f, 1.5f, 4.5f)
            det.onLinearAcceleration(ts, 0f, 0f, laz)
            det.onAccelerometer(ts, -8.5f, 1.5f, 4.5f + laz - impactMs2)?.let { shotWithBackswing = it }
            det.onGyroscope(ts, gx, gy, 0f)?.let { shotWithBackswing = it }
        }
        det.flush()?.let { shotWithBackswing = it }

        assertNotNull(shotWithBackswing)
        // Compare against a naive fixed -115 ms pre-impact window with no reversal detection:
        // dynamic onset starts right after the backswing reversal (~-55 ms), preserving forward wrist speed!
        assertTrue(
            shotWithBackswing!!.wristSpeedMs > 1.35f,
            "Dynamic swing onset should preserve forward wrist speed, got ${shotWithBackswing!!.wristSpeedMs} m/s"
        )
    }

    @Test
    fun `collision restitution model scales shuttle speed by stroke category and speed-dependent string tension`() {
        val baseCfg = DetectorConfig(shuttleType = ShuttleType.FEATHER, stringTensionLbs = 24f)

        val smashShuttle = baseCfg.computeShuttleSpeedKmh(120f, ShotCategory.SMASH)
        val driveShuttle = baseCfg.computeShuttleSpeedKmh(120f, ShotCategory.DRIVE)
        val dropShuttle = baseCfg.computeShuttleSpeedKmh(120f, ShotCategory.DROP)
        val netShuttle = baseCfg.computeShuttleSpeedKmh(120f, ShotCategory.NET)

        assertEquals(120f * 1.65f, smashShuttle, 0.01f)
        assertTrue(smashShuttle > driveShuttle)
        assertTrue(driveShuttle > dropShuttle)
        assertTrue(dropShuttle > netShuttle)

        val lowTension = DetectorConfig(stringTensionLbs = 20f)
        val highTension = DetectorConfig(stringTensionLbs = 29f)

        // At slow/medium swing (65 km/h), lower tension gives stronger trampoline repulsion
        assertTrue(
            lowTension.computeShuttleSpeedKmh(65f, ShotCategory.LIFT) >
                highTension.computeShuttleSpeedKmh(65f, ShotCategory.LIFT)
        )
        // At high smash speed (135 km/h), higher tension transfers energy more efficiently
        assertTrue(
            highTension.computeShuttleSpeedKmh(135f, ShotCategory.SMASH) >
                lowTension.computeShuttleSpeedKmh(135f, ShotCategory.SMASH)
        )
    }

    @Test
    fun `time-varying parabolic clipping arch preserves phase offset between staggered clipped axes`() {
        val rail = 34.9f
        val buf = ImuRingBuffer(64)
        // Axis X peaks at i=16 (-20 ms), Axis Y peaks at i=22 (+10 ms) — 30 ms apart!
        for (i in 0 until 40) {
            val dtX = (i - 16) * 5f
            val dtY = (i - 22) * 5f
            val trueX = (44f - 0.05f * dtX * dtX).coerceAtLeast(0f)
            val trueY = -(43f - 0.05f * dtY * dtY).coerceAtLeast(0f)
            buf.push(i * stepNs, trueX.coerceIn(-rail, rail), trueY.coerceIn(-rail, rail), 0f)
        }

        val profX = FloatArray(4); val centerX = LongArray(1)
        val profY = FloatArray(4); val centerY = LongArray(1)
        val peakX = PeakReconstructor.reconstructClippedAxisPeak(buf, 0, 0, 39, rail, outProfile = profX, outCenterTsNs = centerX)
        val peakY = PeakReconstructor.reconstructClippedAxisPeak(buf, 1, 0, 39, rail, outProfile = profY, outCenterTsNs = centerY)

        assertTrue(peakX > 40f && abs(peakY) > 39f)
        val simultaneousNaive = sqrt(peakX * peakX + peakY * peakY)

        var maxArchCombined = 0f
        for (i in 0 until 40) {
            val ts = buf.timestampAt(i)
            val gx = if (abs(buf.xAt(i)) >= rail * 0.98f) PeakReconstructor.evaluateClippedArch(ts, centerX[0], profX) else buf.xAt(i)
            val gy = if (abs(buf.yAt(i)) >= rail * 0.98f) PeakReconstructor.evaluateClippedArch(ts, centerY[0], profY) else buf.yAt(i)
            val mag = sqrt(gx * gx + gy * gy)
            if (mag > maxArchCombined) maxArchCombined = mag
        }

        assertTrue(
            maxArchCombined < simultaneousNaive - 3.0f,
            "Time-varying arch ($maxArchCombined) must avoid artificial simultaneous peak sum ($simultaneousNaive)"
        )
    }
}
