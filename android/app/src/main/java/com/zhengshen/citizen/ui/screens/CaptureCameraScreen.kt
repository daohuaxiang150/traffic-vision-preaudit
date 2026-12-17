package com.zhengshen.citizen.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.zhengshen.citizen.ui.components.CaptureModeUi
import com.zhengshen.citizen.ui.components.ComplianceCaptureRing
import com.zhengshen.citizen.ui.components.liquidGlassChrome
import com.zhengshen.citizen.ui.theme.TabularNumberFeature
import com.zhengshen.citizen.ui.theme.ZhengshenEaseOut
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import com.zhengshen.citizen.ui.theme.pillMorphSpec
import com.zhengshen.citizen.ui.theme.pressableScale
import com.zhengshen.citizen.ui.theme.rememberReducedMotion
import java.io.File
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.util.Locale

data class CaptureCameraUiState(
    val mode: CaptureModeUi = CaptureModeUi.DUAL_PHOTO,
    val flashEnabled: Boolean = false,
    val gpsLocked: Boolean = true,
    val gpsDriftMeters: Int? = 4,
    val capturedPhotoCount: Int = 0,
    val elapsedIntervalSec: Float = 0f,
    val targetIntervalSec: Float = 10f,
    val isRecording: Boolean = false,
    val videoDurationSec: Float = 0f,
    val targetVideoSec: Float = 12f,
    val retakeBannerHint: String? = null,
    val latestThumbPath: String? = null,
    val shutterPulseNonce: Int = 0,
) {
    val gpsDriftWarning: Boolean
        get() = (gpsDriftMeters ?: 0) > 50

    val ringProgress: Float
        get() = when (mode) {
            CaptureModeUi.DUAL_PHOTO -> when {
                capturedPhotoCount == 0 -> 0f
                capturedPhotoCount >= 2 -> 1f
                else -> (elapsedIntervalSec / targetIntervalSec).coerceIn(0f, 1f)
            }
            CaptureModeUi.SHORT_VIDEO -> if (isRecording || videoDurationSec > 0f) {
                (videoDurationSec / targetVideoSec).coerceIn(0f, 1f)
            } else {
                0f
            }
        }

    val isCompliant: Boolean
        get() = when (mode) {
            CaptureModeUi.DUAL_PHOTO -> capturedPhotoCount >= 2 || (capturedPhotoCount == 1 && elapsedIntervalSec > targetIntervalSec)
            CaptureModeUi.SHORT_VIDEO -> videoDurationSec > targetVideoSec
        }

    val canProceed: Boolean
        get() = when (mode) {
            CaptureModeUi.DUAL_PHOTO -> capturedPhotoCount >= 1
            CaptureModeUi.SHORT_VIDEO -> !isRecording && videoDurationSec > 0f
        }
}

