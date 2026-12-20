package com.badminton.wear.mobile.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.badminton.wear.mobile.data.db.MobileShotEntity
import com.badminton.wear.mobile.ui.theme.MobileColors
import java.util.Locale

/**
 * Displays swing speed (km/h) over the course of a match.
 * Green dots = Forehand, Cyan dots = Backhand, dashed horizontal line = match average,
 * vertical midpoint line = 1st half vs 2nd half (fatigue split).
 */
@Composable
fun ShotSpeedChart(
    shots: List<MobileShotEntity>,
    avgSpeedKmh: Float,
    modifier: Modifier = Modifier
) {
    if (shots.size < 2) {
        Text(
            text = "Pre graf rýchlosti sú potrebné aspoň 2 údery.",
            color = MobileColors.TextSecondary,
            fontSize = 12.sp
        )
        return
    }

    val maxSpeed = (shots.maxOf { it.swingSpeedKmh } * 1.1f).coerceAtLeast(60f)
    val minSpeed = (shots.minOf { it.swingSpeedKmh } * 0.85f).coerceAtLeast(0f)
    val range = (maxSpeed - minSpeed).coerceAtLeast(10f)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = String.format(Locale.US, "Max %.0f km/h", shots.maxOf { it.swingSpeedKmh }),
                color = MobileColors.TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = String.format(Locale.US, "Priemer %.0f km/h", avgSpeedKmh),
                color = MobileColors.WarmAmber,
                fontSize = 11.sp
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
        ) {
            val padX = 14f
            val padY = 16f
            val chartW = size.width - padX * 2
            val chartH = size.height - padY * 2

            // Grid lines (top, mid, bottom)
            val gridColor = MobileColors.Divider
            for (step in 0..2) {
                val y = padY + (chartH * step / 2f)
                drawLine(
                    color = gridColor,
                    start = Offset(padX, y),
                    end = Offset(size.width - padX, y),
                    strokeWidth = 1.5f
                )
            }

            // 1st half / 2nd half vertical divider
            val midX = padX + chartW * 0.5f
            drawLine(
                color = MobileColors.TextSecondary.copy(alpha = 0.35f),
                start = Offset(midX, padY),
                end = Offset(midX, size.height - padY),
                strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
            )

            // Average speed horizontal dashed line
            val avgY = padY + chartH * (1f - ((avgSpeedKmh - minSpeed) / range).coerceIn(0f, 1f))
            drawLine(
                color = MobileColors.WarmAmber.copy(alpha = 0.8f),
                start = Offset(padX, avgY),
                end = Offset(size.width - padX, avgY),
                strokeWidth = 2.5f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
            )

            // Polyline connecting shots
            val path = Path()
            val points = shots.mapIndexed { idx, shot ->
                val x = padX + (idx.toFloat() / (shots.size - 1)) * chartW
                val normY = ((shot.swingSpeedKmh - minSpeed) / range).coerceIn(0f, 1f)
                val y = padY + chartH * (1f - normY)
                Offset(x, y)
            }

            points.forEachIndexed { idx, pt ->
                if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
            }

            drawPath(
                path = path,
                color = Color.White.copy(alpha = 0.35f),
                style = Stroke(width = 3f)
            )

            // Individual shot dots color-coded by Forehand / Backhand + vertical water-break markers (>= 45s gap)
            for (idx in 1 until shots.size) {
                val gapMs = shots[idx].elapsedSessionMs - shots[idx - 1].elapsedSessionMs
                if (gapMs >= 45_000L) {
                    val breakX = (points[idx - 1].x + points[idx].x) * 0.5f
                    drawLine(
                        color = MobileColors.WarmAmber.copy(alpha = 0.7f),
                        start = Offset(breakX, padY),
                        end = Offset(breakX, size.height - padY),
                        strokeWidth = 3f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                    )
                }
            }

            points.forEachIndexed { idx, pt ->
                val isForehand = shots[idx].shotType == "FOREHAND"
                drawCircle(
                    color = if (isForehand) MobileColors.NeonLime else MobileColors.ElectricCyan,
                    radius = 5.5f,
                    center = pt
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(MobileColors.NeonLime)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Forehand", color = MobileColors.TextSecondary, fontSize = 11.sp)
                Spacer(modifier = Modifier.width(12.dp))
                LegendDot(MobileColors.ElectricCyan)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Backhand", color = MobileColors.TextSecondary, fontSize = 11.sp)
            }
            Text(
                text = "1. polčas | 2. polčas",
                color = MobileColors.TextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color) {
    Canvas(modifier = Modifier.size(8.dp)) {
        drawCircle(color = color)
    }
}
