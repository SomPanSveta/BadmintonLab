package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoordinateNormalizerTest {

    @Test
    fun `right hand crown right is identity transform`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val lin = FloatArray(3)
        val gyro = FloatArray(3)

        norm.normalizeLinearInto(1.5f, -2.5f, 9.8f, lin)
        norm.normalizeGyroInto(12f, -4f, 3f, gyro)

        assertEquals(1.5f, lin[0])
        assertEquals(-2.5f, lin[1])
        assertEquals(9.8f, lin[2])
        assertEquals(12f, gyro[0])
        assertEquals(-4f, gyro[1])
        assertEquals(3f, gyro[2])
        assertTrue(CoordinateNormalizer.isCrownFacingElbow(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT))
    }

    @Test
    fun `right hand crown left rotates 180 deg around Z for both linear and gyro`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_LEFT)
        assertEquals(-3f, norm.linearX(3f))
        assertEquals(4f, norm.linearY(-4f))
        assertEquals(9.8f, norm.linearZ(9.8f))

        assertEquals(-10f, norm.gyroX(10f))
        assertEquals(5f, norm.gyroY(-5f))
        assertEquals(2f, norm.gyroZ(2f))
        assertFalse(CoordinateNormalizer.isCrownFacingElbow(RacketHand.RIGHT, CrownOrientation.CROWN_LEFT))
    }

    @Test
    fun `left hand crown left mirrors Y for linear and flips axial gyro signs properly`() {
        val norm = CoordinateNormalizer(RacketHand.LEFT, CrownOrientation.CROWN_LEFT)
        // Left-hand pronation produces negative raw gx -> must normalize to positive canonical +gx
        assertEquals(18f, norm.gyroX(-18f))
        // Left-hand forehand horizontal sweep produces negative raw gy -> stays negative canonical -gy
        assertEquals(-6f, norm.gyroY(-6f))
        assertEquals(-2f, norm.gyroZ(2f))

        // Overhead arm has proximal +X pointing down -> negative gravity_x stays negative
        assertEquals(-8.5f, norm.linearX(-8.5f))
        // Y axis (thumb/pinky) is mirrored
        assertEquals(-3f, norm.linearY(3f))
        assertEquals(9.8f, norm.linearZ(9.8f))
        assertTrue(CoordinateNormalizer.isCrownFacingElbow(RacketHand.LEFT, CrownOrientation.CROWN_LEFT))
    }

    @Test
    fun `left hand crown right maps left hand pronation to positive canonical gyroX`() {
        val norm = CoordinateNormalizer(RacketHand.LEFT, CrownOrientation.CROWN_RIGHT)
        assertEquals(18f, norm.gyroX(18f))
        assertEquals(-6f, norm.gyroY(6f))
        assertEquals(-2f, norm.gyroZ(2f))
        assertEquals(-8.5f, norm.linearX(8.5f))
        assertEquals(3f, norm.linearY(3f))
        assertEquals(9.8f, norm.linearZ(9.8f))
    }

    @Test
    fun `ring buffer overwrites oldest elements in chronological order`() {
        val buf = ImuRingBuffer(4)
        for (i in 1..6) {
            buf.push(i * 5_000_000L, i.toFloat(), -i.toFloat(), i * 2f)
        }
        assertEquals(4, buf.size)
        // Retained samples should be 3, 4, 5, 6
        assertEquals(15_000_000L, buf.timestampAt(0))
        assertEquals(3f, buf.xAt(0))
        assertEquals(30_000_000L, buf.timestampAt(3))
        assertEquals(6f, buf.xAt(3))
        assertEquals(30_000_000L, buf.latestTimestampNs())
    }

    @Test
    fun `ring buffer rejects non power of two capacity`() {
        assertThrows(IllegalArgumentException::class.java) {
            ImuRingBuffer(60)
        }
    }
}
