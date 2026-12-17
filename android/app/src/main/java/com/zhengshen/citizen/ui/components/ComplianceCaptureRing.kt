package com.zhengshen.citizen.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.ui.theme.MotionEnterMs
import com.zhengshen.citizen.ui.theme.ZhengshenEaseOut
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import com.zhengshen.citizen.ui.theme.pressableScale

enum class CaptureModeUi {
    DUAL_PHOTO,
    SHORT_VIDEO,
}

@Composable
fun ComplianceCaptureRing(
    mode: CaptureModeUi,
    progress: Float,
    isCompliant: Boolean,
    isRecording: Boolean,
    contentDescriptionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors
    val clampedProgress = progress.coerceIn(0f, 1f)
    val animatedSweep by animateFloatAsState(
        targetValue = clampedProgress * 360f,
        animationSpec = tween(durationMillis = 160, easing = ZhengshenEaseOut),
        label = "ringSweep",
    )
    val ringColor by animateColorAsState(
        targetValue = when {
            isCompliant -> ext.cameraEmerald
            clampedProgress > 0f -> ext.cameraAmber
            else -> Color.White.copy(alpha = 0.90f)
        },
        animationSpec = tween(durationMillis = MotionEnterMs, easing = ZhengshenEaseOut),
        label = "ringColor",
    )
    val innerSize by animateDpAsState(
        targetValue = if (mode == CaptureModeUi.SHORT_VIDEO && isRecording) 30.dp else 58.dp,
        animationSpec = tween(durationMillis = MotionEnterMs, easing = ZhengshenEaseOut),
        label = "shutterSize",
    )
    val innerRadius by animateDpAsState(
        targetValue = if (mode == CaptureModeUi.SHORT_VIDEO && isRecording) 8.dp else 29.dp,
        animationSpec = tween(durationMillis = MotionEnterMs, easing = ZhengshenEaseOut),
        label = "shutterRadius",
    )
    val innerColor = when (mode) {
        CaptureModeUi.DUAL_PHOTO -> Color.White
        CaptureModeUi.SHORT_VIDEO -> ext.cameraCrimson
    }

    Box(
        modifier = modifier
            .size(84.dp)
            .semantics {
                contentDescription = contentDescriptionText
                role = Role.Button
            }
            .pressableScale(pressedScale = 0.94f, haptic = true, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(80.dp)) {
            val strokePx = 4.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            drawArc(
                color = Color.White.copy(alpha = 0.24f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx),
            )
            val sweep = if (clampedProgress > 0f) animatedSweep else 360f
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerRadius))
                .background(innerColor),
        )
    }
}
