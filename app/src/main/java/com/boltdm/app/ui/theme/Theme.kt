package com.boltdm.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// BoltDM Adaptive Light & Dark Color Tokens
val AppleBlueLight = Color(0xFF007AFF)
val AppleBlueDark = Color(0xFF0A84FF)
val AppleGreenLight = Color(0xFF34C759)
val AppleGreenDark = Color(0xFF30D158)
val AppleOrangeLight = Color(0xFFFF9500)
val AppleOrangeDark = Color(0xFFFF9F0A)
val AppleRedLight = Color(0xFFFF3B30)
val AppleRedDark = Color(0xFFFF453A)
val AppleMusicPink = Color(0xFFFA2D48)
val AppleIndigo = Color(0xFF5856D6)

private val BoltLightScheme = lightColorScheme(
    primary = AppleBlueLight,
    onPrimary = Color.White,
    primaryContainer = Color(0x1C007AFF),     // --app-accent-soft
    onPrimaryContainer = AppleBlueLight,
    secondary = AppleGreenLight,
    onSecondary = Color.White,
    tertiary = AppleOrangeLight,
    background = Color(0xFFF2F2F7),           // --app-bg
    onBackground = Color(0xFF1C1C1E),         // --app-ink
    surface = Color(0xFFFFFFFF),              // --app-surface
    onSurface = Color(0xFF1C1C1E),
    surfaceVariant = Color(0xFFE8E8ED),       // --app-surface-2
    onSurfaceVariant = Color(0xFF636366),     // --app-ink-2
    error = AppleRedLight,
    onError = Color.White,
    outline = Color(0x1F3C3C43)               // --app-sep
)

private val BoltDarkScheme = darkColorScheme(
    primary = AppleBlueDark,
    onPrimary = Color.White,
    primaryContainer = Color(0x2E0A84FF),     // --app-accent-soft dark
    onPrimaryContainer = AppleBlueDark,
    secondary = AppleGreenDark,
    onSecondary = Color.Black,
    tertiary = AppleOrangeDark,
    background = Color(0xFF000000),           // --app-bg dark
    onBackground = Color(0xFFF5F5F7),         // --app-ink dark
    surface = Color(0xFF1C1C1E),              // --app-surface dark
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF2C2C2E),       // --app-surface-2 dark
    onSurfaceVariant = Color(0xFF98989F),     // --app-ink-2 dark
    error = AppleRedDark,
    onError = Color.White,
    outline = Color(0x1CFFFFFF)               // --app-sep dark
)

private val BoltTypography = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 31.sp,
        lineHeight = 35.sp,
        letterSpacing = (-0.9).sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.4).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.2).sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun BoltDmTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) BoltDarkScheme else BoltLightScheme,
        typography = BoltTypography,
        content = content
    )
}
