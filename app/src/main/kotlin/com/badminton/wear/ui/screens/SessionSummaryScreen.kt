package com.badminton.wear.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.badminton.wear.R
import com.badminton.wear.data.db.SessionDao
import com.badminton.wear.data.db.ShotEventEntity
import com.badminton.wear.data.db.WorkoutSessionEntity
import com.badminton.wear.data.export.DataLayerExporter
import com.badminton.wear.ui.theme.BadmintonColors
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

data class FatigueMetrics(
    val firstHalfAvgKmh: Float,
    val secondHalfAvgKmh: Float,
    val deltaPercent: Float,
    val label: String
)

fun computeFatigueMetrics(shots: List<ShotEventEntity>): FatigueMetrics? {
    if (shots.size < 4) return null
    val mid = shots.size / 2
    val firstHalfAvg = shots.subList(0, mid).map { it.swingSpeedKmh }.average().toFloat()
    val secondHalfAvg = shots.subList(mid, shots.size).map { it.swingSpeedKmh }.average().toFloat()
    if (firstHalfAvg <= 0f) return null
    val deltaPct = ((secondHalfAvg - firstHalfAvg) / firstHalfAvg) * 100f
    val label = when {
        deltaPct >= 2f -> "Strong Finish"
        deltaPct <= -7f -> "Fatigue Drop"
        else -> "Steady Pace"
    }
    return FatigueMetrics(firstHalfAvg, secondHalfAvg, deltaPct, label)
}

