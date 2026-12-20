package com.badminton.wear.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.MaterialTheme

object BadmintonColors {
    val PureBlack = Color(0xFF000000)
    val SurfaceDark = Color(0xFF141414)
    val NeonLime = Color(0xFFC6FF00)       // Primary accent / Forehand / New record
    val ElectricCyan = Color(0xFF00E5FF)   // Backhand accent
    val WarmAmber = Color(0xFFFFB300)      // Warnings / Lock / Crown elbow hint
    val HeartRed = Color(0xFFFF4D6D)       // Heart rate & Stop button
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFB0B8C1)
    val AmbientText = Color(0xFFD0D0D0)
}

private val WearColorPalette = Colors(
    primary = BadmintonColors.NeonLime,
    primaryVariant = Color(0xFF9ECC00),
    secondary = BadmintonColors.ElectricCyan,
    secondaryVariant = Color(0xFF00B2CC),
    background = BadmintonColors.PureBlack,
    surface = BadmintonColors.SurfaceDark,
    error = BadmintonColors.HeartRed,
    onPrimary = BadmintonColors.PureBlack,
    onSecondary = BadmintonColors.PureBlack,
    onBackground = BadmintonColors.TextPrimary,
    onSurface = BadmintonColors.TextPrimary,
    onSurfaceVariant = BadmintonColors.TextSecondary,
    onError = BadmintonColors.TextPrimary
)

@Composable
fun BadmintonTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colors = WearColorPalette,
        content = content
    )
}
