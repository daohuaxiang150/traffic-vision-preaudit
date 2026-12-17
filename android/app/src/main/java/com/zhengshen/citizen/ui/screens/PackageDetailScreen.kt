package com.zhengshen.citizen.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.zhengshen.citizen.core.compliance.ComplianceConstants
import com.zhengshen.citizen.ui.components.ComplianceDisclaimerFooter
import com.zhengshen.citizen.ui.components.DefectSeverityPill
import com.zhengshen.citizen.ui.components.InsetGroupedSection
import com.zhengshen.citizen.ui.components.InsetHairlineDivider
import com.zhengshen.citizen.ui.components.LicensePlateBadge
import com.zhengshen.citizen.ui.components.Media3VideoPlayer
import com.zhengshen.citizen.ui.components.PackageStatusPill
import com.zhengshen.citizen.ui.components.PlateBadgeSize
import com.zhengshen.citizen.ui.components.UiDefectSeverity
import com.zhengshen.citizen.ui.components.UiPackageStatus
import com.zhengshen.citizen.ui.theme.TabularNumberFeature
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import com.zhengshen.citizen.ui.theme.rememberReducedMotion
import com.zhengshen.citizen.ui.theme.tabCrossfadeSpec
import okhttp3.OkHttpClient

data class DetailKeyframeUi(
    val index: Int,
    val label: String,
    val timestampLabel: String,
    val timestampSec: Double = 0.0,
    val imageUrl: String? = null,
)

data class DetailMediaUi(
    val id: String,
    val isVideo: Boolean,
    val title: String,
    val metaLabel: String,
    val accessUrl: String? = null,
    val keyframes: List<DetailKeyframeUi> = emptyList(),
)

data class DetailDefectUi(
    val id: String,
    val defectCode: String,
    val defectName: String,
    val severity: UiDefectSeverity,
    val detailMessage: String,
)

data class PackageDetailUiState(
    val packageId: String = "1",
    val packageNo: String = "ZS20261214000010284",
    val reportedPlate: String = "京A·T0001",
    val detectedPlate: String? = "京A·T0001",
    val status: UiPackageStatus = UiPackageStatus.RETURNED_FOR_CORRECTION,
    val locationText: String = "北京市朝阳区建国路辅路近国贸桥",
    val districtLabel: String = "北京市 · 朝阳区",
    val captureSpanText: String = "2026-12-14 14:20:01 至 14:20:07",
    val createdAtText: String = "2026-12-14 14:21:18",
    val mediaItems: List<DetailMediaUi> = emptyList(),
    val selectedMediaIndex: Int = 0,
    val selectedKeyframeIndex: Int = 0,
    val seekNonce: Int = 0,
    val returnReason: String? = null,
    val defects: List<DetailDefectUi> = emptyList(),
) {
    val canRetake: Boolean
        get() = status == UiPackageStatus.RETURNED_FOR_CORRECTION || status == UiPackageStatus.REJECTED

    val progressStepIndex: Int
        get() = when (status) {
            UiPackageStatus.UPLOADED, UiPackageStatus.METADATA_PARSED, UiPackageStatus.RULE_CHECKED -> 0
            UiPackageStatus.PREAUDIT_COMPLETED, UiPackageStatus.QUEUED, UiPackageStatus.PREAUDIT_FAILED -> 1
            UiPackageStatus.REVIEWING -> 2
            UiPackageStatus.ADOPTED, UiPackageStatus.RETURNED_FOR_CORRECTION, UiPackageStatus.REJECTED, UiPackageStatus.DUPLICATE_BLOCKED -> 3
        }
}

