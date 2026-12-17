package com.zhengshen.citizen.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

@Composable
fun ZhengshenTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkZhengshenColorScheme else LightZhengshenColorScheme
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors

    CompositionLocalProvider(LocalZhengshenColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ZhengshenTypography,
            shapes = ZhengshenShapes,
            content = content,
        )
    }
}

object ZhengshenTheme {
    val colors: ZhengshenExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalZhengshenColors.current
}
