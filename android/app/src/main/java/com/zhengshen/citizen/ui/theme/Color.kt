package com.zhengshen.citizen.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

val LightBackground = Color(0xFFF4F6F9)
val LightSurfaceCard = Color(0xFFFFFFFF)
val LightSurfaceLow = Color(0xFFEEF2F7)
val LightSurfaceHigh = Color(0xFFE4E9F1)
val LightInkPrimary = Color(0xFF0F172A)
val LightInkSecondary = Color(0xFF475569)
val LightInkTertiary = Color(0xFF5B6779)
val LightPrimary = Color(0xFF175CD3)
val LightOnPrimary = Color(0xFFFFFFFF)
val LightPrimaryContainer = Color(0xFFEAF2FF)
val LightOnPrimaryContainer = Color(0xFF1449A8)

val DarkBackground = Color(0xFF0D1017)
val DarkSurfaceCard = Color(0xFF161B24)
val DarkSurfaceLow = Color(0xFF1E2532)
val DarkSurfaceHigh = Color(0xFF283142)
val DarkInkPrimary = Color(0xFFF1F5F9)
val DarkInkSecondary = Color(0xFF9AA6B8)
val DarkInkTertiary = Color(0xFF8693A6)
val DarkPrimary = Color(0xFF66A3FF)
val DarkOnPrimary = Color(0xFF061B3A)
val DarkPrimaryContainer = Color(0xFF142645)
val DarkOnPrimaryContainer = Color(0xFFC2DCFF)

val LightZhengshenColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightInkSecondary,
    onSecondary = Color.White,
    secondaryContainer = LightSurfaceLow,
    onSecondaryContainer = LightInkPrimary,
    background = LightBackground,
    onBackground = LightInkPrimary,
    surface = LightBackground,
    onSurface = LightInkPrimary,
    surfaceVariant = LightSurfaceLow,
    onSurfaceVariant = LightInkSecondary,
    surfaceContainerLowest = LightSurfaceCard,
    surfaceContainerLow = LightSurfaceLow,
    surfaceContainer = LightSurfaceCard,
    surfaceContainerHigh = LightSurfaceHigh,
    surfaceContainerHighest = LightSurfaceHigh,
    outline = LightInkTertiary,
    outlineVariant = Color(0x1A0F172A),
    error = Color(0xFFB42318),
    onError = Color.White,
    errorContainer = Color(0xFFFDECEC),
    onErrorContainer = Color(0xFFB42318),
)

val DarkZhengshenColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkInkSecondary,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceLow,
    onSecondaryContainer = DarkInkPrimary,
    background = DarkBackground,
    onBackground = DarkInkPrimary,
    surface = DarkBackground,
    onSurface = DarkInkPrimary,
    surfaceVariant = DarkSurfaceLow,
    onSurfaceVariant = DarkInkSecondary,
    surfaceContainerLowest = DarkSurfaceCard,
    surfaceContainerLow = DarkSurfaceLow,
    surfaceContainer = DarkSurfaceCard,
    surfaceContainerHigh = DarkSurfaceHigh,
    surfaceContainerHighest = DarkSurfaceHigh,
    outline = DarkInkTertiary,
    outlineVariant = Color(0x1FFFFFFF),
    error = Color(0xFFFF7A72),
    onError = Color(0xFF3B0807),
    errorContainer = Color(0xFF2E1618),
    onErrorContainer = Color(0xFFFF7A72),
)

@Immutable
data class ZhengshenExtendedColors(
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
    val hairline: Color,
    val cameraBackdrop: Color,
    val cameraGlassFill: Color,
    val cameraEmerald: Color,
    val cameraAmber: Color,
    val cameraCrimson: Color,
    val plateBlueBg: Color,
    val plateBlueFg: Color,
    val plateGreenBg: Color,
    val plateGreenFg: Color,
    val plateGreenAccent: Color,
    val navBarSurface: Color,
    val glassLightFill: Color,
)

val LightExtendedColors = ZhengshenExtendedColors(
    success = Color(0xFF0F6B43),
    successContainer = Color(0xFFE8F7F0),
    onSuccessContainer = Color(0xFF0F6B43),
    warning = Color(0xFF8A4B08),
    warningContainer = Color(0xFFFEF3E2),
    onWarningContainer = Color(0xFF8A4B08),
    danger = Color(0xFFB42318),
    dangerContainer = Color(0xFFFDECEC),
    onDangerContainer = Color(0xFFB42318),
    hairline = Color(0x1A0F172A),
    cameraBackdrop = Color(0xFF090B10),
    cameraGlassFill = Color(0xAD0B0F17),
    cameraEmerald = Color(0xFF34D399),
    cameraAmber = Color(0xFFFBBF24),
    cameraCrimson = Color(0xFFEF4444),
    plateBlueBg = Color(0xFF155EEF),
    plateBlueFg = Color(0xFFFFFFFF),
    plateGreenBg = Color(0xFF4ADE80),
    plateGreenFg = Color(0xFF0B3D28),
    plateGreenAccent = Color(0xFF16A34A),
    navBarSurface = Color(0xFFFFFFFF),
    glassLightFill = Color(0xD9FFFFFF),
)

val DarkExtendedColors = ZhengshenExtendedColors(
    success = Color(0xFF4ADE9E),
    successContainer = Color(0xFF112920),
    onSuccessContainer = Color(0xFF4ADE9E),
    warning = Color(0xFFFBBF49),
    warningContainer = Color(0xFF2B2010),
    onWarningContainer = Color(0xFFFBBF49),
    danger = Color(0xFFFF7A72),
    dangerContainer = Color(0xFF2E1618),
    onDangerContainer = Color(0xFFFF7A72),
    hairline = Color(0x1FFFFFFF),
    cameraBackdrop = Color(0xFF090B10),
    cameraGlassFill = Color(0xB80B0F17),
    cameraEmerald = Color(0xFF34D399),
    cameraAmber = Color(0xFFFBBF24),
    cameraCrimson = Color(0xFFEF4444),
    plateBlueBg = Color(0xFF155EEF),
    plateBlueFg = Color(0xFFFFFFFF),
    plateGreenBg = Color(0xFF4ADE80),
    plateGreenFg = Color(0xFF0B3D28),
    plateGreenAccent = Color(0xFF22C55E),
    navBarSurface = Color(0xFF131822),
    glassLightFill = Color(0xCC161B24),
)

val LocalZhengshenColors = staticCompositionLocalOf { LightExtendedColors }
