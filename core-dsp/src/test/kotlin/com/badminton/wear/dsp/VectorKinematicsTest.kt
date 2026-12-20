package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class VectorKinematicsTest {

    private val stepNs = 5_000_000L // 200 Hz

    @Test
    fun `rotation vector quaternion derives overhead and underhand planes without gravity sensor`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        // +90 deg rotation around Y -> +X_hw points down -> gravity_x = -9.81 m/s^2 (OVERHEAD)
        val qOverheadY = sin(PI / 4.0).toFloat()
        val qOverheadW = cos(PI / 4.0).toFloat()

        val startTs = 1_000_000_000L
        val impactTs = startTs + 180_000_000L
        var overheadShot: ShotEventData? = null

        for (i in 0 until 60) {
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            detector.onRotationVector(ts, 0f, qOverheadY, 0f, qOverheadW)
            // Feed raw accelerometer WITHOUT TYPE_GRAVITY or TYPE_LINEAR_ACCELERATION
            val impactMs2 = 11f * DetectorConfig.GRAVITY_MS2 * impactEnv
            val ax = -DetectorConfig.GRAVITY_MS2 + 12f * swingEnv + impactMs2 * 0.2f
            val ay = 10f * swingEnv
            val az = -45f * swingEnv - impactMs2 * 0.95f
            detector.onAccelerometer(ts, ax, ay, az)?.let { overheadShot = it }
            detector.onGyroscope(ts, 32f * swingEnv, -12f * swingEnv, 2f * swingEnv)?.let { overheadShot = it }
        }
        detector.flush()?.let { overheadShot = it }

        assertNotNull(overheadShot)
        assertEquals(ShotHeight.OVERHEAD, overheadShot!!.shotHeight)
        assertEquals(ShotType.FOREHAND, overheadShot!!.shotType)
        assertTrue(overheadShot!!.swingSpeedKmh in 70f..170f, "Got ${overheadShot!!.swingSpeedKmh}")

        // -90 deg rotation around Y -> +X_hw points up -> gravity_x = +9.81 m/s^2 (UNDERHAND)
        detector.reset()
        val qUnderY = sin(-PI / 4.0).toFloat()
        val qUnderW = cos(-PI / 4.0).toFloat()
        var underShot: ShotEventData? = null
        val start2 = 5_000_000_000L
        val impact2 = start2 + 180_000_000L

        for (i in 0 until 60) {
            val ts = start2 + i * stepNs
            val dtMs = (ts - impact2) / 1_000_000f
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            detector.onRotationVector(ts, 0f, qUnderY, 0f, qUnderW)
            val impactMs2 = 9f * DetectorConfig.GRAVITY_MS2 * impactEnv
            val ax = DetectorConfig.GRAVITY_MS2 + 8f * swingEnv + impactMs2 * 0.2f
            val ay = 8f * swingEnv
            val az = -35f * swingEnv - impactMs2 * 0.95f
            detector.onAccelerometer(ts, ax, ay, az)?.let { underShot = it }
            detector.onGyroscope(ts, 22f * swingEnv, -8f * swingEnv, 2f * swingEnv)?.let { underShot = it }
        }
        detector.flush()?.let { underShot = it }

        assertNotNull(underShot)
        assertEquals(ShotHeight.UNDERHAND, underShot!!.shotHeight)
    }

    @Test
    fun `3d vector kinematics distinguishes constructive vs opposing wrist velocity`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)

        fun runWithLinearAccelZ(peakLaz: Float): ShotEventData {
            val det = BadmintonShotDetector(norm)
            val startTs = 1_000_000_000L
            val impactTs = startTs + 180_000_000L
            var shot: ShotEventData? = null

            for (i in 0 until 60) {
                val ts = startTs + i * stepNs
                val dtMs = (ts - impactTs) / 1_000_000f
                val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
                val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

                val laz = peakLaz * swingEnv
                val impactMs2 = 10f * DetectorConfig.GRAVITY_MS2 * impactEnv
                det.onGravity(ts, -8.5f, 1.5f, 4.6f)
                det.onLinearAcceleration(ts, 0f, 0f, laz)
                det.onAccelerometer(ts, -8.5f, 1.5f, 4.6f + laz - impactMs2)?.let { shot = it }
                // Forehand pronation (+gx) produces omega x r in -Z direction
                det.onGyroscope(ts, 30f * swingEnv, -10f * swingEnv, 0f)?.let { shot = it }
            }
            det.flush()?.let { shot = it }
            return requireNotNull(shot)
        }

        // Constructive: v_wrist_z < 0 aligns with (omega x r)_z < 0
        val constructive = runWithLinearAccelZ(peakLaz = -60f)
        // Opposing: v_wrist_z > 0 opposes (omega x r)_z < 0
        val opposing = runWithLinearAccelZ(peakLaz = +60f)

        assertTrue(
            constructive.swingSpeedKmh > opposing.swingSpeedKmh + 10f,
            "Constructive 3D alignment (${constructive.swingSpeedKmh} km/h) must exceed opposing (${opposing.swingSpeedKmh} km/h)"
        )
    }

    @Test
    fun `impact height uses time-matched gravity at impact rather than post-follow-through gravity`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        val startTs = 1_000_000_000L
        val impactTs = startTs + 180_000_000L
        var shot: ShotEventData? = null

        for (i in 0 until 60) {
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            // Overhead at impact (gravX = -8.8), then arm drops sharply during follow-through (gravX = +7.5)
            val gravX = if (dtMs <= 2f) -8.8f else +7.5f
            val impactMs2 = 11f * DetectorConfig.GRAVITY_MS2 * impactEnv

            detector.onGravity(ts, gravX, 1.5f, 4.0f)
            detector.onLinearAcceleration(ts, 5f * swingEnv, 5f * swingEnv, -45f * swingEnv)
            detector.onAccelerometer(ts, gravX + 5f * swingEnv, 1.5f, 4.0f - 45f * swingEnv - impactMs2)?.let { shot = it }
            detector.onGyroscope(ts, 32f * swingEnv, -12f * swingEnv, 2f * swingEnv)?.let { shot = it }
        }
        detector.flush()?.let { shot = it }

        assertNotNull(shot)
        assertEquals(ShotHeight.OVERHEAD, shot!!.shotHeight, "Should classify using gravity at impact, not follow-through")
    }
}
