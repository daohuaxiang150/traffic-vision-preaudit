package com.zhengshen.citizen.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.ui.components.liquidGlassChrome
import com.zhengshen.citizen.ui.theme.TabularNumberFeature
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import com.zhengshen.citizen.ui.theme.pressableScale
import com.zhengshen.citizen.ui.theme.rememberReducedMotion
import com.zhengshen.citizen.ui.theme.zhengshenSnappySpring
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.util.Locale

data class MapPickerUiState(
    val onlineMapMode: Boolean = true,
    val searchQuery: String = "",
    val showExifGpsPill: Boolean = false,
    val exifGpsHint: String = "检测到照片含 WGS-84 定位 · 一键回填",
    val selectedAddress: String = "北京市朝阳区建国路辅路近国贸桥",
    val regionPathLabel: String = "北京市 · 朝阳区",
    val wgsLng: Double = 116.458210,
    val wgsLat: Double = 39.908742,
    val isResolvingAddress: Boolean = false,
    val isDragging: Boolean = false,
    val geocodeSourceLabel: String = "高德逆地理",
)

@Composable
fun MapPickerScreen(
    state: MapPickerUiState,
    onBack: () -> Unit,
    onSearchClick: () -> Unit,
    onApplyExifGps: () -> Unit,
    onLocateMe: () -> Unit,
    onOpenRegionPicker: () -> Unit,
    onConfirmLocation: () -> Unit,
    modifier: Modifier = Modifier,
    mapCanvasContent: (@Composable BoxScope.() -> Unit)? = null,
) {
    val hazeState = rememberHazeState()
    val ext = ZhengshenTheme.colors
    val reducedMotion = rememberReducedMotion()
    val pinLift by animateDpAsState(
        targetValue = if (state.isDragging && !reducedMotion) (-12).dp else 0.dp,
        animationSpec = zhengshenSnappySpring(),
        label = "pinLift",
    )
    val shadowScale by animateFloatAsState(
        targetValue = if (state.isDragging && !reducedMotion) 0.65f else 1f,
        animationSpec = zhengshenSnappySpring(),
        label = "pinShadow",
    )

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState),
        ) {
            if (mapCanvasContent != null) {
                mapCanvasContent()
            } else if (state.onlineMapMode) {
                SimulatedOnlineMapBackdrop()
            } else {
                OfflineCoordinateCanvasBackdrop()
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-84).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.offset(y = pinLift),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    shadowElevation = if (state.isDragging) 10.dp else 6.dp,
                ) {
                    Box(
                        modifier = Modifier.size(40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = "中心选点针",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .height(10.dp)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
            Box(
                modifier = Modifier
                    .size(width = 14.dp, height = 5.dp)
                    .graphicsLayer {
                        scaleX = shadowScale
                        scaleY = shadowScale
                    }
                    .clip(CircleShape)
                    .background(Color(0x550F172A)),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .liquidGlassChrome(
                            backdrop = hazeState,
                            shape = CircleShape,
                            darkChrome = false,
                            tintColor = ext.glassLightFill,
                        )
                        .pressableScale(haptic = true, onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .liquidGlassChrome(
                            backdrop = hazeState,
                            shape = CircleShape,
                            darkChrome = false,
                            tintColor = ext.glassLightFill,
                        )
                        .clickable(onClick = onSearchClick)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = state.searchQuery.ifBlank { "搜索道路、地标或小区名称" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.searchQuery.isBlank()) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            AnimatedVisibility(
                visible = state.showExifGpsPill,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Row(
                    modifier = Modifier
                        .liquidGlassChrome(
                            backdrop = hazeState,
                            shape = CircleShape,
                            darkChrome = false,
                            tintColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f),
                        )
                        .clickable(onClick = onApplyExifGps)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = state.exifGpsHint,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            if (!state.onlineMapMode) {
                Surface(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.92f),
                ) {
                    Text(
                        text = "离线选点画布 · 支持区划中心定位与坐标微调",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(end = 16.dp, bottom = 14.dp)
                    .size(48.dp)
                    .liquidGlassChrome(
                        backdrop = hazeState,
                        shape = CircleShape,
                        darkChrome = false,
                        tintColor = ext.glassLightFill,
                    )
                    .pressableScale(haptic = true, onClick = onLocateMe),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = "定位当前位置",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (state.isResolvingAddress) "正在解析道路位置…" else state.selectedAddress,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.isResolvingAddress) {
                            Spacer(modifier = Modifier.width(8.dp))
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(onClick = onOpenRegionPicker),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = state.regionPathLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = "切换省市区",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        Text(
                            text = String.format(Locale.US, "WGS-84 %.5f, %.5f", state.wgsLng, state.wgsLat),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TabularNumberFeature),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Button(
                        onClick = onConfirmLocation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text(
                            text = "确认使用此停车位置",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulatedOnlineMapBackdrop() {
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFE9EEF4)),
    ) {
        drawRect(
            color = Color(0xFFD5E8DA),
            topLeft = Offset(size.width * 0.05f, size.height * 0.14f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.34f, size.height * 0.22f),
        )
        drawRect(
            color = Color(0xFFDCE4EE),
            topLeft = Offset(size.width * 0.56f, size.height * 0.22f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.36f, size.height * 0.28f),
        )
        drawLine(
            color = Color(0xFFFFD88A),
            start = Offset(0f, size.height * 0.44f),
            end = Offset(size.width, size.height * 0.38f),
            strokeWidth = 22.dp.toPx(),
            cap = StrokeCap.Butt,
        )
        drawLine(
            color = Color.White,
            start = Offset(size.width * 0.48f, 0f),
            end = Offset(size.width * 0.54f, size.height),
            strokeWidth = 14.dp.toPx(),
        )
        drawLine(
            color = Color.White,
            start = Offset(0f, size.height * 0.62f),
            end = Offset(size.width, size.height * 0.57f),
            strokeWidth = 10.dp.toPx(),
        )
    }
}

@Composable
private fun OfflineCoordinateCanvasBackdrop() {
    val bg = MaterialTheme.colorScheme.surfaceContainerLow
    val grid = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(bg),
    ) {
        val step = 36.dp.toPx()
        var x = 0f
        while (x <= size.width) {
            drawLine(grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += step
        }
        var y = 0f
        while (y <= size.height) {
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += step
        }
        val center = Offset(size.width / 2f, size.height * 0.42f)
        drawCircle(
            color = primary.copy(alpha = 0.08f),
            radius = 96.dp.toPx(),
            center = center,
        )
        drawCircle(
            color = primary.copy(alpha = 0.35f),
            radius = 96.dp.toPx(),
            center = center,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)),
            ),
        )
    }
}
