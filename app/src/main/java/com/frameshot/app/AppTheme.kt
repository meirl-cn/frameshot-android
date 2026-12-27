package com.frameshot.app

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val LightColors = lightColorScheme(
    primary = Color(0xFF2452AA),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD5E4FF),
    onPrimaryContainer = Color(0xFF112E60),
    inversePrimary = Color(0xFFABC7FF),
    secondary = Color(0xFF536887),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0EBFA),
    onSecondaryContainer = Color(0xFF1B3458),
    tertiary = Color(0xFF665599),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEAE4FF),
    onTertiaryContainer = Color(0xFF2F205B),
    background = Color(0xFFF6F7F8),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFFAFAFB),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE9EBEE),
    onSurfaceVariant = Color(0xFF5E656F),
    surfaceTint = Color(0xFF2452AA),
    inverseSurface = Color(0xFF253A5B),
    inverseOnSurface = Color(0xFFF1F6FF),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF777E88),
    outlineVariant = Color(0xFFD7DBE1),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F2F4),
    surfaceContainerHigh = Color(0xFFE8EAEE),
    surfaceContainerHighest = Color(0xFFDFE2E7),
    surfaceContainerLow = Color(0xFFFAFAFB),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE3E6EA),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB4CFFF),
    onPrimary = Color(0xFF102653),
    primaryContainer = Color(0xFF314A78),
    onPrimaryContainer = Color(0xFFDCE9FF),
    inversePrimary = Color(0xFF2452AA),
    secondary = Color(0xFFBACDE8),
    onSecondary = Color(0xFF233853),
    secondaryContainer = Color(0xFF2D415F),
    onSecondaryContainer = Color(0xFFE2ECFF),
    tertiary = Color(0xFFD1BEFF),
    onTertiary = Color(0xFF3A2A61),
    tertiaryContainer = Color(0xFF46366D),
    onTertiaryContainer = Color(0xFFECE3FF),
    background = Color(0xFF141517),
    onBackground = Color(0xFFF1F2F4),
    surface = Color(0xFF191A1D),
    onSurface = Color(0xFFF1F2F4),
    surfaceVariant = Color(0xFF282A2E),
    onSurfaceVariant = Color(0xFFB0B5BD),
    surfaceTint = Color(0xFFB4CFFF),
    inverseSurface = Color(0xFFEDF4FF),
    inverseOnSurface = Color(0xFF20324D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8C929B),
    outlineVariant = Color(0xFF3B3E44),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF36393E),
    surfaceContainer = Color(0xFF202226),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF303338),
    surfaceContainerLow = Color(0xFF1B1C20),
    surfaceContainerLowest = Color(0xFF101113),
    surfaceDim = Color(0xFF111214),
)

private val FrameShotTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = 0.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
)

private val FrameShotShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(32.dp),
)

internal fun frameShotColorScheme(context: Context, dark: Boolean, dynamicColor: Boolean): ColorScheme {
    if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    return if (dark) DarkColors else LightColors
}

@Composable
fun FrameShotTheme(settings: UserSettings, content: @Composable () -> Unit) {
    val darkTheme = when (settings.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colorScheme = frameShotColorScheme(LocalContext.current, darkTheme, settings.dynamicColor)
    CompositionLocalProvider(LocalContentColor provides colorScheme.onSurface) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FrameShotTypography,
            shapes = FrameShotShapes,
            content = content,
        )
    }
}
