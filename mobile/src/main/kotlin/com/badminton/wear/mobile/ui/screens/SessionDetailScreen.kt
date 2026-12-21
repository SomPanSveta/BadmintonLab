package com.badminton.wear.mobile.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.badminton.wear.dsp.HeartRateAnalyzer
import com.badminton.wear.dsp.HeartRatePoint
import com.badminton.wear.dsp.RallyAnalyzer
import com.badminton.wear.mobile.data.db.MobileHeartRateSampleEntity
import com.badminton.wear.mobile.data.db.MobileSessionDao
import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.data.db.MobileShotEntity
import com.badminton.wear.mobile.ui.components.HeartRateChart
import com.badminton.wear.mobile.ui.components.ShotSpeedChart
import com.badminton.wear.mobile.ui.share.MatchCardGenerator
import com.badminton.wear.mobile.ui.theme.MobileColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ShotFilter(val label: String) {
    ALL("Všetky"),
    FOREHAND("FH"),
    BACKHAND("BH"),
    OVERHEAD("Overhead"),
    DRIVE("Drive"),
    UNDERHAND("Low")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionDetailScreen(
    sessionId: Long,
    dao: MobileSessionDao,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val session by dao.observeSessionById(sessionId).collectAsStateWithLifecycle(initialValue = null)
    val shots by dao.observeShotsForSession(sessionId).collectAsStateWithLifecycle(initialValue = emptyList())
    val hrSamples by dao.observeHeartRateSamplesForSession(sessionId).collectAsStateWithLifecycle(initialValue = emptyList())
    var selectedFilter by remember { mutableStateOf(ShotFilter.ALL) }

    val filteredShots = remember(shots, selectedFilter) {
        when (selectedFilter) {
            ShotFilter.ALL -> shots
            ShotFilter.FOREHAND -> shots.filter { it.shotType == "FOREHAND" }
            ShotFilter.BACKHAND -> shots.filter { it.shotType == "BACKHAND" }
            ShotFilter.OVERHEAD -> shots.filter { it.shotHeight == "OVERHEAD" }
            ShotFilter.DRIVE -> shots.filter { it.shotHeight == "DRIVE" }
            ShotFilter.UNDERHAND -> shots.filter { it.shotHeight == "UNDERHAND" }
        }
    }

    Scaffold(
        containerColor = MobileColors.Background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = session?.let {
                            SimpleDateFormat("d. MMM • HH:mm", Locale.getDefault()).format(Date(it.startedAtEpochMs))
                        } ?: "Detail zápasu",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Späť",
                            tint = MobileColors.TextPrimary
                        )
                    }
                },
                actions = {
                    val current = session
                    if (current != null) {
                        IconButton(onClick = { MatchCardGenerator.shareMatchCard(context, current, shots) }) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = "Zdieľať kartu zápasu (PNG)",
                                tint = MobileColors.ElectricCyan
                            )
                        }
                    }
                    if (current != null && shots.isNotEmpty()) {
                        IconButton(onClick = { shareShotsCsv(context, current, shots) }) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Exportovať CSV úderov",
                                tint = MobileColors.NeonLime
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MobileColors.Background,
                    titleContentColor = MobileColors.TextPrimary
                )
            )
        }
    ) { innerPadding ->
        val currentSession = session
        if (currentSession == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text("Načítavam zápas...", color = MobileColors.TextSecondary)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Key Metrics Overview Card
            item {
                KeyMetricsCard(session = currentSession, shots = shots)
            }

            // 2. Forehand / Backhand Split & Plane Breakdown
            item {
                StrokeBreakdownCard(session = currentSession, shots = shots)
            }

            // 3. Fatigue Indicator (1st half vs 2nd half)
            item {
                FatigueCard(shots = shots)
            }

            // 3b. Rally Segmentation, Rest / Water Breaks & Tempo Analytics
            if (shots.isNotEmpty()) {
                item {
                    RallyAnalyticsCard(session = currentSession, shots = shots)
                }
            }

            // 4. Swing Speed Timeline Chart
            item {
                SectionCard(title = "RÝCHLOSŤ ŠVIHU POČAS ZÁPASU") {
                    ShotSpeedChart(
                        shots = shots,
                        avgSpeedKmh = currentSession.avgSwingSpeedKmh
                    )
                }
            }

            // 4b. Heart Rate Curve, HR Recovery during water breaks & Calories
            item {
                HeartRateAndCaloriesCard(
                    session = currentSession,
                    shots = shots,
                    hrSamples = hrSamples
                )
            }

            // 5. Raw IMU CSV Export Card (if received from Pixel Watch 3 via ChannelClient)
            val rawCsvPath = currentSession.receivedCsvPath
            if (!rawCsvPath.isNullOrBlank()) {
                item {
                    SectionCard(title = "RAW IMU DÁTA Z HODINIEK (200 HZ)") {
                        val file = File(rawCsvPath)
                        Text(
                            text = "${file.name} (${file.length() / 1024} KB)",
                            color = MobileColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = { shareExistingFile(context, file) }) {
                            Text("Zdieľať Raw IMU CSV", color = MobileColors.WarmAmber)
                        }
                    }
                }
            }

            // 6. Calibration metadata
            item {
                SectionCard(title = "KALIBRÁCIA HODINIEK") {
                    val handSk = if (currentSession.racketHand == "LEFT") "Ľavá" else "Pravá"
                    val crownSk = if (currentSession.crownOrientation == "CROWN_LEFT") "Vľavo" else "Vpravo"
                    Text(
                        text = "Ruka: $handSk  •  Korunka: $crownSk  •  Polomer r = ${String.format(Locale.US, "%.2f m", currentSession.sweetSpotRadiusMeters)}",
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }

            // 7. Individual Shot List Header + Filters
            item {
                Column {
                    Text(
                        text = "VŠETKY ÚDERY (${filteredShots.size} / ${shots.size})",
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            ShotFilter.ALL,
                            ShotFilter.FOREHAND,
                            ShotFilter.BACKHAND,
                            ShotFilter.OVERHEAD
                        ).forEach { filter ->
                            FilterChip(
                                selected = selectedFilter == filter,
                                onClick = { selectedFilter = filter },
                                label = { Text(filter.label, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MobileColors.NeonLime,
                                    selectedLabelColor = Color.Black
                                )
                            )
                        }
                    }
                }
            }

            items(filteredShots, key = { it.id }) { shot ->
                ShotTelemetryRow(shot = shot)
            }
        }
    }
}

@Composable
private fun KeyMetricsCard(
    session: MobileSessionEntity,
    shots: List<MobileShotEntity>
) {
    val maxShuttleKmh = shots.maxOfOrNull { it.estimatedShuttleSpeedKmh }
        ?: (session.maxSwingSpeedKmh * 1.65f)

    SectionCard(title = "PREHĽAD ZÁPASU") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MetricBox("Max švih", String.format(Locale.US, "%.0f km/h", session.maxSwingSpeedKmh), MobileColors.NeonLime)
            MetricBox("Priemer", String.format(Locale.US, "%.0f km/h", session.avgSwingSpeedKmh), MobileColors.TextPrimary)
            MetricBox("Údery", "${session.totalShots}", MobileColors.ElectricCyan)
            MetricBox(
                "Tep (avg)",
                if (session.avgHeartRateBpm > 0) "${session.avgHeartRateBpm}" else "--",
                MobileColors.HeartRed
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Trvanie: ${formatDuration(session.durationSeconds)}",
                color = MobileColors.TextSecondary,
                fontSize = 12.sp
            )
            Text(
                text = String.format(Locale.US, "Odhad max košíka: %.0f km/h", maxShuttleKmh),
                color = MobileColors.TextSecondary,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun MetricBox(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = value, color = valueColor, fontSize = 18.sp, fontWeight = FontWeight.Black)
        Text(text = label, color = MobileColors.TextSecondary, fontSize = 11.sp)
    }
}

@Composable
private fun StrokeBreakdownCard(
    session: MobileSessionEntity,
    shots: List<MobileShotEntity>
) {
    val total = session.totalShots.coerceAtLeast(1)
    val fhRatio = (session.forehandCount.toFloat() / total).coerceIn(0f, 1f)
    val overheadCount = shots.count { it.shotHeight == "OVERHEAD" }
    val driveCount = shots.count { it.shotHeight == "DRIVE" }
    val underhandCount = shots.count { it.shotHeight == "UNDERHAND" }

    SectionCard(title = "FOREHAND / BACKHAND & ROVINA ÚDERU") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = String.format(Locale.US, "FH %.0f%% (%d)", fhRatio * 100f, session.forehandCount),
                color = MobileColors.NeonLime,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            Text(
                text = String.format(Locale.US, "BH %.0f%% (%d)", (1f - fhRatio) * 100f, session.backhandCount),
                color = MobileColors.ElectricCyan,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(MobileColors.ElectricCyan)
        ) {
            if (fhRatio > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fhRatio)
                        .fillMaxHeight()
                        .background(MobileColors.NeonLime)
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Overhead: $overheadCount", color = MobileColors.TextPrimary, fontSize = 12.sp)
            Text("Drive: $driveCount", color = MobileColors.TextPrimary, fontSize = 12.sp)
            Text("Low / Net: $underhandCount", color = MobileColors.TextPrimary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun FatigueCard(shots: List<MobileShotEntity>) {
    SectionCard(title = "INDIKÁTOR ÚNAVY (1. VS 2. POLČAS)") {
        if (shots.size < 4) {
            Text(
                text = "Na výpočet únavy sú potrebné aspoň 4 údery.",
                color = MobileColors.TextSecondary,
                fontSize = 12.sp
            )
        } else {
            val mid = shots.size / 2
            val firstAvg = shots.subList(0, mid).map { it.swingSpeedKmh }.average().toFloat()
            val secondAvg = shots.subList(mid, shots.size).map { it.swingSpeedKmh }.average().toFloat()
            val deltaPct = if (firstAvg > 0f) ((secondAvg - firstAvg) / firstAvg) * 100f else 0f
            val (statusLabel, color) = when {
                deltaPct <= -7f -> "Pokles výkonu (únava)" to MobileColors.WarmAmber
                deltaPct >= 2f -> "Silný záver" to MobileColors.NeonLime
                else -> "Stabilné tempo" to MobileColors.ElectricCyan
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(text = statusLabel, color = color, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        text = String.format(Locale.US, "1. polčas: %.1f km/h  →  2. polčas: %.1f km/h", firstAvg, secondAvg),
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Text(
                    text = String.format(Locale.US, "%+.1f%%", deltaPct),
                    color = color,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

@Composable
private fun RallyAnalyticsCard(
    session: MobileSessionEntity,
    shots: List<MobileShotEntity>
) {
    val summary = remember(shots, session.durationSeconds) {
        RallyAnalyzer.analyze(
            elapsedShotTimestampsMs = shots.map { it.elapsedSessionMs },
            totalSessionDurationMs = session.durationSeconds * 1000L
        )
    }
    val effectiveBreakCount = maxOf(session.breakCount, summary.breakCount)
    val effectiveBreakSec = maxOf(session.totalBreakSeconds, summary.totalBreakSeconds.toLong())
    val effectivePlaySec = if (session.activePlaySeconds > 0L) {
        session.activePlaySeconds
    } else {
        (session.durationSeconds - effectiveBreakSec).coerceAtLeast(0L)
    }

    val smashCount = shots.count { it.shotCategory == "SMASH" }
    val clearCount = shots.count { it.shotCategory == "CLEAR" }
    val dropCount = shots.count { it.shotCategory == "DROP" }
    val netCount = shots.count { it.shotCategory == "NET" }

    SectionCard(title = "VÝMENY, PRESTÁVKY (VODA) & TYPY ÚDEROV") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MetricBox("Výmeny", "${summary.totalRallies}", MobileColors.NeonLime)
            MetricBox("Priem. úderov", String.format(Locale.US, "%.1f", summary.avgShotsPerRally), MobileColors.TextPrimary)
            MetricBox("Najdlhšia", "${summary.longestRallyShots}", MobileColors.ElectricCyan)
            MetricBox("Tempo", String.format(Locale.US, "%.0f/m", summary.rallyTempoShotsPerMin), MobileColors.WarmAmber)
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Čistá hra: ${formatDuration(effectivePlaySec)}",
                color = MobileColors.NeonLime,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (effectiveBreakCount > 0) {
                    "Prestávky: ${effectiveBreakCount}× (${formatDuration(effectiveBreakSec)})"
                } else {
                    "Bez prestávok"
                },
                color = if (effectiveBreakCount > 0) MobileColors.WarmAmber else MobileColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (summary.breaks.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            summary.breaks.forEachIndexed { idx, brk ->
                Text(
                    text = "• Prestávka #${idx + 1}: v ${formatDuration(brk.startElapsedMs / 1000L)} (${formatDuration(brk.durationMs / 1000L)})",
                    color = MobileColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Smash: $smashCount", color = MobileColors.TextSecondary, fontSize = 11.sp)
            Text("Clear: $clearCount", color = MobileColors.TextSecondary, fontSize = 11.sp)
            Text("Drop: $dropCount", color = MobileColors.TextSecondary, fontSize = 11.sp)
            Text("Net: $netCount", color = MobileColors.TextSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun HeartRateAndCaloriesCard(
    session: MobileSessionEntity,
    shots: List<MobileShotEntity>,
    hrSamples: List<MobileHeartRateSampleEntity>
) {
    val rallySummary = remember(shots, session.durationSeconds) {
        RallyAnalyzer.analyze(
            elapsedShotTimestampsMs = shots.map { it.elapsedSessionMs },
            totalSessionDurationMs = session.durationSeconds * 1000L
        )
    }
    val hrSummary = remember(hrSamples, rallySummary.breaks) {
        HeartRateAnalyzer.analyze(
            samples = hrSamples.map { HeartRatePoint(it.elapsedSessionMs, it.bpm) },
            breaks = rallySummary.breaks
        )
    }
    val resolvedMaxBpm = maxOf(session.maxHeartRateBpm, hrSummary.maxBpm, session.avgHeartRateBpm)
    val resolvedRecovery = session.hrRecoveryBpm ?: hrSummary.hrRecoveryBpm

    SectionCard(title = "TEP, HR RECOVERY & KALÓRIE") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MetricBox(
                "Priem. tep",
                if (session.avgHeartRateBpm > 0) "${session.avgHeartRateBpm}" else "--",
                MobileColors.HeartRed
            )
            MetricBox(
                "Max tep",
                if (resolvedMaxBpm > 0) "$resolvedMaxBpm" else "--",
                MobileColors.HeartRed
            )
            MetricBox(
                "HR Rec.",
                resolvedRecovery?.let { "-$it/m" } ?: "--",
                MobileColors.ElectricCyan
            )
            MetricBox(
                "Kalórie",
                if (session.caloriesKcal > 0) "${session.caloriesKcal}" else "--",
                MobileColors.WarmAmber
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        HeartRateChart(
            samples = hrSamples,
            breaks = rallySummary.breaks,
            totalDurationMs = session.durationSeconds * 1000L
        )
    }
}

@Composable
private fun ShotTelemetryRow(shot: MobileShotEntity) {
    val isFh = shot.shotType == "FOREHAND"
    val badgeColor = if (isFh) MobileColors.NeonLime else MobileColors.ElectricCyan
    val sideText = if (isFh) "FH" else "BH"
    val categoryText = shot.shotCategory.ifBlank {
        when (shot.shotHeight) {
            "OVERHEAD" -> "OVERHEAD"
            "UNDERHAND" -> "LOW"
            else -> "DRIVE"
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MobileColors.Surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "#${shot.shotIndex}",
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$sideText $categoryText",
                        color = badgeColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (shot.wasSensorClipped) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "RECON",
                            color = MobileColors.WarmAmber,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (shot.measurementQuality < 0.6f) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "STRAP!",
                            color = MobileColors.HeartRed,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formatDuration(shot.elapsedSessionMs / 1000L),
                        color = MobileColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Text(
                    text = String.format(Locale.US, "%.1f km/h", shot.swingSpeedKmh),
                    color = MobileColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = String.format(Locale.US, "Košík est. %.0f km/h", shot.estimatedShuttleSpeedKmh),
                    color = MobileColors.TextSecondary,
                    fontSize = 11.sp
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "v_w %.1f m/s • ω %.1f rad/s • %.1f G",
                        shot.wristSpeedMs,
                        shot.peakAngularVelocityRadPerSec,
                        shot.peakAccelG
                    ),
                    color = MobileColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MobileColors.Surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                color = MobileColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

private fun shareShotsCsv(
    context: Context,
    session: MobileSessionEntity,
    shots: List<MobileShotEntity>
) {
    val dir = File(context.cacheDir, "shared_csv").apply { if (!exists()) mkdirs() }
    val outFile = File(dir, "badminton_shots_session_${session.id}.csv")
    outFile.bufferedWriter().use { writer ->
        writer.appendLine("shot_index,elapsed_ms,shot_type,shot_height,shot_category,swing_speed_kmh,est_shuttle_kmh,wrist_speed_ms,peak_omega_rad_s,peak_accel_g,measurement_quality,was_clipped")
        for (s in shots) {
            writer.appendLine(
                String.format(
                    Locale.US,
                    "%d,%d,%s,%s,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%b",
                    s.shotIndex,
                    s.elapsedSessionMs,
                    s.shotType,
                    s.shotHeight,
                    s.shotCategory,
                    s.swingSpeedKmh,
                    s.estimatedShuttleSpeedKmh,
                    s.wristSpeedMs,
                    s.peakAngularVelocityRadPerSec,
                    s.peakAccelG,
                    s.measurementQuality,
                    s.wasSensorClipped
                )
            )
        }
    }
    shareExistingFile(context, outFile)
}

private fun shareExistingFile(context: Context, file: File) {
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Zdieľať CSV dáta"))
}
