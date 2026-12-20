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
enum class ShotCategory {
    SMASH,
    CLEAR,
    DROP,
    DRIVE,
    LIFT,
    NET
}

/** Shuttlecock type affecting restitution and post-impact drag ratio. */
enum class ShuttleType(val speedFactor: Float) {
    FEATHER(1.00f),
    NYLON(0.94f)
}

/**
 * Tuning parameters for [BadmintonShotDetector].
 */
data class DetectorConfig(
    /** Distance from wrist watch sensor to racket sweet-spot in meters. */
    val sweetSpotRadiusMeters: Float = 0.58f,
    /** Anatomical angle (degrees) between distal forearm (-X_c) and racket shaft in radial plane. */
    val wristCockAngleDeg: Float = 70f,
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
    /** Pre-impact window for FH/BH classification and wrist velocity integration (default 90 ms). */
    val preImpactWindowNs: Long = 90_000_000L,
    /** Upper clamp on integrated wrist translational speed (m/s) to bound short-window drift. */
    val maxWristSpeedMs: Float = 15.0f,
    /** Empirical shuttle-to-racket-head speed ratio at baseline (FEATHER, 24 lbs). */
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
     * Effective shuttle-to-racket-head speed multiplier incorporating [shuttleType] and [stringTensionLbs].
     * Equals [shuttleSpeedMultiplier] exactly at the default FEATHER / 24.0 lbs configuration.
     */
    fun effectiveShuttleMultiplier(): Float {
        val tensionDelta = (stringTensionLbs.coerceIn(18f, 32f) - 24.0f)
        val tensionFactor = (1.0f + tensionDelta * 0.006f).coerceIn(0.95f, 1.05f)
        return shuttleSpeedMultiplier * shuttleType.speedFactor * tensionFactor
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
