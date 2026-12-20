package com.badminton.wear.dsp

/** Dominant racket hand on which the Wear OS watch is worn. */
enum class RacketHand {
    RIGHT,
    LEFT
}

/**
 * Physical watch crown orientation relative to the user's view of the watch face.
 *
 * Pixel Watch 3 / Wear OS 7 recommendation:
 * - RIGHT hand -> [CROWN_RIGHT] (crown faces elbow)
 * - LEFT hand  -> [CROWN_LEFT]  (crown faces elbow)
 */
enum class CrownOrientation {
    CROWN_RIGHT,
    CROWN_LEFT
}

enum class ShotType {
    FOREHAND,
    BACKHAND
}

enum class ShotHeight {
    OVERHEAD,
    DRIVE,
    UNDERHAND
}

/** Granular tactical badminton stroke classification. */
enum class ShotCategory(val collisionTransferFactor: Float) {
    /** Steep downward power hit — full normal restitution transfer. */
    SMASH(1.00f),
    /** High deep overhead stroke — slightly angled loft transfer. */
    CLEAR(0.92f),
    /** Fast flat mid-court exchange. */
    DRIVE(0.94f),
    /** Underhand defensive clear / high lift. */
    LIFT(0.88f),
    /** Sliced / decelerated overhead placement (`cos(theta_slice)` energy split into spin). */
    DROP(0.68f),
    /** Cushioned net tap / hairpin / soft block. */
    NET(0.60f)
}

/** Shuttlecock type affecting restitution and initial post-impact velocity ratio. */
enum class ShuttleType(val speedFactor: Float) {
    FEATHER(1.00f),
    NYLON(0.94f)
}

/**
 * Tuning parameters for [BadmintonShotDetector] (Physics Core v2).
 */
