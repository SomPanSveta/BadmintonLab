package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class BadmintonShotDetectorTest {

    private val stepNs = 5_000_000L // 200 Hz

    private data class RawSample(
        val tsNs: Long,
        val ax: Float, val ay: Float, val az: Float,
        val lax: Float, val lay: Float, val laz: Float,
        val gx: Float, val gy: Float, val gz: Float,
        val gravX: Float, val gravY: Float, val gravZ: Float
    )

    /**
     * Synthesizes a realistic 200 Hz IMU waveform in the Canonical Wrist Frame.
     */
    private fun synthesizeCanonicalShot(
        startTsNs: Long = 1_000_000_000L,
        durationMs: Int = 300,
        impactOffsetMs: Int = 180,
        peakAccelG: Float = 11.0f,
        peakLinearAccelMs2: Float = 45.0f,
        peakPronationGyro: Float = 32.0f,   // + for Forehand, - for Backhand
        peakSweepGyro: Float = -14.0f,      // - for Forehand sweep, + for Backhand sweep
        gravityX: Float = -8.6f,            // -8.6 overhead, 0.5 drive, +7.8 underhand
        gravityY: Float = 1.5f,
        gravityZ: Float = 4.4f
    ): List<RawSample> {
        val samples = ArrayList<RawSample>()
        val totalSamples = durationMs / 5
        val impactTs = startTsNs + impactOffsetMs * 1_000_000L

        for (i in 0 until totalSamples) {
            val ts = startTsNs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f

            // Pre-impact swing acceleration ramp (Gaussian centered slightly before impact)
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
            // Sharp impact spike
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            val lax = 0.2f * peakLinearAccelMs2 * swingEnv
            val lay = 0.3f * peakLinearAccelMs2 * swingEnv
            val laz = -peakLinearAccelMs2 * swingEnv

            val impactAccelMs2 = peakAccelG * DetectorConfig.GRAVITY_MS2 * impactEnv
            val ax = gravityX + lax + impactAccelMs2 * 0.25f
            val ay = gravityY + lay + impactAccelMs2 * 0.25f
            val az = gravityZ + laz - impactAccelMs2 * 0.935f

            val gx = peakPronationGyro * swingEnv
            val gy = peakSweepGyro * swingEnv
            val gz = 3.0f * swingEnv

            samples.add(RawSample(ts, ax, ay, az, lax, lay, laz, gx, gy, gz, gravityX, gravityY, gravityZ))
        }
        return samples
    }

    private fun feedSamples(
        detector: BadmintonShotDetector,
        samples: List<RawSample>,
        rawTransform: (RawSample) -> RawSample = { it }
    ): List<ShotEventData> {
        val detected = mutableListOf<ShotEventData>()
        for (sample in samples) {
            val r = rawTransform(sample)
            detector.onGravity(r.tsNs, r.gravX, r.gravY, r.gravZ)
            detector.onLinearAcceleration(r.tsNs, r.lax, r.lay, r.laz)
            detector.onAccelerometer(r.tsNs, r.ax, r.ay, r.az)?.let { detected.add(it) }
            detector.onGyroscope(r.tsNs, r.gx, r.gy, r.gz)?.let { detected.add(it) }
        }
        detector.flush()?.let { detected.add(it) }
        return detected
    }

    @Test
    fun `detects right hand forehand overhead smash with realistic swing speed`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT),
            config = DetectorConfig(sweetSpotRadiusMeters = 0.58f)
        )

        val waveform = synthesizeCanonicalShot(
            peakAccelG = 12.5f,
            peakLinearAccelMs2 = 55.0f,
            peakPronationGyro = 35.0f, // strong pronation (+omega_x)
            peakSweepGyro = -14.0f,    // forward forehand sweep (-omega_y)
            gravityX = -8.6f           // arm raised overhead
        )

        val shots = feedSamples(detector, waveform)
        assertEquals(1, shots.size, "Expected exactly 1 forehand overhead smash")

        val smash = shots.first()
        assertEquals(ShotType.FOREHAND, smash.shotType)
        assertEquals(ShotHeight.OVERHEAD, smash.shotHeight)
        assertEquals("FH OVERHEAD", smash.shortLabel())
        assertTrue(smash.swingSpeedKmh in 80f..180f, "Expected realistic smash swing speed, got ${smash.swingSpeedKmh}")
        assertEquals(smash.swingSpeedKmh * 1.65f, smash.estimatedShuttleSpeedKmh, 0.05f)
        assertTrue(smash.classificationScore > 0f)
    }

    @Test
    fun `detects right hand backhand drive`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        val waveform = synthesizeCanonicalShot(
            peakAccelG = 8.5f,
            peakLinearAccelMs2 = 38.0f,
            peakPronationGyro = -26.0f, // strong forearm supination (-omega_x)
            peakSweepGyro = 12.0f,      // backhand horizontal sweep (+omega_y)
            gravityX = 0.8f,            // horizontal forearm (mid-court drive)
            gravityY = 9.2f,
            gravityZ = 3.2f
        )

        val shots = feedSamples(detector, waveform)
        assertEquals(1, shots.size, "Expected exactly 1 backhand drive")

        val drive = shots.first()
        assertEquals(ShotType.BACKHAND, drive.shotType)
        assertEquals(ShotHeight.DRIVE, drive.shotHeight)
        assertEquals("BH DRIVE", drive.shortLabel())
        assertTrue(drive.classificationScore < 0f)
        assertTrue(drive.swingSpeedKmh in 50f..140f, "Expected realistic drive speed, got ${drive.swingSpeedKmh}")
    }

    @Test
    fun `left hand forehand smash is mirror equivalent to right hand forehand smash`() {
        val canonicalWaveform = synthesizeCanonicalShot(
            peakAccelG = 11.5f,
            peakLinearAccelMs2 = 50.0f,
            peakPronationGyro = 33.0f,
            peakSweepGyro = -13.0f,
            gravityX = -8.4f,
            gravityY = 2.0f,
            gravityZ = 4.6f
        )

        // 1. Right-hand reference (CROWN_RIGHT = identity)
        val rightDetector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )
        val rightShot = feedSamples(rightDetector, canonicalWaveform).singleOrNull()
        assertNotNull(rightShot)

        // 2. Left-hand CROWN_LEFT: inverse of lin=(+x,-y,+z), gyro=(-gx,+gy,-gz)
        val leftCrownLeftDetector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.LEFT, CrownOrientation.CROWN_LEFT)
        )
        val leftCrownLeftShot = feedSamples(leftCrownLeftDetector, canonicalWaveform) { s ->
            s.copy(
                ay = -s.ay, lay = -s.lay, gravY = -s.gravY,
                gx = -s.gx, gz = -s.gz
            )
        }.singleOrNull()
        assertNotNull(leftCrownLeftShot)

        // 3. Left-hand CROWN_RIGHT: inverse of lin=(-x,+y,+z), gyro=(+gx,-gy,-gz)
        val leftCrownRightDetector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.LEFT, CrownOrientation.CROWN_RIGHT)
        )
        val leftCrownRightShot = feedSamples(leftCrownRightDetector, canonicalWaveform) { s ->
            s.copy(
                ax = -s.ax, lax = -s.lax, gravX = -s.gravX,
                gy = -s.gy, gz = -s.gz
            )
        }.singleOrNull()
        assertNotNull(leftCrownRightShot)

        // Assert exact mirror equivalence across both left-hand crown orientations
        for (lh in listOf(leftCrownLeftShot!!, leftCrownRightShot!!)) {
            assertEquals(rightShot!!.shotType, lh.shotType)
            assertEquals(rightShot.shotHeight, lh.shotHeight)
            assertEquals(rightShot.swingSpeedKmh, lh.swingSpeedKmh, 0.01f)
            assertEquals(rightShot.peakAngularVelocityRadPerSec, lh.peakAngularVelocityRadPerSec, 0.01f)
            assertEquals(rightShot.classificationScore, lh.classificationScore, 0.001f)
        }
    }

    @Test
    fun `enforces refractory cooldown against follow through while counting separate rally shots`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        val shot1 = synthesizeCanonicalShot(startTsNs = 1_000_000_000L, durationMs = 260, impactOffsetMs = 150)
        // Secondary follow-through spike only 120 ms after shot1 impact -> must be ignored
        val followThrough = synthesizeCanonicalShot(startTsNs = 1_120_000_000L, durationMs = 200, impactOffsetMs = 150)
            .filter { it.tsNs > shot1.last().tsNs }
        // Legitimate second rally shot 550 ms after shot1 impact -> must be detected
        val shot2 = synthesizeCanonicalShot(
            startTsNs = 1_550_000_000L,
            durationMs = 280,
            impactOffsetMs = 150,
            peakPronationGyro = -25.0f,
            peakSweepGyro = 10.0f,
            gravityX = 0.5f
        )

        val detected = feedSamples(detector, shot1 + followThrough + shot2)
        assertEquals(2, detected.size, "Expected 2 shots (follow-through ignored, second rally shot counted)")
        assertEquals(ShotType.FOREHAND, detected[0].shotType)
        assertEquals(ShotType.BACKHAND, detected[1].shotType)
    }

    @Test
    fun `rejects false positives from walking, clapping, and picking up shuttlecock`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        // 1. Walking / jogging: 2 seconds of rhythmic 2.2 G steps & gentle arm swing (~2.5 rad/s)
        val walking = (0 until 400).map { i ->
            val ts = 1_000_000_000L + i * stepNs
            val tSec = i * 0.005f
            val stepWave = sin(2.0 * PI * 2.0 * tSec).toFloat()
            RawSample(
                tsNs = ts,
                ax = 7.5f + 12.0f * stepWave, ay = 2.0f, az = 5.0f,
                lax = 12.0f * stepWave, lay = 1.0f, laz = 1.0f,
                gx = 1.5f * stepWave, gy = 2.0f * stepWave, gz = 0.5f,
                gravX = 7.5f, gravY = 2.0f, gravZ = 5.0f
            )
        }
        assertEquals(0, feedSamples(detector, walking).size, "Walking must not trigger shots")

        // 2. Clapping / accidental desk knock: sharp 8.5 G accel impulse but near-zero pre-swing rotation
        detector.reset()
        val clapping = (0 until 80).map { i ->
            val ts = 5_000_000_000L + i * stepNs
            val isSpike = i in 40..42
            val impulse = if (isSpike) 85.0f else 0f
            RawSample(
                tsNs = ts,
                ax = 1.0f, ay = 2.0f + impulse, az = 9.5f,
                lax = 0f, lay = impulse, laz = 0f,
                gx = if (isSpike) 3.0f else 0.4f,
                gy = if (isSpike) 2.5f else 0.3f,
                gz = 0.2f,
                gravX = 1.0f, gravY = 2.0f, gravZ = 9.5f
            )
        }
        assertEquals(0, feedSamples(detector, clapping).size, "Clapping must not trigger shots")

        // 3. Picking up a shuttlecock: arm points down (g_x = +9.2), slow bend, low accel
        detector.reset()
        val pickup = (0 until 120).map { i ->
            val ts = 8_000_000_000L + i * stepNs
            val tSec = i * 0.005f
            val dip = sin(PI * tSec / 0.6).toFloat()
            RawSample(
                tsNs = ts,
                ax = 9.2f + 6.0f * dip, ay = 1.5f, az = 2.5f,
                lax = 6.0f * dip, lay = 1.0f * dip, laz = 1.0f * dip,
                gx = 2.2f * dip, gy = 1.8f * dip, gz = 0.6f * dip,
                gravX = 9.2f, gravY = 1.5f, gravZ = 2.5f
            )
        }
        assertEquals(0, feedSamples(detector, pickup).size, "Picking up shuttlecock must not trigger shots")
    }
}
