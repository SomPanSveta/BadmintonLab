package com.badminton.wear.mobile.sync

import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.data.db.MobileShotEntity
import org.json.JSONObject
import kotlin.math.sin

object SessionPayloadParser {

    fun parse(jsonString: String): Pair<MobileSessionEntity, List<MobileShotEntity>> {
        val root = JSONObject(jsonString)
        val session = MobileSessionEntity(
            watchSessionId = root.getLong("watchSessionId"),
            startedAtEpochMs = root.getLong("startedAtEpochMs"),
            endedAtEpochMs = root.optLong("endedAtEpochMs", System.currentTimeMillis()),
            durationSeconds = root.optLong("durationSeconds", 0L),
            racketHand = root.optString("racketHand", "RIGHT"),
            crownOrientation = root.optString("crownOrientation", "CROWN_RIGHT"),
            sweetSpotRadiusMeters = root.optDouble("sweetSpotRadiusMeters", 0.58).toFloat(),
            totalShots = root.optInt("totalShots", 0),
            forehandCount = root.optInt("forehandCount", 0),
            backhandCount = root.optInt("backhandCount", 0),
            maxSwingSpeedKmh = root.optDouble("maxSwingSpeedKmh", 0.0).toFloat(),
            avgSwingSpeedKmh = root.optDouble("avgSwingSpeedKmh", 0.0).toFloat(),
            avgHeartRateBpm = root.optInt("avgHeartRateBpm", 0),
            breakCount = root.optInt("breakCount", 0),
            totalBreakSeconds = root.optLong("totalBreakSeconds", 0L),
            activePlaySeconds = root.optLong("activePlaySeconds", 0L)
        )

        val shotsArray = root.optJSONArray("shots")
        val shots = mutableListOf<MobileShotEntity>()
        if (shotsArray != null) {
            for (i in 0 until shotsArray.length()) {
                val obj = shotsArray.getJSONObject(i)
                val shotHeight = obj.optString("shotHeight", "DRIVE")
                val fallbackCategory = when (shotHeight) {
                    "OVERHEAD" -> "SMASH"
                    "UNDERHAND" -> "LIFT"
                    else -> "DRIVE"
                }
                shots.add(
                    MobileShotEntity(
                        sessionId = 0L,
                        shotIndex = obj.optInt("shotIndex", i + 1),
                        timestampNs = obj.optLong("timestampNs", 0L),
                        elapsedSessionMs = obj.optLong("elapsedSessionMs", 0L),
                        shotType = obj.optString("shotType", "FOREHAND"),
                        shotHeight = shotHeight,
                        shotCategory = obj.optString("shotCategory", "").ifBlank { fallbackCategory },
                        swingSpeedKmh = obj.optDouble("swingSpeedKmh", 0.0).toFloat(),
                        estimatedShuttleSpeedKmh = obj.optDouble("estimatedShuttleSpeedKmh", 0.0).toFloat(),
                        wristSpeedMs = obj.optDouble("wristSpeedMs", 0.0).toFloat(),
                        peakAngularVelocityRadPerSec = obj.optDouble("peakAngularVelocityRadPerSec", 0.0).toFloat(),
                        peakAccelG = obj.optDouble("peakAccelG", 0.0).toFloat(),
                        measurementQuality = obj.optDouble("measurementQuality", 1.0).toFloat(),
                        wasSensorClipped = obj.optBoolean("wasSensorClipped", false)
                    )
                )
            }
        }
        return session to shots
    }

    /**
     * Generates a realistic sample match so the user can explore all charts and shot breakdowns
     * on the phone immediately before pairing their first live session.
     */
    fun createDemoSession(): Pair<MobileSessionEntity, List<MobileShotEntity>> {
        val now = System.currentTimeMillis()
        val durationSec = 2460L // 41 min
        val startedAt = now - durationSec * 1000L

        val total = 48
        val shots = (1..total).map { idx ->
            val progress = idx.toFloat() / total
            val isForehand = (idx % 3 != 0)
            val height = when {
                isForehand && idx % 2 == 0 -> "OVERHEAD"
                idx % 5 == 0 -> "UNDERHAND"
                else -> "DRIVE"
            }
            // Slight realistic fatigue drop in 2nd half (~6%)
            val fatigueFactor = 1.0f - (progress * 0.09f)
            val baseSpeed = when {
                isForehand && height == "OVERHEAD" -> 136f + (sin(idx * 1.3) * 14.0).toFloat()
                isForehand -> 112f + (sin(idx * 0.9) * 10.0).toFloat()
                else -> 96f + (sin(idx * 1.1) * 11.0).toFloat()
            }
            val speedKmh = (baseSpeed * fatigueFactor).coerceIn(68f, 158f)
            val omega = ((speedKmh / 3.6f) * 0.72f) / 0.58f
            val wristMs = (speedKmh / 3.6f) * 0.28f

            val category = when {
                height == "OVERHEAD" && speedKmh >= 122f -> "SMASH"
                height == "OVERHEAD" && speedKmh >= 85f -> "CLEAR"
                height == "OVERHEAD" -> "DROP"
                height == "UNDERHAND" && idx % 10 == 0 -> "NET"
                height == "UNDERHAND" -> "LIFT"
                else -> "DRIVE"
            }

            // Cluster demo shots into realistic rallies with 2 bench/water breaks (between sets)
            val rallyIndex = (idx - 1) / 6
            val shotInRally = (idx - 1) % 6
            val waterBreakOffsetMs = when {
                rallyIndex >= 6 -> 255_000L // 2 water breaks (120s + 135s)
                rallyIndex >= 3 -> 120_000L // 1st water break (120s)
                else -> 0L
            }
            val demoElapsedMs = rallyIndex * 22_000L + shotInRally * 1_800L + waterBreakOffsetMs

            MobileShotEntity(
                sessionId = 0L,
                shotIndex = idx,
                timestampNs = demoElapsedMs * 1_000_000L,
                elapsedSessionMs = demoElapsedMs,
                shotType = if (isForehand) "FOREHAND" else "BACKHAND",
                shotHeight = height,
                shotCategory = category,
                swingSpeedKmh = speedKmh,
                estimatedShuttleSpeedKmh = speedKmh * 1.65f,
                wristSpeedMs = wristMs,
                peakAngularVelocityRadPerSec = omega,
                peakAccelG = (7.2f + (speedKmh - 80f) / 14f).coerceIn(5.5f, 15.2f),
                measurementQuality = 0.96f,
                wasSensorClipped = speedKmh >= 150f
            )
        }

        val fhCount = shots.count { it.shotType == "FOREHAND" }
        val bhCount = shots.size - fhCount
        val maxSpeed = shots.maxOf { it.swingSpeedKmh }
        val avgSpeed = shots.map { it.swingSpeedKmh }.average().toFloat()

        val session = MobileSessionEntity(
            watchSessionId = -now,
            startedAtEpochMs = startedAt,
            endedAtEpochMs = now,
            durationSeconds = durationSec,
            racketHand = "RIGHT",
            crownOrientation = "CROWN_RIGHT",
            sweetSpotRadiusMeters = 0.58f,
            totalShots = shots.size,
            forehandCount = fhCount,
            backhandCount = bhCount,
            maxSwingSpeedKmh = maxSpeed,
            avgSwingSpeedKmh = avgSpeed,
            avgHeartRateBpm = 149,
            breakCount = 2,
            totalBreakSeconds = 255L,
            activePlaySeconds = durationSec - 255L
        )
        return session to shots
    }
}
