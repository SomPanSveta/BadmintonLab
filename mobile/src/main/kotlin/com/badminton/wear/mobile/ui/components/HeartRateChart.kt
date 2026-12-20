package com.badminton.wear.mobile.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.badminton.wear.dsp.RestBreakInterval
import com.badminton.wear.mobile.data.db.MobileHeartRateSampleEntity
import com.badminton.wear.mobile.ui.theme.MobileColors

/**
 * Renders heart rate (BPM) over session duration with shaded amber bands for rest/water breaks
 * so HR recovery during breaks is immediately visible.
 */
@Composable
fun HeartRateChart(
    samples: List<MobileHeartRateSampleEntity>,
    breaks: List<RestBreakInterval>,
    totalDurationMs: Long,
    modifier: Modifier = Modifier
) {
    val valid = samples.filter { it.bpm > 0 }
    if (valid.size < 2) {
        Text(
            text = "Pre graf tepu sú potrebné aspoň 2 vzorky tepu z hodiniek.",
            color = MobileColors.TextSecondary,
            fontSize = 12.sp
        )
        return
    }

    val maxBpm = (valid.maxOf { it.bpm } + 8).coerceAtLeast(140)
    val minBpm = (valid.minOf { it.bpm } - 10).coerceAtLeast(50)
    val bpmRange = (maxBpm - minBpm).coerceAtLeast(20).toFloat()
    val maxTimeMs = maxOf(totalDurationMs, valid.last().elapsedSessionMs, 1_000L).toFloat()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Max ${valid.maxOf { it.bpm }} bpm", color = MobileColors.HeartRed, fontSize = 11.sp)
            Text("Min ${valid.minOf { it.bpm }} bpm", color = MobileColors.TextSecondary, fontSize = 11.sp)
        }

        Spacer(modifier = Modifier.height(6.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(145.dp)
        ) {
            val padX = 12f
            val padY = 12f
            val chartW = size.width - padX * 2
            val chartH = size.height - padY * 2

            // Shaded rest/water break bands
            for (brk in breaks) {
                val x1 = padX + (brk.startElapsedMs / maxTimeMs).coerceIn(0f, 1f) * chartW
                val x2 = padX + (brk.endElapsedMs / maxTimeMs).coerceIn(0f, 1f) * chartW
                if (x2 > x1) {
                    drawRect(
                        color = MobileColors.WarmAmber.copy(alpha = 0.16f),
                        topLeft = Offset(x1, padY),
                        size = Size(x2 - x1, chartH)
                    )
                }
            }

            // Horizontal grid lines
            for (step in 0..2) {
                val y = padY + (chartH * step / 2f)
                drawLine(
                    color = MobileColors.Divider,
                    start = Offset(padX, y),
                    end = Offset(size.width - padX, y),
                    strokeWidth = 1.5f
                )
            }

            val linePath = Path()
            val fillPath = Path()
            valid.forEachIndexed { idx, sample ->
                val x = padX + (sample.elapsedSessionMs / maxTimeMs).coerceIn(0f, 1f) * chartW
                val normY = ((sample.bpm - minBpm) / bpmRange).coerceIn(0f, 1f)
                val y = padY + chartH * (1f - normY)
                if (idx == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, padY + chartH)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
                if (idx == valid.lastIndex) {
                    fillPath.lineTo(x, padY + chartH)
                    fillPath.close()
                }
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        MobileColors.HeartRed.copy(alpha = 0.32f),
                        MobileColors.HeartRed.copy(alpha = 0.02f)
                    ),
                    startY = padY,
                    endY = padY + chartH
                )
            )
            drawPath(
                path = linePath,
                color = MobileColors.HeartRed,
                style = Stroke(width = 3.5f)
            )
        }

        if (breaks.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Jantárové pásy = prestávky na pitie vody / oddych",
                color = MobileColors.WarmAmber,
                fontSize = 10.sp
            )
        }
    }
}
