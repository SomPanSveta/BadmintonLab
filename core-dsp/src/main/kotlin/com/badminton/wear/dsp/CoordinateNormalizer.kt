package com.badminton.wear.dsp

/**
 * Pure, zero-allocation coordinate transform from raw Wear OS hardware sensor axes
 * `(x_hw, y_hw, z_hw)` into the Canonical Wrist Coordinate System `(X_c, Y_c, Z_c)`:
 *
 * - `+X_c`: Proximal (hand -> elbow along forearm).
 *           `+omega_x` = Forearm Pronation (Forehand), `-omega_x` = Forearm Supination (Backhand).
 *           `gravity_x < -4.5 m/s^2` = Overhead, `gravity_x > +4.5 m/s^2` = Underhand/Low.
 * - `+Y_c`: Ulnar (thumb -> pinky across watch face).
 *           `-omega_y` = Forehand horizontal swing, `+omega_y` = Backhand horizontal swing.
 * - `+Z_c`: Dorsal (out of watch face, away from skin).
 *
 * Mirroring from LEFT hand to RIGHT hand has `det(M) = -1`:
 * - Polar (linear) vectors (accelerometer, linear accel, gravity) transform as `v_c = M * v`.
 * - Axial vectors / pseudovectors (gyroscope) transform as `w_c = det(M) * M * w`.
 */
class CoordinateNormalizer(
    val hand: RacketHand,
    val crownOrientation: CrownOrientation
) {
    private val linSignX: Float
    private val linSignY: Float
    private val linSignZ: Float = 1f

    private val gyroSignX: Float
    private val gyroSignY: Float
    private val gyroSignZ: Float

    init {
        when (hand) {
            RacketHand.RIGHT -> when (crownOrientation) {
                // Crown faces elbow (recommended for right-handers): identity transform, det = +1
                CrownOrientation.CROWN_RIGHT -> {
                    linSignX = 1f; linSignY = 1f
                    gyroSignX = 1f; gyroSignY = 1f; gyroSignZ = 1f
                }
                // Watch rotated 180 deg around Z on right wrist: det = +1
                CrownOrientation.CROWN_LEFT -> {
                    linSignX = -1f; linSignY = -1f
                    gyroSignX = -1f; gyroSignY = -1f; gyroSignZ = 1f
                }
            }
            RacketHand.LEFT -> when (crownOrientation) {
                // Crown faces elbow (recommended for left-handers): mirror Y, det = -1
                CrownOrientation.CROWN_LEFT -> {
                    linSignX = 1f; linSignY = -1f
                    gyroSignX = -1f; gyroSignY = 1f; gyroSignZ = -1f
                }
                // Crown faces hand on left wrist: mirror X, det = -1
                CrownOrientation.CROWN_RIGHT -> {
                    linSignX = -1f; linSignY = 1f
                    gyroSignX = 1f; gyroSignY = -1f; gyroSignZ = -1f
                }
            }
        }
    }

    /** Zero-allocation component transforms for linear vectors (accel, linear accel, gravity). */
    fun linearX(rawX: Float): Float = rawX * linSignX
    fun linearY(rawY: Float): Float = rawY * linSignY
    fun linearZ(rawZ: Float): Float = rawZ * linSignZ

    /** Zero-allocation component transforms for axial vectors (gyroscope rad/s). */
    fun gyroX(rawGx: Float): Float = rawGx * gyroSignX
    fun gyroY(rawGy: Float): Float = rawGy * gyroSignY
    fun gyroZ(rawGz: Float): Float = rawGz * gyroSignZ

    /** Writes canonical linear vector into pre-allocated [out] array of size >= 3. */
    fun normalizeLinearInto(rawX: Float, rawY: Float, rawZ: Float, out: FloatArray) {
        out[0] = rawX * linSignX
        out[1] = rawY * linSignY
        out[2] = rawZ * linSignZ
    }

    /** Writes canonical gyroscope vector into pre-allocated [out] array of size >= 3. */
    fun normalizeGyroInto(rawGx: Float, rawGy: Float, rawGz: Float, out: FloatArray) {
        out[0] = rawGx * gyroSignX
        out[1] = rawGy * gyroSignY
        out[2] = rawGz * gyroSignZ
    }

    companion object {
        /** Returns true if the crown faces the elbow (recommended to prevent accidental button presses). */
        fun isCrownFacingElbow(hand: RacketHand, crownOrientation: CrownOrientation): Boolean =
            (hand == RacketHand.RIGHT && crownOrientation == CrownOrientation.CROWN_RIGHT) ||
                (hand == RacketHand.LEFT && crownOrientation == CrownOrientation.CROWN_LEFT)

        fun recommendedCrownFor(hand: RacketHand): CrownOrientation =
            if (hand == RacketHand.RIGHT) CrownOrientation.CROWN_RIGHT else CrownOrientation.CROWN_LEFT
    }
}
