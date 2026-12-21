package com.badminton.wear.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Text
import com.badminton.wear.R
import com.badminton.wear.dsp.ShotType
import com.badminton.wear.service.ActiveWorkoutState
import com.badminton.wear.ui.theme.BadmintonColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Court-ready Active Workout Screen optimized for Google Pixel Watch 3 (456x456 round LTPO AMOLED)
 * with pure black (#000000) background, 1 Hz Ambient/AOD layout, and 2-second hold Touch Lock.
 */
@Composable
fun ActiveWorkoutScreen(
    state: ActiveWorkoutState,
    isAmbient: Boolean,
    onTogglePause: () -> Unit,
    onStopWorkout: () -> Unit
) {
    // Start locked by default on court to avoid accidental touch during play
    var isTouchLocked by remember { mutableStateOf(true) }

    val primaryText = if (isAmbient) BadmintonColors.AmbientText else BadmintonColors.TextPrimary
    val accentColor = if (isAmbient) BadmintonColors.AmbientText else BadmintonColors.NeonLime
    val backhandColor = if (isAmbient) BadmintonColors.AmbientText else BadmintonColors.ElectricCyan

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BadmintonColors.PureBlack)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar: Elapsed time + Heart Rate
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatElapsedTime(state.elapsedSeconds),
                    color = primaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = if (state.heartRateBpm > 0) "♥ ${state.heartRateBpm}" else "♥ --",
                    color = if (isAmbient) BadmintonColors.AmbientText else BadmintonColors.HeartRed,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Centerpiece: Last Shot readout (e.g. FH OVERHEAD • 142 km/h)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val lastShot = state.lastShot
                if (state.isOnBreak) {
                    Text(
                        text = stringResource(if (state.isPaused) R.string.break_paused else R.string.break_water),
                        color = if (isAmbient) BadmintonColors.AmbientText else BadmintonColors.WarmAmber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.6.sp
                    )
                    Text(
                        text = formatElapsedTime(state.currentBreakSeconds),
                        color = primaryText,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black
                    )
                    if (!isAmbient) {
                        val playSec = (state.elapsedSeconds - state.totalBreakSeconds).coerceAtLeast(0L)
                        Text(
                            text = stringResource(R.string.play_and_breaks_fmt, formatElapsedTime(playSec), state.breakCount),
                            color = BadmintonColors.TextSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                } else if (lastShot != null) {
                    val shotColor = if (isAmbient) {
                        BadmintonColors.AmbientText
                    } else if (lastShot.shotType == ShotType.FOREHAND) {
                        BadmintonColors.NeonLime
                    } else {
                        BadmintonColors.ElectricCyan
                    }
                    Text(
                        text = lastShot.detailedLabel(),
                        color = shotColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = String.format(Locale.US, "%.0f km/h", lastShot.swingSpeedKmh),
                        color = primaryText,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black
                    )
                    if (!isAmbient) {
                        val badgeSuffix = when {
                            lastShot.measurementQuality < 0.6f -> stringResource(R.string.badge_strap)
                            lastShot.wasSensorClipped -> stringResource(R.string.badge_recon)
                            else -> ""
                        }
                        Text(
                            text = stringResource(
                                R.string.est_shuttle_fmt,
                                lastShot.estimatedShuttleSpeedKmh,
                                badgeSuffix
                            ),
                            color = if (lastShot.measurementQuality < 0.6f) BadmintonColors.WarmAmber else BadmintonColors.TextSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    Text(
                        text = when {
                            state.isPaused -> stringResource(R.string.status_paused)
                            state.isGyroCalibrated -> stringResource(R.string.status_ready_cal)
                            else -> stringResource(R.string.status_ready)
                        },
                        color = accentColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "-- km/h",
                        color = primaryText,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Black
                    )
                    if (!isAmbient && state.isDebugCsvActive) {
                        Text(
                            text = "CSV REC • ${state.fifoDiagnosticNote}",
                            color = BadmintonColors.WarmAmber,
                            fontSize = 9.sp
                        )
                    }
                }
            }

            // Middle metrics row: Total shots & FH / BH split
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetricBadge(label = stringResource(R.string.metric_shots), value = "${state.totalShots}", valueColor = primaryText)
                MetricBadge(label = stringResource(R.string.metric_fh), value = "${state.forehandCount}", valueColor = accentColor)
                MetricBadge(label = stringResource(R.string.metric_bh), value = "${state.backhandCount}", valueColor = backhandColor)
            }

            // Bottom controls (hidden in 1 Hz Ambient mode to preserve LTPO OLED & battery)
            if (isAmbient) {
                Text(
                    text = stringResource(if (isTouchLocked) R.string.ambient_locked else R.string.ambient_active),
                    color = BadmintonColors.AmbientText,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            } else if (isTouchLocked) {
                HoldToUnlockButton(
                    holdDurationMs = 2000L,
                    onUnlocked = { isTouchLocked = false }
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { isTouchLocked = true },
                        modifier = Modifier.size(38.dp),
                        colors = ButtonDefaults.secondaryButtonColors()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Lock screen",
                            tint = BadmintonColors.WarmAmber,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Button(
                        onClick = onTogglePause,
                        modifier = Modifier.size(42.dp),
                        colors = ButtonDefaults.primaryButtonColors()
                    ) {
                        Icon(
                            imageVector = if (state.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (state.isPaused) "Resume" else "Pause",
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Button(
                        onClick = onStopWorkout,
                        modifier = Modifier.size(38.dp),
                        colors = ButtonDefaults.buttonColors(
                            backgroundColor = BadmintonColors.HeartRed,
                            contentColor = BadmintonColors.TextPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = "Stop session",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricBadge(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            color = valueColor,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            color = BadmintonColors.TextSecondary,
            fontSize = 9.sp
        )
    }
}

/**
 * Water-Lock style 2-second continuous hold button to unlock court controls.
 */
@Composable
private fun HoldToUnlockButton(
    holdDurationMs: Long,
    onUnlocked: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxWidth(0.84f)
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(BadmintonColors.SurfaceDark)
            .border(1.dp, BadmintonColors.WarmAmber, RoundedCornerShape(18.dp))
            .pointerInput(holdDurationMs) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val holdJob = scope.launch {
                        val stepMs = 40L
                        var elapsed = 0L
                        while (elapsed < holdDurationMs) {
                            delay(stepMs)
                            elapsed += stepMs
                            progress = (elapsed.toFloat() / holdDurationMs).coerceIn(0f, 1f)
                        }
                        onUnlocked()
                        progress = 0f
                    }
                    waitForUpOrCancellation()
                    holdJob.cancel()
                    progress = 0f
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Live fill progress indicator
        if (progress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth(progress)
                    .fillMaxHeight()
                    .background(BadmintonColors.WarmAmber.copy(alpha = 0.45f))
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = BadmintonColors.WarmAmber,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(if (progress > 0f) R.string.unlocking else R.string.hold_to_unlock),
                color = BadmintonColors.TextPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        }
    }
}

fun formatElapsedTime(totalSeconds: Long): String {
    val hrs = totalSeconds / 3600
    val mins = (totalSeconds % 3600) / 60
    val secs = totalSeconds % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
