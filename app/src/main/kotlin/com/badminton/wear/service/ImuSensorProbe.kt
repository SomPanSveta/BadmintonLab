package com.badminton.wear.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Log
import com.badminton.wear.dsp.DetectorConfig
import java.util.Locale

data class SensorHardwareInfo(
    val displayName: String,
    val sensorType: Int,
    val available: Boolean,
    val hardwareName: String = "Unavailable",
    val minDelayUs: Int = 0,
    val maxHz: Float = 0f,
    val maximumRange: Float = 0f,
    val formattedRange: String = "-",
    val resolution: Float = 0f,
    val fifoMaxEventCount: Int = 0,
    val fifoReservedEventCount: Int = 0
)

/**
 * Hardware diagnostic probe for Pixel Watch 3 (and any Wear OS device) IMU capabilities.
 * Queries exact minDelay (max achievable Hz), maximumRange, resolution, and FIFO depth.
 */
object ImuSensorProbe {
    private const val TAG = "ImuSensorProbe"

    fun probeAll(context: Context): List<SensorHardwareInfo> {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val specs = listOf(
            "Accelerometer" to Sensor.TYPE_ACCELEROMETER,
            "Gyroscope" to Sensor.TYPE_GYROSCOPE,
            "Linear Accel" to Sensor.TYPE_LINEAR_ACCELERATION,
            "Gravity" to Sensor.TYPE_GRAVITY
        )

        val results = specs.map { (label, type) ->
            val sensor = sm.getDefaultSensor(type)
            if (sensor == null) {
                SensorHardwareInfo(displayName = label, sensorType = type, available = false)
            } else {
                val maxHz = if (sensor.minDelay > 0) 1_000_000f / sensor.minDelay else 0f
                val rangeStr = when (type) {
                    Sensor.TYPE_ACCELEROMETER,
                    Sensor.TYPE_LINEAR_ACCELERATION,
                    Sensor.TYPE_GRAVITY -> String.format(
                        Locale.US,
                        "%.1f m/s² (±%.1f G)",
                        sensor.maximumRange,
                        sensor.maximumRange / DetectorConfig.GRAVITY_MS2
                    )
                    Sensor.TYPE_GYROSCOPE -> String.format(
                        Locale.US,
                        "%.1f rad/s (±%.0f °/s)",
                        sensor.maximumRange,
                        Math.toDegrees(sensor.maximumRange.toDouble())
                    )
                    else -> String.format(Locale.US, "%.2f", sensor.maximumRange)
                }

                SensorHardwareInfo(
                    displayName = label,
                    sensorType = type,
                    available = true,
                    hardwareName = sensor.name,
                    minDelayUs = sensor.minDelay,
                    maxHz = maxHz,
                    maximumRange = sensor.maximumRange,
                    formattedRange = rangeStr,
                    resolution = sensor.resolution,
                    fifoMaxEventCount = sensor.fifoMaxEventCount,
                    fifoReservedEventCount = sensor.fifoReservedEventCount
                )
            }
        }

        // Emit structured logcat diagnostic report for Wireless ADB inspection
        val report = buildString {
            appendLine("=== Wear OS IMU Hardware Probe ===")
            for (info in results) {
                if (!info.available) {
                    appendLine("${info.displayName}: NOT AVAILABLE")
                } else {
                    appendLine(
                        "${info.displayName} [${info.hardwareName}] | " +
                            "minDelay=${info.minDelayUs}us (max ${String.format(Locale.US, "%.0f", info.maxHz)} Hz) | " +
                            "range=${info.formattedRange} | " +
                            "res=${info.resolution} | " +
                            "fifoMax=${info.fifoMaxEventCount} (reserved=${info.fifoReservedEventCount})"
                    )
                }
            }
        }
        Log.i(TAG, report)
        return results
    }
}
