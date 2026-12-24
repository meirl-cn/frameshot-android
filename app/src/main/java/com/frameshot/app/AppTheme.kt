package com.frameshot.app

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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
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
    background = Color(0xFFF2F7FF),
    onBackground = Color(0xFF162641),
    surface = Color(0xFFF7FAFF),
    onSurface = Color(0xFF162641),
    surfaceVariant = Color(0xFFE1E9FA),
    onSurfaceVariant = Color(0xFF475B78),
    surfaceTint = Color(0xFF2452AA),
    inverseSurface = Color(0xFF253A5B),
    inverseOnSurface = Color(0xFFF1F6FF),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF647898),
    outlineVariant = Color(0xFFC4D2EB),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF8FBFF),
    surfaceContainer = Color(0xFFEAF2FF),
    surfaceContainerHigh = Color(0xFFE2ECFC),
    surfaceContainerHighest = Color(0xFFD7E5FA),
    surfaceContainerLow = Color(0xFFF1F7FF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFCEDDF3),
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
    background = Color(0xFF10172A),
    onBackground = Color(0xFFF0F5FF),
    surface = Color(0xFF172137),
    onSurface = Color(0xFFF0F5FF),
    surfaceVariant = Color(0xFF263652),
    onSurfaceVariant = Color(0xFFC0CFE7),
    surfaceTint = Color(0xFFB4CFFF),
    inverseSurface = Color(0xFFEDF4FF),
    inverseOnSurface = Color(0xFF20324D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8C9FBD),
    outlineVariant = Color(0xFF425573),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF384D73),
    surfaceContainer = Color(0xFF253452),
    surfaceContainerHigh = Color(0xFF2D3E5D),
    surfaceContainerHighest = Color(0xFF394C70),
    surfaceContainerLow = Color(0xFF1D2A45),
    surfaceContainerLowest = Color(0xFF0E172B),
    surfaceDim = Color(0xFF10172A),
)

private val FrameShotTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.15).sp,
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
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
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
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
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

@Immutable
internal data class FrameShotPalette(
    val backgroundGradient: List<Color>,
    val surfaceElevated: Color,
    val surfaceMuted: Color,
    val hairline: Color,
    val heroGradient: List<Color>,
    val heroGlowPrimary: Color,
    val heroGlowSecondary: Color,
    val heroBorder: Color,
    val onHero: Color,
    val shadow: Color,
    val brandGradient: List<Color>,
    val brandForeground: Color,
    val iconWell: Color,
)

private val LightFrameShotPalette = FrameShotPalette(
    backgroundGradient = listOf(
        Color(0xFFF5FAFF),
        Color(0xFFE2EDFF),
        Color(0xFFEAE9FC),
    ),
    surfaceElevated = Color(0xFFFFFFFF),
    surfaceMuted = Color(0xFFE5EDFC),
    hairline = Color(0xFFCEDCF3),
    heroGradient = listOf(
        Color(0xFFD9E9FF),
        Color(0xFFF2E9FF),
        Color(0xFFDDF5FA),
    ),
    heroGlowPrimary = Color(0xFFACC8FD),
    heroGlowSecondary = Color(0xFFB9ADF9),
    heroBorder = Color(0xB3FFFFFF),
    onHero = Color(0xFF152D56),
    shadow = Color(0xFF405C8D),
    brandGradient = listOf(
        Color(0xFF2B55A9),
        Color(0xFF728DE0),
    ),
    brandForeground = Color(0xFFFFFFFF),
    iconWell = Color(0xFFE0EAFF),
)

private val DarkFrameShotPalette = FrameShotPalette(
    backgroundGradient = listOf(
        Color(0xFF10172A),
        Color(0xFF1C2741),
        Color(0xFF17172E),
    ),
    surfaceElevated = Color(0xFF1A2840),
    surfaceMuted = Color(0xFF27344E),
    hairline = Color(0xFF3E5374),
    heroGradient = listOf(
        Color(0xFF253851),
        Color(0xFF33294F),
        Color(0xFF244050),
    ),
    heroGlowPrimary = Color(0xFF4F7FB9),
    heroGlowSecondary = Color(0xFF655294),
    heroBorder = Color(0x33FFFFFF),
    onHero = Color(0xFFF0F5FF),
    shadow = Color(0xFF000000),
    brandGradient = listOf(
        Color(0xFFABCAFF),
        Color(0xFF7D8ED7),
    ),
    brandForeground = Color(0xFF152749),
    iconWell = Color(0xFF29406A),
)

internal val LocalFrameShotPalette = staticCompositionLocalOf { LightFrameShotPalette }

private fun dynamicPalette(scheme: ColorScheme, dark: Boolean): FrameShotPalette {
    val base = if (dark) DarkFrameShotPalette else LightFrameShotPalette
    val lightAnchor = if (dark) scheme.surfaceContainerHigh else Color.White
    val midAnchor = if (dark) scheme.surfaceContainer else Color.White

    return base.copy(
        backgroundGradient = listOf(
            lerp(scheme.background, scheme.primaryContainer, if (dark) 0.06f else 0.12f),
            scheme.background,
            lerp(scheme.background, scheme.tertiaryContainer, if (dark) 0.04f else 0.08f),
        ),
        surfaceElevated = if (dark) scheme.surfaceContainerLow else scheme.surfaceContainerLowest,
        surfaceMuted = scheme.surfaceContainerHigh,
        hairline = scheme.outlineVariant.copy(alpha = if (dark) 0.72f else 0.8f),
        heroGradient = listOf(
            lerp(lightAnchor, scheme.primaryContainer, if (dark) 0.62f else 0.58f),
            lerp(midAnchor, scheme.tertiaryContainer, if (dark) 0.42f else 0.48f),
            lerp(lightAnchor, scheme.secondaryContainer, if (dark) 0.68f else 0.72f),
        ),
        heroGlowPrimary = scheme.primaryContainer,
        heroGlowSecondary = scheme.tertiaryContainer,
        heroBorder = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.66f),
        onHero = scheme.onSurface,
        shadow = if (dark) Color.Black else scheme.primary.copy(alpha = 0.78f),
        brandGradient = listOf(
            scheme.primary,
            lerp(scheme.primary, scheme.tertiary, 0.32f),
        ),
        brandForeground = scheme.onPrimary,
        iconWell = lerp(
            scheme.surfaceContainerHigh,
            scheme.primaryContainer,
            if (dark) 0.35f else 0.48f,
        ),
    )
}

@Composable
fun FrameShotTheme(settings: UserSettings, content: @Composable () -> Unit) {
    val darkTheme = when (settings.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val useDynamicColor = settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = when {
        useDynamicColor && darkTheme -> dynamicDarkColorScheme(context)
        useDynamicColor -> dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    val palette = when {
        useDynamicColor -> dynamicPalette(colorScheme, darkTheme)
        darkTheme -> DarkFrameShotPalette
        else -> LightFrameShotPalette
    }

    CompositionLocalProvider(
        LocalFrameShotPalette provides palette,
        LocalContentColor provides colorScheme.onSurface,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FrameShotTypography,
            shapes = FrameShotShapes,
            content = content,
        )
    }
}