@Composable
fun SessionSummaryScreen(
    sessionId: Long,
    sessionDao: SessionDao,
    exporter: DataLayerExporter,
    onDone: () -> Unit
) {
    var session by remember { mutableStateOf<WorkoutSessionEntity?>(null) }
    var shots by remember { mutableStateOf<List<ShotEventEntity>>(emptyList()) }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val listState = rememberScalingLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(sessionId) {
        session = sessionDao.getSessionById(sessionId)
        shots = sessionDao.getShotsForSession(sessionId)
    }

    val currentSession = session
    val fatigue = remember(shots) { computeFatigueMetrics(shots) }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(BadmintonColors.PureBlack),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                ListHeader {
                    Text(
                        text = stringResource(R.string.summary_title),
                        color = BadmintonColors.NeonLime,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (currentSession == null) {
                item {
                    Text(
                        text = stringResource(R.string.summary_loading),
                        color = BadmintonColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            } else {
                // Total Shots + Duration + Avg HR
                item {
                    SummaryCard(title = stringResource(R.string.summary_overview)) {
                        Text(
                            text = stringResource(R.string.summary_shots_fmt, currentSession.totalShots),
                            color = BadmintonColors.TextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Black
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val hrText = if (currentSession.avgHeartRateBpm > 0) {
                            stringResource(R.string.summary_hr_avg_fmt, currentSession.avgHeartRateBpm)
                        } else {
                            "♥ --"
                        }
                        Text(
                            text = "${formatElapsedTime(currentSession.durationSeconds)} • $hrText",
                            color = BadmintonColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        if (currentSession.breakCount > 0) {
                            val playSec = currentSession.activePlaySeconds.takeIf { it > 0L }
                                ?: (currentSession.durationSeconds - currentSession.totalBreakSeconds).coerceAtLeast(0L)
                            Text(
                                text = stringResource(
                                    R.string.summary_play_breaks_fmt,
                                    formatElapsedTime(playSec),
                                    currentSession.breakCount,
                                    formatElapsedTime(currentSession.totalBreakSeconds)
                                ),
                                color = BadmintonColors.WarmAmber,
                                fontSize = 10.sp
                            )
                        }
                    }
                }

                // Forehand / Backhand Ratio (%)
                item {
                    val total = currentSession.totalShots.coerceAtLeast(1)
                    val fhPct = (currentSession.forehandCount * 100f / total)
                    val bhPct = (currentSession.backhandCount * 100f / total)
                    SummaryCard(title = stringResource(R.string.summary_fh_bh)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = String.format(Locale.US, "FH %.0f%% (%d)", fhPct, currentSession.forehandCount),
                                color = BadmintonColors.NeonLime,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = String.format(Locale.US, "BH %.0f%% (%d)", bhPct, currentSession.backhandCount),
                                color = BadmintonColors.ElectricCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Max & Avg Swing Speed
                item {
                    SummaryCard(title = stringResource(R.string.summary_swing_speed)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(stringResource(R.string.summary_max), color = BadmintonColors.TextSecondary, fontSize = 9.sp)
                                Text(
                                    text = String.format(Locale.US, "%.0f km/h", currentSession.maxSwingSpeedKmh),
                                    color = BadmintonColors.NeonLime,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(stringResource(R.string.summary_avg), color = BadmintonColors.TextSecondary, fontSize = 9.sp)
                                Text(
                                    text = String.format(Locale.US, "%.0f km/h", currentSession.avgSwingSpeedKmh),
                                    color = BadmintonColors.TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (currentSession.maxSwingSpeedKmh > 0f) {
                            Spacer(modifier = Modifier.height(2.dp))
                            val maxShuttle = shots.maxOfOrNull { it.estimatedShuttleSpeedKmh }
                                ?: (currentSession.maxSwingSpeedKmh * 1.65f)
                            Text(
                                text = stringResource(R.string.summary_est_shuttle_fmt, maxShuttle),
                                color = BadmintonColors.TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                }

                // Fatigue Indicator (1st half vs 2nd half avg swing speed)
                item {
                    SummaryCard(title = stringResource(R.string.summary_fatigue)) {
                        if (fatigue == null) {
                            Text(
                                text = stringResource(R.string.summary_fatigue_need_shots),
                                color = BadmintonColors.TextSecondary,
                                fontSize = 10.sp
                            )
                        } else {
                            val badgeColor = when {
                                fatigue.deltaPercent <= -7f -> BadmintonColors.WarmAmber
                                fatigue.deltaPercent >= 2f -> BadmintonColors.NeonLime
                                else -> BadmintonColors.ElectricCyan
                            }
                            val localizedFatigueLabel = when {
                                fatigue.deltaPercent >= 2f -> stringResource(R.string.fatigue_strong)
                                fatigue.deltaPercent <= -7f -> stringResource(R.string.fatigue_drop)
                                else -> stringResource(R.string.fatigue_steady)
                            }
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%s (%+.1f%%)",
                                    localizedFatigueLabel,
                                    fatigue.deltaPercent
                                ),
                                color = badgeColor,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(
                                    R.string.summary_halves_fmt,
                                    fatigue.firstHalfAvgKmh,
                                    fatigue.secondHalfAvgKmh
                                ),
                                color = BadmintonColors.TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                }

                // Sync session & shots to paired Android phone companion app
                item {
                    var syncStatus by remember { mutableStateOf<String?>(null) }
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            scope.launch {
                                syncStatus = context.getString(R.string.syncing)
                                val hrSamples = sessionDao.getHeartRateSamplesForSession(currentSession.id)
                                val ok = exporter.syncSessionToPhone(currentSession, shots, hrSamples)
                                syncStatus = context.getString(if (ok) R.string.sync_queued else R.string.sync_failed)
                            }
                        },
                        label = { Text(stringResource(R.string.sync_to_phone), fontSize = 12.sp) },
                        secondaryLabel = syncStatus?.let { msg -> { Text(msg, fontSize = 9.sp) } },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }

                // Optional Debug CSV Export via Wear OS Data Layer API (ChannelClient)
                val csvPath = currentSession.csvFilePath
                if (!csvPath.isNullOrBlank()) {
                    item {
                        Chip(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                scope.launch {
                                    exportStatus = context.getString(R.string.export_sending)
                                    exportStatus = when (val res = exporter.exportCsvToPairedPhone(File(csvPath))) {
                                        is DataLayerExporter.ExportResult.SentToPhone ->
                                            context.getString(R.string.export_sent_fmt, res.nodeDisplayName)
                                        is DataLayerExporter.ExportResult.NoPhoneConnected ->
                                            context.getString(R.string.export_no_phone)
                                        is DataLayerExporter.ExportResult.Failed ->
                                            context.getString(R.string.export_failed_fmt, res.reason)
                                    }
                                }
                            },
                            label = { Text(stringResource(R.string.export_csv), fontSize = 12.sp) },
                            secondaryLabel = exportStatus?.let { msg -> { Text(msg, fontSize = 9.sp) } },
                            colors = ChipDefaults.secondaryChipColors()
                        )
                    }
                }

                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onDone,
                        label = {
                            Text(
                                text = stringResource(R.string.btn_done),
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        colors = ChipDefaults.primaryChipColors()
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .background(BadmintonColors.SurfaceDark, RoundedCornerShape(14.dp))
            .padding(10.dp)
    ) {
        Text(
            text = title,
            color = BadmintonColors.TextSecondary,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        content()
    }
}
