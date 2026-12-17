package com.zhengshen.citizen.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.ui.components.CaptureModeUi
import com.zhengshen.citizen.ui.components.ComplianceDisclaimerFooter
import com.zhengshen.citizen.ui.components.InsetActionRow
import com.zhengshen.citizen.ui.components.InsetGroupedSection
import com.zhengshen.citizen.ui.components.InsetHairlineDivider
import com.zhengshen.citizen.ui.components.LicensePlateBadge
import com.zhengshen.citizen.ui.components.PackageStatusPill
import com.zhengshen.citizen.ui.components.PlateBadgeSize
import com.zhengshen.citizen.ui.components.UiPackageStatus
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import com.zhengshen.citizen.ui.theme.pillMorphSpec
import com.zhengshen.citizen.ui.theme.pressableScale
import com.zhengshen.citizen.ui.theme.rememberReducedMotion
import com.zhengshen.citizen.ui.theme.zhengshenGentleSpring

data class RecentPackageSummaryUi(
    val packageId: String,
    val plate: String,
    val locationText: String,
    val relativeTime: String,
    val status: UiPackageStatus,
    val returnHint: String? = null,
)

data class HomeUiState(
    val userDisplayName: String = "市民用户",
    val serverOnline: Boolean = true,
    val selectedMode: CaptureModeUi = CaptureModeUi.DUAL_PHOTO,
    val pendingDraftCount: Int = 0,
    val recentPackages: List<RecentPackageSummaryUi> = emptyList(),
)

@Composable
fun HomeScreen(
    state: HomeUiState,
    onSelectMode: (CaptureModeUi) -> Unit,
    onStartCapture: (CaptureModeUi) -> Unit,
    onImportAlbum: () -> Unit,
    onOpenDrafts: () -> Unit,
    onOpenAllRecords: () -> Unit,
    onOpenPackageDetail: (String) -> Unit,
    contentBottomPadding: PaddingValues = PaddingValues(bottom = 24.dp),
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = contentBottomPadding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "证审采集",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "你好，${state.userDisplayName}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (state.serverOnline) ext.successContainer else ext.warningContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (state.serverOnline) ext.success else ext.warning),
                        )
                        Text(
                            text = if (state.serverOnline) "云端就绪" else "离线模式",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.serverOnline) ext.onSuccessContainer else ext.onWarningContainer,
                        )
                    }
                }
            }
        }

        item {
            CaptureHeroBlock(
                selectedMode = state.selectedMode,
                onSelectMode = onSelectMode,
                onStartCapture = { onStartCapture(state.selectedMode) },
            )
        }

        item {
            InsetGroupedSection {
                InsetActionRow(
                    title = "从相册导入原图或短视频",
                    subtitle = "完整保留原始 EXIF 与 WGS-84 定位，不做二次压缩",
                    leadingIcon = Icons.Rounded.PhotoLibrary,
                    onClick = onImportAlbum,
                )
            }
        }

        if (state.pendingDraftCount > 0) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(onClick = onOpenDrafts),
                    shape = RoundedCornerShape(16.dp),
                    color = ext.warningContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudUpload,
                            contentDescription = null,
                            tint = ext.onWarningContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${state.pendingDraftCount} 份离线草稿等待自动重传",
                                style = MaterialTheme.typography.titleSmall,
                                color = ext.onWarningContainer,
                            )
                            Text(
                                text = "网络恢复后将在后台续传，点击查看详情",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.onWarningContainer.copy(alpha = 0.85f),
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = ext.onWarningContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        item {
            InsetGroupedSection(
                title = "最近进度",
                trailingHeader = {
                    if (state.recentPackages.isNotEmpty()) {
                        TextButton(onClick = onOpenAllRecords) {
                            Text(text = "查看全部", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                },
            ) {
                if (state.recentPackages.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "暂无采集记录",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "点击上方「打开取景器」完成双图或 12 秒短视频取证",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    state.recentPackages.forEachIndexed { index, item ->
                        if (index > 0) {
                            InsetHairlineDivider(startIndent = 16.dp)
                        }
                        RecentPackageRow(
                            item = item,
                            onClick = { onOpenPackageDetail(item.packageId) },
                        )
                    }
                }
            }
        }

        item {
            ComplianceDisclaimerFooter()
        }
    }
}

@Composable
private fun CaptureHeroBlock(
    selectedMode: CaptureModeUi,
    onSelectMode: (CaptureModeUi) -> Unit,
    onStartCapture: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val containerColor = if (dark) Color(0xFF174EA6) else MaterialTheme.colorScheme.primary
    val contentColor = Color.White
    val reducedMotion = rememberReducedMotion()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = zhengshenGentleSpring()),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(contentColor.copy(alpha = 0.14f))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    HeroModeChip(
                        label = "双图间隔",
                        selected = selectedMode == CaptureModeUi.DUAL_PHOTO,
                        contentColor = contentColor,
                        containerColor = containerColor,
                        onClick = { onSelectMode(CaptureModeUi.DUAL_PHOTO) },
                    )
                    HeroModeChip(
                        label = "12秒短视频",
                        selected = selectedMode == CaptureModeUi.SHORT_VIDEO,
                        contentColor = contentColor,
                        containerColor = containerColor,
                        onClick = { onSelectMode(CaptureModeUi.SHORT_VIDEO) },
                    )
                }
                Icon(
                    imageVector = if (selectedMode == CaptureModeUi.DUAL_PHOTO) Icons.Rounded.CameraAlt else Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = 0.85f),
                    modifier = Modifier.size(22.dp),
                )
            }

            AnimatedContent(
                targetState = selectedMode,
                transitionSpec = { pillMorphSpec(reducedMotion) },
                label = "heroModeCopy",
            ) { mode ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (mode == CaptureModeUi.DUAL_PHOTO) "双图合规取证拍摄" else "短视频连续取证录制",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = contentColor,
                    )
                    Text(
                        text = if (mode == CaptureModeUi.DUAL_PHOTO) {
                            "首拍后自动开启 10 秒间隔倒计时环，并核验多图 GPS 偏移"
                        } else {
                            "1080p 流畅录制，进度环满 12 秒自动提示达标可停止"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor.copy(alpha = 0.86f),
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .pressableScale(haptic = true, onClick = onStartCapture),
                shape = RoundedCornerShape(12.dp),
                color = contentColor,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "打开沉浸取景器",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = containerColor,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = containerColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroModeChip(
    label: String,
    selected: Boolean,
    contentColor: Color,
    containerColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) contentColor else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) containerColor else contentColor.copy(alpha = 0.9f),
        )
    }
}

@Composable
fun RecentPackageRow(
    item: RecentPackageSummaryUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LicensePlateBadge(plate = item.plate, size = PlateBadgeSize.Compact)
            PackageStatusPill(status = item.status)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${item.locationText} · ${item.relativeTime}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(18.dp),
            )
        }
        if (item.returnHint != null) {
            Text(
                text = item.returnHint,
                style = MaterialTheme.typography.bodySmall,
                color = ZhengshenTheme.colors.onWarningContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
