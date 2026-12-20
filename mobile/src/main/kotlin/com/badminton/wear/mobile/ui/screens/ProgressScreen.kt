package com.badminton.wear.mobile.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.badminton.wear.mobile.data.db.MobileSessionDao
import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.ui.theme.MobileColors
import java.util.Locale

/**
 * Long-term Progress & Trends tab displaying speed evolution, FH/BH ratio progression,
 * HR recovery trends, total calories, and net play vs. break time across all sessions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressScreen(dao: MobileSessionDao) {
    val sessionsDesc by dao.observeAllSessions().collectAsStateWithLifecycle(initialValue = emptyList())
    val chronological = sessionsDesc.reversed()

    Scaffold(
        containerColor = MobileColors.Background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Dlhodobé trendy", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                        Text(
                            text = "Vývoj výkonu naprieč ${chronological.size} zápasmi",
                            color = MobileColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MobileColors.Background,
                    titleContentColor = MobileColors.TextPrimary
                )
            )
        }
    ) { innerPadding ->
        if (chronological.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Zatiaľ žiadne dáta pre trendy", color = MobileColors.TextPrimary, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Po synchronizácii prvých zápasov (alebo načítaní ukážkových zápasov) tu uvidíš vývoj rýchlosti švihu, FH pomeru a kondície.",
                    color = MobileColors.TextSecondary,
                    fontSize = 13.sp
                )
            }
            return@Scaffold
        }

        val totalCalories = chronological.sumOf { it.caloriesKcal }
        val totalBreakSec = chronological.sumOf { it.totalBreakSeconds }
        val totalPlaySec = chronological.sumOf { s ->
            s.activePlaySeconds.takeIf { it > 0L } ?: (s.durationSeconds - s.totalBreakSeconds).coerceAtLeast(0L)
        }
        val recoveries = chronological.mapNotNull { it.hrRecoveryBpm }
        val avgRecovery = if (recoveries.isNotEmpty()) recoveries.average().toInt() else null

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                TrendCard(title = "CELKOVÝ KONDICKÝ SÚHRN") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TrendStat("Čistá hra", formatDuration(totalPlaySec), MobileColors.NeonLime)
                        TrendStat("Prestávky", formatDuration(totalBreakSec), MobileColors.WarmAmber)
                        TrendStat("Kalórie", if (totalCalories > 0) "$totalCalories kcal" else "--", MobileColors.HeartRed)
                        TrendStat(
                            "HR Rec.",
                            avgRecovery?.let { "-$it/m" } ?: "--",
                            MobileColors.ElectricCyan
                        )
                    }
                }
            }

            item {
                TrendCard(title = "VÝVOJ RÝCHLOSTI ŠVIHU (MAX & PRIEMER)") {
                    MultiSeriesTrendChart(
                        sessions = chronological,
                        primarySeries = chronological.map { it.maxSwingSpeedKmh },
                        secondarySeries = chronological.map { it.avgSwingSpeedKmh },
                        primaryLabel = "Max km/h",
                        secondaryLabel = "Priemer km/h",
                        primaryColor = MobileColors.NeonLime,
                        secondaryColor = MobileColors.ElectricCyan,
                        unitSuffix = " km/h"
                    )
                }
            }

            item {
                TrendCard(title = "VÝVOJ FOREHAND POMERU (%) & PRIEMERNÉHO TEPU") {
                    MultiSeriesTrendChart(
                        sessions = chronological,
                        primarySeries = chronological.map { s ->
                            val tot = s.totalShots.coerceAtLeast(1)
                            (s.forehandCount * 100f / tot)
                        },
                        secondarySeries = chronological.map { it.avgHeartRateBpm.toFloat() },
                        primaryLabel = "FH %",
                        secondaryLabel = "Avg BPM",
                        primaryColor = MobileColors.NeonLime,
                        secondaryColor = MobileColors.HeartRed,
                        unitSuffix = ""
                    )
                }
            }
        }
    }
}

@Composable
private fun MultiSeriesTrendChart(
    sessions: List<MobileSessionEntity>,
    primarySeries: List<Float>,
    secondarySeries: List<Float>,
    primaryLabel: String,
    secondaryLabel: String,
    primaryColor: Color,
    secondaryColor: Color,
    unitSuffix: String
) {
    if (sessions.size < 2) {
        Text(
            text = "Pridaj aspoň 2 zápasy pre zobrazenie trendovej krivky. Posledný: $primaryLabel = ${String.format(Locale.US, "%.0f", primarySeries.lastOrNull() ?: 0f)}$unitSuffix.",
            color = MobileColors.TextSecondary,
            fontSize = 12.sp
        )
        return
    }

    val allValues = (primarySeries + secondarySeries).filter { it > 0f }
    val maxVal = (allValues.maxOrNull() ?: 100f) * 1.1f
    val minVal = ((allValues.minOrNull() ?: 0f) * 0.85f).coerceAtLeast(0f)
    val range = (maxVal - minVal).coerceAtLeast(10f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "$primaryLabel: ${String.format(Locale.US, "%.0f", primarySeries.last())}$unitSuffix",
                color = primaryColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "$secondaryLabel: ${String.format(Locale.US, "%.0f", secondarySeries.last())}$unitSuffix",
                color = secondaryColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(145.dp)
        ) {
            val padX = 16f
            val padY = 14f
            val chartW = size.width - padX * 2
            val chartH = size.height - padY * 2

            for (step in 0..2) {
                val y = padY + chartH * step / 2f
                drawLine(MobileColors.Divider, Offset(padX, y), Offset(size.width - padX, y), 1.5f)
            }

            fun drawSeries(values: List<Float>, color: Color) {
                val path = Path()
                values.forEachIndexed { idx, v ->
                    val x = padX + (idx.toFloat() / (values.size - 1)) * chartW
                    val normY = ((v - minVal) / range).coerceIn(0f, 1f)
                    val y = padY + chartH * (1f - normY)
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    drawCircle(color = color, radius = 5.5f, center = Offset(x, y))
                }
                drawPath(path = path, color = color, style = Stroke(width = 3.5f))
            }

            drawSeries(secondarySeries, secondaryColor)
            drawSeries(primarySeries, primaryColor)
        }
    }
}

@Composable
private fun TrendCard(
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

@Composable
private fun TrendStat(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = value, color = color, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = label, color = MobileColors.TextSecondary, fontSize = 11.sp)
    }
}