@Composable
fun PackageDetailScreen(
    state: PackageDetailUiState,
    onBack: () -> Unit,
    onSelectMedia: (Int) -> Unit,
    onSelectKeyframe: (Int) -> Unit,
    onOpenZoomViewer: () -> Unit,
    onRetakeForDefects: () -> Unit,
    mediaClient: OkHttpClient? = null,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors
    val reducedMotion = rememberReducedMotion()
    val currentMedia = state.mediaItems.getOrNull(state.selectedMediaIndex)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "证据包详情",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            PackageStatusPill(status = state.status, modifier = Modifier.padding(end = 8.dp))
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (currentMedia != null) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        AnimatedContent(
                            targetState = currentMedia.id,
                            transitionSpec = { tabCrossfadeSpec(reducedMotion) },
                            label = "detailMedia",
                        ) { _ ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color(0xFF1F2B3D), Color(0xFF0E141F)),
                                        ),
                                    )
                                    .then(if (!currentMedia.isVideo) Modifier.clickable(onClick = onOpenZoomViewer) else Modifier),
                            ) {
                                if (currentMedia.isVideo && !currentMedia.accessUrl.isNullOrBlank() && mediaClient != null) {
                                    val seekSec = currentMedia.keyframes.getOrNull(state.selectedKeyframeIndex)?.timestampSec
                                    Media3VideoPlayer(
                                        videoUrl = currentMedia.accessUrl,
                                        okHttpClient = mediaClient,
                                        seekToSec = seekSec,
                                        seekNonce = state.seekNonce,
                                    )
                                } else if (!currentMedia.isVideo && !currentMedia.accessUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = currentMedia.accessUrl,
                                        contentDescription = currentMedia.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else if (currentMedia.isVideo) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .size(56.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xB3090B10)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = "播放原视频",
                                            tint = Color.White,
                                            modifier = Modifier.size(30.dp),
                                        )
                                    }
                                }
                                if (!currentMedia.isVideo || currentMedia.accessUrl.isNullOrBlank() || mediaClient == null) {
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .background(Color(0x99090B10))
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${currentMedia.title} · ${currentMedia.metaLabel}",
                                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TabularNumberFeature),
                                            color = Color.White,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (currentMedia.isVideo) Icons.Rounded.OndemandVideo else Icons.Rounded.ZoomIn,
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.85f),
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                text = if (currentMedia.isVideo) "HTTP 206 流式播放" else "双指缩放原图",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color.White.copy(alpha = 0.85f),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (currentMedia.isVideo && currentMedia.keyframes.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                currentMedia.keyframes.forEach { kf ->
                                    val selected = kf.index == state.selectedKeyframeIndex
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onSelectKeyframe(kf.index) }
                                            .then(
                                                if (selected) {
                                                    Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = kf.label,
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = kf.timestampLabel,
                                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = TabularNumberFeature),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (state.mediaItems.size > 1) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                state.mediaItems.forEachIndexed { index, item ->
                                    val selected = index == state.selectedMediaIndex
                                    Surface(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable { onSelectMedia(index) },
                                        shape = CircleShape,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest,
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                ReviewProgressRail(activeStep = state.progressStepIndex)
            }

            if (!state.returnReason.isNullOrBlank()) {
                item {
                    val isReject = state.status == UiPackageStatus.REJECTED
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = if (isReject) ext.dangerContainer else ext.warningContainer,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Replay,
                                    contentDescription = null,
                                    tint = if (isReject) ext.onDangerContainer else ext.onWarningContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (isReject) "不予采信说明" else "审核退回补正说明",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isReject) ext.onDangerContainer else ext.onWarningContainer,
                                )
                            }
                            Text(
                                text = state.returnReason,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isReject) ext.onDangerContainer else ext.onWarningContainer,
                            )
                        }
                    }
                }
            }

            item {
                InsetGroupedSection(title = "预审瑕疵清单（脱敏）") {
                    if (state.defects.isEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = ext.success,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "未检出明显形式或视觉瑕疵，已进入民警复核流转",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    } else {
                        state.defects.forEachIndexed { index, defect ->
                            if (index > 0) InsetHairlineDivider(startIndent = 16.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    DefectSeverityPill(severity = defect.severity)
                                    Text(
                                        text = defect.defectName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Text(
                                    text = defect.detailMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            item {
                InsetGroupedSection(title = "证据包档案") {
                    DetailKeyValueRow(label = "申报车牌") {
                        LicensePlateBadge(plate = state.reportedPlate, size = PlateBadgeSize.Compact)
                    }
                    InsetHairlineDivider(startIndent = 16.dp)
                    DetailKeyValueRow(label = "停车地点", value = "${state.locationText}（${state.districtLabel}）")
                    InsetHairlineDivider(startIndent = 16.dp)
                    DetailKeyValueRow(label = "拍摄时段", value = state.captureSpanText, tabular = true)
                    InsetHairlineDivider(startIndent = 16.dp)
                    DetailKeyValueRow(label = "案件编号", value = state.packageNo, tabular = true)
                }
            }

            item {
                ComplianceDisclaimerFooter(text = ComplianceConstants.STANDARD_DISCLAIMER)
            }
        }

        if (state.canRetake) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    HorizontalDivider(thickness = 0.5.dp, color = ext.hairline)
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Button(
                            onClick = onRetakeForDefects,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "按瑕疵一键补拍",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewProgressRail(activeStep: Int) {
    val steps = listOf("已提交", "预审完成", "民警复核", "终审结果")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            steps.forEachIndexed { index, label ->
                val reached = index <= activeStep
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (reached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (index == activeStep) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = if (reached) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (index < steps.lastIndex) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = 18.dp, start = 4.dp, end = 4.dp)
                            .height(2.dp)
                            .background(
                                if (index < activeStep) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailKeyValueRow(
    label: String,
    value: String? = null,
    tabular: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(16.dp))
        if (trailing != null) {
            trailing()
        } else if (value != null) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = if (tabular) TabularNumberFeature else null,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
