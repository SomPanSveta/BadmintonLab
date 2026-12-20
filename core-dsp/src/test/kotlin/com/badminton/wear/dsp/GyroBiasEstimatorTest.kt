package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.exp

class GyroBiasEstimatorTest {

    private val stepNs = 5_000_000L // 200 Hz

    @Test
    fun `converges to static gyro bias during stillness and ignores active swings`() {
        val estimator = GyroBiasEstimator()
        assertFalse(estimator.isCalibrated)

        // Feed 120 stationary samples (~600 ms at 200 Hz) with known gyro bias
        val trueBiasX = 0.14f
        val trueBiasY = -0.09f
        val trueBiasZ = 0.06f
        for (i in 0 until 120) {
            estimator.onAccelerometer(0.1f, -0.05f, DetectorConfig.GRAVITY_MS2)
            estimator.onGyroscope(trueBiasX, trueBiasY, trueBiasZ)
        }

        assertTrue(estimator.isCalibrated, "Estimator should be calibrated after 120 still samples")
        assertEquals(trueBiasX, estimator.biasX, 0.005f)
        assertEquals(trueBiasY, estimator.biasY, 0.005f)
        assertEquals(trueBiasZ, estimator.biasZ, 0.005f)

        // Now feed violent swing samples -> bias must remain untouched
        for (i in 0 until 50) {
            estimator.onAccelerometer(25f, -15f, 60f)
            estimator.onGyroscope(28f, -12f, 4f)
        }
        assertEquals(trueBiasX, estimator.biasX, 0.005f)
        assertEquals(trueBiasY, estimator.biasY, 0.005f)
        assertEquals(trueBiasZ, estimator.biasZ, 0.005f)
    }

    @Test
    fun `detector subtracts calibrated gyro bias before computing shot velocity`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val cleanDetector = BadmintonShotDetector(norm)
        val biasedDetector = BadmintonShotDetector(norm)

        val biasX = 0.20f
        val biasY = -0.15f
        val biasZ = 0.10f

        // 1. Stationary pre-calibration period (500 ms = 100 samples)
        var ts = 1_000_000_000L
        for (i in 0 until 100) {
            cleanDetector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            cleanDetector.onAccelerometer(ts, -8.5f, 1.5f, 4.6f)
            cleanDetector.onGyroscope(ts, 0f, 0f, 0f)

            biasedDetector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            biasedDetector.onAccelerometer(ts, -8.5f, 1.5f, 4.6f)
            biasedDetector.onGyroscope(ts, biasX, biasY, biasZ)
            ts += stepNs
        }
        assertTrue(biasedDetector.isGyroCalibrated)

        // 2. Feed identical overhead smash (with static bias added to biasedDetector's gyro)
        val impactTs = ts + 180_000_000L
        var cleanShot: ShotEventData? = null
        var biasedShot: ShotEventData? = null

        for (i in 0 until 60) {
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            val lax = 10f * swingEnv
            val lay = 15f * swingEnv
            val laz = -50f * swingEnv
            val impactMs2 = 11f * DetectorConfig.GRAVITY_MS2 * impactEnv
            val ax = -8.5f + lax + impactMs2 * 0.25f
            val ay = 1.5f + lay + impactMs2 * 0.25f
            val az = 4.6f + laz - impactMs2 * 0.935f
            val gx = 30f * swingEnv
            val gy = -12f * swingEnv
            val gz = 3f * swingEnv

            cleanDetector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            cleanDetector.onLinearAcceleration(ts, lax, lay, laz)
            cleanDetector.onAccelerometer(ts, ax, ay, az)?.let { cleanShot = it }
            cleanDetector.onGyroscope(ts, gx, gy, gz)?.let { cleanShot = it }

            biasedDetector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            biasedDetector.onLinearAcceleration(ts, lax, lay, laz)
            biasedDetector.onAccelerometer(ts, ax, ay, az)?.let { biasedShot = it }
            biasedDetector.onGyroscope(ts, gx + biasX, gy + biasY, gz + biasZ)?.let { biasedShot = it }

            ts += stepNs
        }
        cleanDetector.flush()?.let { cleanShot = it }
        biasedDetector.flush()?.let { biasedShot = it }

        assertTrue(cleanShot != null && biasedShot != null)
        assertEquals(cleanShot!!.peakAngularVelocityRadPerSec, biasedShot!!.peakAngularVelocityRadPerSec, 0.05f)
        assertEquals(cleanShot!!.swingSpeedKmh, biasedShot!!.swingSpeedKmh, 0.2f)
        assertTrue(cleanShot!!.measurementQuality >= 0.85f)
    }

    @Test
    fun `detects degraded measurement quality under loose strap high frequency ringing`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        val startTs = 2_000_000_000L
        val impactTs = startTs + 180_000_000L
        var shot: ShotEventData? = null

        for (i in 0 until 60) {
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            // Inject severe alternating watch-bounce ringing around impact
            val ringing = if (dtMs in -15f..15f) (if (i % 2 == 0) 35f else -35f) else 0f
            val impactMs2 = 10f * DetectorConfig.GRAVITY_MS2 * impactEnv
            val ax = -8.5f + 10f * swingEnv + impactMs2 * 0.25f
            val ay = 1.5f + 15f * swingEnv + impactMs2 * 0.25f
            val az = 4.6f - 45f * swingEnv - impactMs2 * 0.935f + ringing

            detector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            detector.onLinearAcceleration(ts, 10f * swingEnv, 15f * swingEnv, -45f * swingEnv)
            detector.onAccelerometer(ts, ax, ay, az)?.let { shot = it }
            detector.onGyroscope(ts, 30f * swingEnv, -12f * swingEnv, 3f * swingEnv)?.let { shot = it }
        }
        detector.flush()?.let { shot = it }

        assertTrue(shot != null)
        assertTrue(
            shot!!.measurementQuality < 0.65f,
            "Expected loose-strap ringing to lower measurementQuality, got ${shot!!.measurementQuality}"
        )
    }
}
