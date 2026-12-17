package com.zhengshen.citizen.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

private val DarkGlassRimBrush = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.42f),
    0.45f to Color.White.copy(alpha = 0.10f),
    1f to Color.White.copy(alpha = 0.24f),
)

private val LightGlassRimBrush = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.85f),
    0.45f to Color(0xFF0F172A).copy(alpha = 0.08f),
    1f to Color.White.copy(alpha = 0.55f),
)

@Composable
fun Modifier.liquidGlassChrome(
    backdrop: HazeState? = null,
    shape: Shape = CircleShape,
    darkChrome: Boolean = true,
    tintColor: Color = if (darkChrome) Color(0xB30B0F17) else Color(0xE0FFFFFF),
    blurRadius: Dp = if (darkChrome) 22.dp else 28.dp,
): Modifier {
    val isPreview = LocalInspectionMode.current
    val rimBrush = if (darkChrome) DarkGlassRimBrush else LightGlassRimBrush
    val useLiveHaze = !isPreview && backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val base = this.clip(shape)
    val surfaceModifier = if (useLiveHaze) {
        base.hazeEffect(
            state = backdrop,
            style = HazeStyle(
                backgroundColor = if (darkChrome) Color(0xFF0B0F17) else Color(0xFFF4F6F9),
                tint = HazeTint(tintColor),
                blurRadius = blurRadius,
            ),
        )
    } else {
        base.background(tintColor, shape)
    }
    return surfaceModifier.border(width = 1.dp, brush = rimBrush, shape = shape)
}
