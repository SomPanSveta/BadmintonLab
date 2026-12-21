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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Switch
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.ToggleChip
import com.badminton.wear.R
import com.badminton.wear.data.preferences.UserSettings
import com.badminton.wear.data.preferences.UserSettingsRepository
import com.badminton.wear.dsp.CoordinateNormalizer
import com.badminton.wear.dsp.CrownOrientation
import com.badminton.wear.dsp.RacketHand
import com.badminton.wear.dsp.ShuttleType
import com.badminton.wear.ui.theme.BadmintonColors
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun OnboardingSettingsScreen(
    settingsRepository: UserSettingsRepository,
    lastSessionId: Long?,
    onStartWorkout: () -> Unit,
    onOpenSensorInfo: () -> Unit,
    onOpenLastSummary: (Long) -> Unit
) {
    val settings by settingsRepository.settingsFlow.collectAsStateWithLifecycle(initialValue = UserSettings())
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()

    val isElbowRecommended = CoordinateNormalizer.isCrownFacingElbow(
        settings.racketHand,
        settings.crownOrientation
    )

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
                        text = stringResource(R.string.header_title),
                        color = BadmintonColors.NeonLime,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Primary Start Match CTA
            item {
                val handLabel = stringResource(
                    if (settings.racketHand == RacketHand.RIGHT) R.string.hand_right else R.string.hand_left
                )
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch { settingsRepository.setOnboardingCompleted(true) }
                        onStartWorkout()
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.start_match),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    },
                    secondaryLabel = {
                        Text(
                            text = "$handLabel • r=${String.format(Locale.US, "%.2fm", settings.sweetSpotRadiusMeters)}",
                            fontSize = 10.sp
                        )
                    },
                    icon = {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.start_match)
                        )
                    },
                    colors = ChipDefaults.primaryChipColors()
                )
            }

            // Last Session Summary shortcut if available
            if (lastSessionId != null) {
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onOpenLastSummary(lastSessionId) },
                        label = { Text(stringResource(R.string.last_match_summary), fontSize = 13.sp) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            }

            item {
                ListHeader {
                    Text(stringResource(R.string.section_calibration), fontSize = 11.sp, color = BadmintonColors.TextSecondary)
                }
            }

            // Racket Hand selector (wear on dominant hand)
            item {
                val handLabel = stringResource(
                    if (settings.racketHand == RacketHand.RIGHT) R.string.hand_right else R.string.hand_left
                )
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val next = if (settings.racketHand == RacketHand.RIGHT) {
                            RacketHand.LEFT
                        } else {
                            RacketHand.RIGHT
                        }
                        scope.launch { settingsRepository.setRacketHand(next, autoSelectRecommendedCrown = true) }
                    },
                    label = { Text(stringResource(R.string.racket_hand_fmt, handLabel), fontSize = 13.sp) },
                    secondaryLabel = { Text(stringResource(R.string.racket_hand_hint), fontSize = 10.sp) },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }

            // Crown Orientation selector
            item {
                val crownLabel = stringResource(
                    if (settings.crownOrientation == CrownOrientation.CROWN_RIGHT) R.string.crown_right else R.string.crown_left
                )
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val next = if (settings.crownOrientation == CrownOrientation.CROWN_RIGHT) {
                            CrownOrientation.CROWN_LEFT
                        } else {
                            CrownOrientation.CROWN_RIGHT
                        }
                        scope.launch { settingsRepository.setCrownOrientation(next) }
                    },
                    label = { Text(crownLabel, fontSize = 13.sp) },
                    secondaryLabel = {
                        Text(
                            text = stringResource(if (isElbowRecommended) R.string.crown_elbow_ok else R.string.crown_hand_warn),
                            color = if (isElbowRecommended) BadmintonColors.NeonLime else BadmintonColors.WarmAmber,
                            fontSize = 10.sp
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }

            // Pixel Watch 3 / Wear OS 7 Crown Orientation Hint Card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .background(BadmintonColors.SurfaceDark, RoundedCornerShape(14.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.crown_tip_title),
                        color = BadmintonColors.WarmAmber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.crown_tip_body),
                        color = BadmintonColors.TextSecondary,
                        fontSize = 10.sp
                    )
                }
            }

            // Sweet-Spot Radius Stepper (default 0.58 m)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .background(BadmintonColors.SurfaceDark, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.sweet_spot_radius),
                        color = BadmintonColors.TextSecondary,
                        fontSize = 10.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    settingsRepository.setSweetSpotRadius(settings.sweetSpotRadiusMeters - 0.02f)
                                }
                            },
                            modifier = Modifier.size(32.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Decrease radius", modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = String.format(Locale.US, "%.2f m", settings.sweetSpotRadiusMeters),
                            color = BadmintonColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    settingsRepository.setSweetSpotRadius(settings.sweetSpotRadiusMeters + 0.02f)
                                }
                            },
                            modifier = Modifier.size(32.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Increase radius", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Shuttle Type selector (FEATHER vs NYLON)
            item {
                val shuttleLabel = stringResource(
                    if (settings.shuttleType == ShuttleType.FEATHER) R.string.shuttle_feather else R.string.shuttle_nylon
                )
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val next = if (settings.shuttleType == ShuttleType.FEATHER) {
                            ShuttleType.NYLON
                        } else {
                            ShuttleType.FEATHER
                        }
                        scope.launch { settingsRepository.setShuttleType(next) }
                    },
                    label = { Text(stringResource(R.string.shuttle_fmt, shuttleLabel), fontSize = 13.sp) },
                    secondaryLabel = { Text(stringResource(R.string.shuttle_hint), fontSize = 10.sp) },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }

            // String Tension Stepper (18..32 lbs)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .background(BadmintonColors.SurfaceDark, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.string_tension),
                        color = BadmintonColors.TextSecondary,
                        fontSize = 10.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    settingsRepository.setStringTensionLbs(settings.stringTensionLbs - 1f)
                                }
                            },
                            modifier = Modifier.size(32.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Decrease tension", modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = String.format(Locale.US, "%.0f lbs", settings.stringTensionLbs),
                            color = BadmintonColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    settingsRepository.setStringTensionLbs(settings.stringTensionLbs + 1f)
                                }
                            },
                            modifier = Modifier.size(32.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Increase tension", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            item {
                ListHeader {
                    Text(stringResource(R.string.section_debug), fontSize = 11.sp, color = BadmintonColors.TextSecondary)
                }
            }

            // Raw IMU CSV Recording toggle
            item {
                ToggleChip(
                    modifier = Modifier.fillMaxWidth(),
                    checked = settings.debugCsvEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { settingsRepository.setDebugCsvEnabled(enabled) }
                    },
                    label = { Text(stringResource(R.string.raw_csv_title), fontSize = 13.sp) },
                    secondaryLabel = { Text(stringResource(R.string.raw_csv_hint), fontSize = 10.sp) },
                    toggleControl = {
                        Switch(checked = settings.debugCsvEnabled, onCheckedChange = null)
                    }
                )
            }

            // Pixel Watch 3 Sensor Hardware Probe screen
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenSensorInfo,
                    label = { Text(stringResource(R.string.sensor_probe_title), fontSize = 13.sp) },
                    secondaryLabel = { Text(stringResource(R.string.sensor_probe_hint), fontSize = 10.sp) },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }
        }
    }
}