data class DetectorConfig(
    /** Distance from wrist watch sensor to racket sweet-spot in meters. */
    val sweetSpotRadiusMeters: Float = 0.58f,
    /**
     * Biomechanical angle (degrees) between distal forearm (`-X_c`) and racket shaft at overhead impact.
     * In real 3D motion-capture kinematics, the wrist un-cocks from ~70 deg in backswing to ~42 deg at impact.
     */
    val wristCockAngleDeg: Float = 42f,
    /** Maximum fractional speed gain from distal wrist snap + graphite shaft elastic whip (`0f` disables). */
    val maxShaftWhipGain: Float = 0.14f,
    /** Enable zero-phase forward-backward Butterworth low-pass smoothing before acceleration integration. */
    val enableZeroPhaseAccelFilter: Boolean = true,
    /** Cutoff frequency (Hz) for zero-phase linear acceleration smoothing prior to velocity integration. */
    val accelLowPassCutoffHz: Float = 38.0f,
    /** Minimum total acceleration magnitude (m/s^2) to trigger an impact candidate (default 5.0 G). */
    val impactAccelThresholdMs2: Float = 5.0f * GRAVITY_MS2,
    /** Minimum peak gyroscope magnitude (rad/s) near impact (~458 deg/s). */
    val minPeakGyroRadPerSec: Float = 8.0f,
    /** Minimum mean gyroscope magnitude (rad/s) during pre-impact swing (~200 deg/s) to reject clapping/knocks. */
    val minPreSwingMeanGyroRadPerSec: Float = 3.5f,
    /** Post-impact refractory cooldown in nanoseconds (default 380 ms). */
    val cooldownNs: Long = 380_000_000L,
    /** Peak-alignment settle window after initial threshold crossing (default 15 ms). */
    val peakCaptureWindowNs: Long = 15_000_000L,
    /** Default fallback pre-impact window (ns) when no earlier backswing reversal is found. */
    val preImpactWindowNs: Long = 90_000_000L,
    /** Upper clamp on integrated wrist translational speed (m/s) to bound integration drift. */
    val maxWristSpeedMs: Float = 15.0f,
    /** Empirical smash shuttle-to-racket-head speed ratio at baseline (FEATHER, 24 lbs). */
    val shuttleSpeedMultiplier: Float = 1.65f,
    /** Shuttlecock type (FEATHER vs NYLON) adjusting the shuttle speed estimate. */
    val shuttleType: ShuttleType = ShuttleType.FEATHER,
    /** String tension in lbs (18..32 lbs; 24 lbs is neutral baseline). */
    val stringTensionLbs: Float = 24.0f,
    /** Gravity X-axis threshold (m/s^2) separating overhead, mid/drive, and underhand planes. */
    val heightGravityThresholdMs2: Float = 4.5f,
    /** Enable zero-allocation online gyroscope zero-bias calibration during stationary windows. */
    val enableOnlineGyroBiasCalibration: Boolean = true,
    /** Hardware gyroscope saturation range in rad/s (default +/-2000 deg/s = 34.91 rad/s; 0 disables clipping compensation). */
    val gyroMaxRangeRadPerSec: Float = 34.906586f,
    /** Hardware accelerometer saturation range in m/s^2 (default +/-16 G; 0 disables accel clipping detection). */
    val accelMaxRangeMs2: Float = 16.0f * GRAVITY_MS2,
    /** Enable jerk-based secondary detection path for soft net shots and drops (< 5 G). */
    val enableSoftShotJerkDetection: Boolean = true,
    /** Minimum accel magnitude (m/s^2) for jerk-triggered soft/net shots (default 2.6 G). */
    val softImpactAccelThresholdMs2: Float = 2.6f * GRAVITY_MS2,
    /** Minimum 3D jerk ||da/dt|| (m/s^3) to trigger a soft/net shot candidate (separates shuttle tap from smooth swing ramp). */
    val softShotJerkThresholdMs3: Float = 1400.0f,
    /** Minimum peak gyro (rad/s) for soft/net shots (~240 deg/s). */
    val softMinPeakGyroRadPerSec: Float = 4.2f,
    /** Minimum mean pre-swing gyro (rad/s) for soft/net shots (~115 deg/s). */
    val softMinPreSwingMeanGyroRadPerSec: Float = 2.0f
) {
    /**
     * Baseline smash shuttle-to-racket-head speed multiplier incorporating [shuttleType] and [stringTensionLbs].
     * Equals [shuttleSpeedMultiplier] (`1.65f`) at the default FEATHER / 24.0 lbs configuration.
     */
    fun effectiveShuttleMultiplier(): Float {
        val tensionDelta = (stringTensionLbs.coerceIn(18f, 32f) - 24.0f)
        val tensionFactor = (1.0f + tensionDelta * 0.006f).coerceIn(0.95f, 1.05f)
        return shuttleSpeedMultiplier * shuttleType.speedFactor * tensionFactor
    }

    /**
     * Physics-based post-impact shuttle speed estimator incorporating:
     * 1. Stroke collision mechanics ([ShotCategory.collisionTransferFactor] — full normal impact for SMASH
     *    vs sliced/cushioned momentum transfer for DROP and NET),
     * 2. Speed-dependent stringbed trampoline effect: lower tension (20-22 lbs) increases repulsion at
     *    low/medium swing speeds, whereas higher tension (27-30 lbs) transfers energy more cleanly only
     *    at high smash speeds (>= 110 km/h).
     */
    fun computeShuttleSpeedKmh(
        swingSpeedKmh: Float,
        shotCategory: ShotCategory
    ): Float {
        val tensionDelta = (stringTensionLbs.coerceIn(18f, 32f) - 24.0f)
        // Smooth blend: < 80 km/h -> -0.005 / lb (trampoline bonus for lower tension);
        //               >= 110 km/h -> +0.006 / lb (high-speed stiffness efficiency)
        val speedBlend = ((swingSpeedKmh - 80f) / 30f).coerceIn(0f, 1f)
        val slopePerLb = -0.005f + speedBlend * 0.011f
        val tensionFactor = (1.0f + tensionDelta * slopePerLb).coerceIn(0.93f, 1.06f)

        val effectiveRatio = shuttleSpeedMultiplier *
            shuttleType.speedFactor *
            tensionFactor *
            shotCategory.collisionTransferFactor

        return swingSpeedKmh * effectiveRatio
    }

    companion object {
        const val GRAVITY_MS2: Float = 9.80665f
    }
}

/**
 * Immutable physics result emitted when a valid badminton shot is detected.
 * Allocated only on confirmed shots (never per raw IMU sample).
 */
data class ShotEventData(
    val shotIndex: Int,
    val timestampNs: Long,
    val shotType: ShotType,
    val shotHeight: ShotHeight,
    val swingSpeedKmh: Float,
    val estimatedShuttleSpeedKmh: Float,
    val wristSpeedMs: Float,
    val peakAngularVelocityRadPerSec: Float,
    val peakAccelG: Float,
    val classificationScore: Float,
    /** Signal quality confidence in [0.0, 1.0]; values < 0.6 indicate loose-strap ringing or poor sensor quality. */
    val measurementQuality: Float = 1.0f,
    /** True if hardware gyroscope or accelerometer rail-clipping was detected and compensated. */
    val wasSensorClipped: Boolean = false,
    /** Granular stroke category (SMASH, CLEAR, DROP, DRIVE, LIFT, NET). */
    val shotCategory: ShotCategory = ShotCategory.DRIVE
) {
    fun shortLabel(): String {
        val side = if (shotType == ShotType.FOREHAND) "FH" else "BH"
        val plane = when (shotHeight) {
            ShotHeight.OVERHEAD -> "OVERHEAD"
            ShotHeight.DRIVE -> "DRIVE"
            ShotHeight.UNDERHAND -> "LOW"
        }
        return "$side $plane"
    }

    /** Rich tactical label combining side and granular stroke category (e.g., "FH SMASH", "BH NET"). */
    fun detailedLabel(): String {
        val side = if (shotType == ShotType.FOREHAND) "FH" else "BH"
        return "$side ${shotCategory.name}"
    }
}
