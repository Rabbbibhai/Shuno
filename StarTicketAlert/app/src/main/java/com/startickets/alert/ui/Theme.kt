package com.startickets.alert.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Palette {
    val Black = Color(0xFF07090B)
    val Graphite = Color(0xFF0B0D10)
    val Surface = Color(0xFF14181D)
    val SurfaceHigh = Color(0xFF1C2229)
    val Outline = Color(0xFF2A333C)
    val Cyan = Color(0xFF00E5FF)
    val ElectricBlue = Color(0xFF4D8DFF)
    val Green = Color(0xFF00E676)
    val Amber = Color(0xFFFFB300)
    val Muted = Color(0xFF9AA7B2)
    val Text = Color(0xFFE8EEF2)
}

private val Scheme = darkColorScheme(
    primary = Palette.Cyan,
    onPrimary = Color(0xFF00252E),
    secondary = Palette.ElectricBlue,
    background = Palette.Graphite,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.SurfaceHigh,
    onSurfaceVariant = Palette.Muted,
    outline = Palette.Outline,
    error = Color(0xFFFF6B6B),
)

private val Sans = FontFamily.SansSerif

private val Typo = Typography(
    headlineLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Black, fontSize = 34.sp, letterSpacing = 1.sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.4.sp),
)

private val Round = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
)

@Composable
fun StarTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Typo, shapes = Round, content = content)
}
