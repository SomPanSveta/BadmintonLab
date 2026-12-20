package com.badminton.wear.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MobileColors {
    val Background = Color(0xFF0B0F14)
    val Surface = Color(0xFF141B24)
    val SurfaceElevated = Color(0xFF1C2532)
    val NeonLime = Color(0xFFC6FF00)
    val ElectricCyan = Color(0xFF00E5FF)
    val WarmAmber = Color(0xFFFFB300)
    val HeartRed = Color(0xFFFF4D6D)
    val TextPrimary = Color(0xFFF5F7FA)
    val TextSecondary = Color(0xFF94A3B8)
    val Divider = Color(0xFF263244)
}

private val MobileDarkScheme = darkColorScheme(
    primary = MobileColors.NeonLime,
    onPrimary = Color(0xFF0A0E12),
    secondary = MobileColors.ElectricCyan,
    onSecondary = Color(0xFF0A0E12),
    tertiary = MobileColors.WarmAmber,
    background = MobileColors.Background,
    onBackground = MobileColors.TextPrimary,
    surface = MobileColors.Surface,
    onSurface = MobileColors.TextPrimary,
    surfaceVariant = MobileColors.SurfaceElevated,
    onSurfaceVariant = MobileColors.TextSecondary,
    error = MobileColors.HeartRed
)

@Composable
fun BadmintonMobileTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MobileDarkScheme,
        content = content
    )
}