@Composable
fun CaptureCameraScreen(
    state: CaptureCameraUiState,
    onClose: () -> Unit,
    onToggleFlash: () -> Unit,
    onSwitchMode: (CaptureModeUi) -> Unit,
    onShutterClick: () -> Unit,
    onOpenAlbum: () -> Unit,
    onProceed: () -> Unit,
    modifier: Modifier = Modifier,
    previewBackdrop: @Composable BoxScope.() -> Unit = { SimulatedStreetViewfinderBackdrop() },
) {
    val ext = ZhengshenTheme.colors
    val hazeState: HazeState = rememberHazeState()
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val flashAlpha = remember { Animatable(0f) }
    var previousCompliant by remember { mutableStateOf(state.isCompliant) }

    LaunchedEffect(state.shutterPulseNonce) {
        if (state.shutterPulseNonce > 0 && !reducedMotion) {
            flashAlpha.snapTo(0.62f)
            flashAlpha.animateTo(0f, tween(180, easing = ZhengshenEaseOut))
        }
    }

    LaunchedEffect(state.isCompliant) {
        if (state.isCompliant && !previousCompliant) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        previousCompliant = state.isCompliant
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ext.cameraBackdrop),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState),
            content = previewBackdrop,
        )

        if (flashAlpha.value > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = flashAlpha.value)),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0x99090B10), Color.Transparent),
                    ),
                ),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xCC090B10)),
                    ),
                ),
        )

        ViewfinderCornerTicks(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 28.dp, end = 28.dp, top = 112.dp, bottom = 232.dp),
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CameraGlassIconButton(
                    hazeState = hazeState,
                    icon = Icons.Rounded.Close,
                    description = "关闭相机",
                    onClick = onClose,
                )

                Row(
                    modifier = Modifier
                        .liquidGlassChrome(backdrop = hazeState, shape = CircleShape, darkChrome = true)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (state.gpsDriftWarning) Icons.Rounded.WarningAmber else Icons.Rounded.LocationOn,
                        contentDescription = null,
                        tint = when {
                            state.gpsDriftWarning -> ext.cameraAmber
                            state.gpsLocked -> ext.cameraEmerald
                            else -> Color.White.copy(alpha = 0.7f)
                        },
                        modifier = Modifier.size(15.dp),
                    )
                    val gpsLabel = when {
                        state.gpsDriftWarning -> "GPS 偏移 ${state.gpsDriftMeters}m（超过 50m）"
                        state.gpsLocked && state.gpsDriftMeters != null -> "WGS-84 已锁定 · 偏移 ${state.gpsDriftMeters}m"
                        state.gpsLocked -> "WGS-84 定位已锁定"
                        else -> "正在获取定位…"
                    }
                    Text(
                        text = gpsLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TabularNumberFeature),
                        color = Color.White,
                    )
                }

                CameraGlassIconButton(
                    hazeState = hazeState,
                    icon = if (state.flashEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    description = if (state.flashEnabled) "关闭闪光灯" else "开启闪光灯",
                    tint = if (state.flashEnabled) ext.cameraAmber else Color.White,
                    onClick = onToggleFlash,
                )
            }

            if (state.retakeBannerHint != null) {
                Row(
                    modifier = Modifier
                        .liquidGlassChrome(
                            backdrop = hazeState,
                            shape = CircleShape,
                            darkChrome = true,
                            tintColor = Color(0xCC3B2608),
                        )
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "补拍引导 · ${state.retakeBannerHint}",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.cameraAmber,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ComplianceStatusPill(state = state, hazeState = hazeState)

            Row(
                modifier = Modifier
                    .liquidGlassChrome(backdrop = hazeState, shape = CircleShape, darkChrome = true)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CameraModeSegmentItem(
                    label = "双图取证",
                    selected = state.mode == CaptureModeUi.DUAL_PHOTO,
                    enabled = !state.isRecording,
                    onClick = { onSwitchMode(CaptureModeUi.DUAL_PHOTO) },
                )
                CameraModeSegmentItem(
                    label = "12秒短视频",
                    selected = state.mode == CaptureModeUi.SHORT_VIDEO,
                    enabled = !state.isRecording,
                    onClick = { onSwitchMode(CaptureModeUi.SHORT_VIDEO) },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(64.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (state.capturedPhotoCount > 0 && state.mode == CaptureModeUi.DUAL_PHOTO) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF1F2937))
                                .border(1.5.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                                .clickable(onClick = onProceed),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!state.latestThumbPath.isNullOrBlank()) {
                                AsyncImage(
                                    model = File(state.latestThumbPath),
                                    contentDescription = "已拍缩略图",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x55000000)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${state.capturedPhotoCount}",
                                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = TabularNumberFeature),
                                    color = Color.White,
                                )
                            }
                        }
                    } else {
                        CameraGlassIconButton(
                            hazeState = hazeState,
                            icon = Icons.Rounded.PhotoLibrary,
                            description = "从相册导入原件",
                            size = 52.dp,
                            onClick = onOpenAlbum,
                        )
                    }
                }

                ComplianceCaptureRing(
                    mode = state.mode,
                    progress = state.ringProgress,
                    isCompliant = state.isCompliant,
                    isRecording = state.isRecording,
                    contentDescriptionText = if (state.mode == CaptureModeUi.DUAL_PHOTO) "拍摄证据照片" else "开始或停止录像",
                    onClick = onShutterClick,
                )

                Box(
                    modifier = Modifier.size(64.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.canProceed,
                        enter = fadeIn(tween(180, easing = ZhengshenEaseOut)) + scaleIn(
                            initialScale = 0.90f,
                            animationSpec = tween(180, easing = ZhengshenEaseOut),
                        ),
                        exit = fadeOut(tween(130)) + scaleOut(targetScale = 0.92f),
                    ) {
                        Surface(
                            modifier = Modifier
                                .size(52.dp)
                                .pressableScale(haptic = true, onClick = onProceed),
                            shape = CircleShape,
                            color = if (state.isCompliant) ext.cameraEmerald else MaterialTheme.colorScheme.primary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                    contentDescription = "进入提交确认",
                                    tint = if (state.isCompliant) Color(0xFF06281A) else Color.White,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComplianceStatusPill(
    state: CaptureCameraUiState,
    hazeState: HazeState,
) {
    val ext = ZhengshenTheme.colors
    val text: String
    val dotColor: Color
    when (state.mode) {
        CaptureModeUi.DUAL_PHOTO -> when {
            state.capturedPhotoCount == 0 -> {
                text = "第 1/2 张 · 请清晰拍入号牌与周边参照物"
                dotColor = Color.White.copy(alpha = 0.85f)
            }
            state.capturedPhotoCount == 1 && !state.isCompliant -> {
                val remain = (state.targetIntervalSec - state.elapsedIntervalSec).coerceAtLeast(0.1f)
                text = String.format(Locale.US, "已拍 1 张 · 还需 %.1fs 满足 10 秒间隔", remain)
                dotColor = ext.cameraAmber
            }
            state.capturedPhotoCount == 1 && state.isCompliant -> {
                text = "间隔已满 10 秒 · 可拍摄第 2 张"
                dotColor = ext.cameraEmerald
            }
            else -> {
                text = "已拍 ${state.capturedPhotoCount} 张 · 间隔已达标，点击右侧下一步"
                dotColor = ext.cameraEmerald
            }
        }
        CaptureModeUi.SHORT_VIDEO -> when {
            !state.isRecording && state.videoDurationSec == 0f -> {
                text = "1080p 连续录制 · 需大于 12 秒"
                dotColor = Color.White.copy(alpha = 0.85f)
            }
            state.isRecording && !state.isCompliant -> {
                val remain = (state.targetVideoSec - state.videoDurationSec).coerceAtLeast(0.1f)
                text = String.format(Locale.US, "录制中 %.1fs · 还需 %.1fs 达标", state.videoDurationSec, remain)
                dotColor = ext.cameraAmber
            }
            state.isRecording && state.isCompliant -> {
                text = String.format(Locale.US, "录制中 %.1fs · 已达 12 秒标准", state.videoDurationSec)
                dotColor = ext.cameraEmerald
            }
            else -> {
                text = String.format(Locale.US, "已录制 %.1fs · 点击右侧下一步确认", state.videoDurationSec)
                dotColor = ext.cameraEmerald
            }
        }
    }

    Row(
        modifier = Modifier
            .liquidGlassChrome(backdrop = hazeState, shape = CircleShape, darkChrome = true)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.isCompliant) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = ext.cameraEmerald,
                modifier = Modifier.size(16.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = TabularNumberFeature,
            ),
            color = Color.White,
            maxLines = 1,
        )
    }
}

@Composable
private fun CameraModeSegmentItem(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) Color.White else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) Color(0xFF0B0F17) else Color.White.copy(alpha = 0.85f),
        )
    }
}

