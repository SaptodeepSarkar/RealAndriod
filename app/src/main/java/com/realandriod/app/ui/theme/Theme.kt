package com.realandriod.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Ink0 = Color(0xFF05070A)
val Ink1 = Color(0xFF090C11)
val Ink2 = Color(0xFF11161D)
val Hair = Color(0xFF232A33)
val Text1 = Color(0xFFEEF3F7)
val Text2 = Color(0xFFA4AFBB)
val Text3 = Color(0xFF6C7885)
val Accent = Color(0xFF62D0FF)
val AccentInk = Color(0xFF04141C)
val Good = Color(0xFF6FD6A8)
val Warn = Color(0xFFE6C36A)
val Bad = Color(0xFFFF8F8F)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = AccentInk,
    primaryContainer = Color(0xFF0E3A4A),
    onPrimaryContainer = Text1,
    secondary = Text2,
    onSecondary = Ink0,
    background = Ink0,
    onBackground = Text1,
    surface = Ink1,
    onSurface = Text1,
    surfaceVariant = Ink2,
    onSurfaceVariant = Text2,
    outline = Hair,
    error = Bad,
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
    ),
)

@Composable
fun RealAndriodTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = AppTypography,
        content = content,
    )
}
