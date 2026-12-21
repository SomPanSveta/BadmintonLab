package com.badminton.wear.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.badminton.wear.R
import com.badminton.wear.service.ImuSensorProbe
import com.badminton.wear.ui.theme.BadmintonColors
import java.util.Locale

/**
 * Hardware diagnostic screen for Pixel Watch 3 (and any Wear OS watch) displaying
 * exact minDelay (max Hz), maximumRange, resolution, and FIFO buffer depth.
 */
@Composable
fun SensorInfoScreen() {
    val context = LocalContext.current
    val sensors = remember { ImuSensorProbe.probeAll(context) }
    val listState = rememberScalingLazyListState()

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
                        text = stringResource(R.string.sensor_info_title),
                        color = BadmintonColors.ElectricCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            items(sensors) { info ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .background(BadmintonColors.SurfaceDark, RoundedCornerShape(14.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = info.displayName,
                        color = if (info.available) BadmintonColors.NeonLime else BadmintonColors.HeartRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (!info.available) {
                        Text(
                            text = stringResource(R.string.sensor_unavailable),
                            color = BadmintonColors.TextSecondary,
                            fontSize = 10.sp
                        )
                    } else {
                        Text(
                            text = info.hardwareName,
                            color = BadmintonColors.TextSecondary,
                            fontSize = 9.sp,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "minDelay: ${info.minDelayUs} µs (max ${String.format(Locale.US, "%.0f", info.maxHz)} Hz)",
                            color = BadmintonColors.TextPrimary,
                            fontSize = 10.sp
                        )
                        Text(
                            text = "Range: ${info.formattedRange}",
                            color = BadmintonColors.TextPrimary,
                            fontSize = 10.sp
                        )
                        Text(
                            text = "Res: ${String.format(Locale.US, "%.5f", info.resolution)}",
                            color = BadmintonColors.TextSecondary,
                            fontSize = 10.sp
                        )
                        Text(
                            text = "FIFO Max: ${info.fifoMaxEventCount} (Res: ${info.fifoReservedEventCount})",
                            color = if (info.fifoMaxEventCount >= 150) BadmintonColors.ElectricCyan else BadmintonColors.WarmAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