@Composable
private fun CameraGlassIconButton(
    hazeState: HazeState,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
    tint: Color = Color.White,
    size: androidx.compose.ui.unit.Dp = 48.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .liquidGlassChrome(backdrop = hazeState, shape = CircleShape, darkChrome = true)
            .pressableScale(haptic = true, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun ViewfinderCornerTicks(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = 2.dp.toPx()
        val arm = 22.dp.toPx()
        val color = Color.White.copy(alpha = 0.55f)
        drawLine(color, Offset(0f, 0f), Offset(arm, 0f), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, 0f), Offset(0f, arm), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width, 0f), Offset(size.width - arm, 0f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width, 0f), Offset(size.width, arm), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, size.height), Offset(arm, size.height), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, size.height), Offset(0f, size.height - arm), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width, size.height), Offset(size.width - arm, size.height), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width, size.height), Offset(size.width, size.height - arm), stroke, StrokeCap.Round)
    }
}

@Composable
fun SimulatedStreetViewfinderBackdrop() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.0f to Color(0xFF43536B),
                    0.35f to Color(0xFF2D3849),
                    0.62f to Color(0xFF1F2530),
                    1.0f to Color(0xFF11151D),
                ),
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawLine(
                color = Color(0xFFEAB308).copy(alpha = 0.55f),
                start = Offset(0f, size.height * 0.72f),
                end = Offset(size.width, size.height * 0.64f),
                strokeWidth = 6.dp.toPx(),
            )
            drawRoundRect(
                color = Color(0xFF334155),
                topLeft = Offset(size.width * 0.18f, size.height * 0.42f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.64f, size.height * 0.22f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(24.dp.toPx(), 24.dp.toPx()),
            )
            drawRoundRect(
                color = Color(0xFF155EEF),
                topLeft = Offset(size.width * 0.37f, size.height * 0.56f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.26f, 26.dp.toPx()),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
        }
    }
}
