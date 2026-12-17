package com.zhengshen.citizen.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.zhengshen.citizen.ui.theme.zhengshenGentleSpring
import java.io.File
import com.zhengshen.citizen.ui.components.ComplianceDisclaimerFooter
import com.zhengshen.citizen.ui.components.DefectSeverityPill
import com.zhengshen.citizen.ui.components.InsetGroupedSection
import com.zhengshen.citizen.ui.components.InsetHairlineDivider
import com.zhengshen.citizen.ui.components.LicensePlateBadge
import com.zhengshen.citizen.ui.components.PlateBadgeSize
import com.zhengshen.citizen.ui.components.UiDefectSeverity
import com.zhengshen.citizen.ui.theme.TabularNumberFeature
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import java.util.Locale

data class StagedMediaUi(
    val id: String,
    val label: String,
    val isVideo: Boolean,
    val timestampLabel: String,
    val durationLabel: String? = null,
    val hasExif: Boolean = true,
    val filePath: String? = null,
)

data class PrecheckWarningUi(
    val code: String,
    val severity: UiDefectSeverity,
    val message: String,
)

data class PlateCandidateUi(
    val plate: String,
    val confidence: Float,
    val sourceLabel: String,
    val framePreviewBase64: String? = null,
    val bboxX: Float? = null,
    val bboxY: Float? = null,
    val bboxW: Float? = null,
    val bboxH: Float? = null,
)

data class SubmitConfirmUiState(
    val mediaItems: List<StagedMediaUi> = emptyList(),
    val metadataSummary: String = "2 张原图 · EXIF 完整 · 间隔 13.4s · GPS 偏移 4m",
    val plate: String? = null,
    val plateConfirmed: Boolean = false,
    val plateStale: Boolean = false,
    val isRecognizingPlate: Boolean = false,
    val locationText: String = "",
    val regionLabel: String = "",
    val wgsCoordinateLabel: String? = null,
    val description: String = "",
    val descriptionExpanded: Boolean = false,
    val precheckPassed: Boolean = true,
    val precheckWarnings: List<PrecheckWarningUi> = emptyList(),
    val isUploading: Boolean = false,
    val uploadProgress: Float = 0f,
)

@Composable
fun SubmitConfirmScreen(
    state: SubmitConfirmUiState,
    onBack: () -> Unit,
    onSaveDraft: () -> Unit,
    onAddMoreMedia: () -> Unit,
    onRemoveMedia: (String) -> Unit,
    onRecognizePlate: () -> Unit,
    onOpenPlateSheet: () -> Unit,
    onOpenMapPicker: () -> Unit,
    onToggleDescription: () -> Unit,
    onDescriptionChange: (String) -> Unit,
    onOpenPrecheckSheet: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors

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
                text = "确认提交证据",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            TextButton(onClick = onSaveDraft, enabled = !state.isUploading) {
                Text(text = "存草稿", style = MaterialTheme.typography.labelLarge)
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp),
                    ) {
                        itemsIndexed(state.mediaItems, key = { _, item -> item.id }) { _, item ->
                            StagedMediaTile(
                                item = item,
                                onRemove = { onRemoveMedia(item.id) },
                            )
                        }
                        if (state.mediaItems.size < 10) {
                            item {
                                Surface(
                                    modifier = Modifier
                                        .size(width = 84.dp, height = 96.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(onClick = onAddMoreMedia),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = "继续补拍或导入",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(24.dp),
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "补拍/导入",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        text = state.metadataSummary,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TabularNumberFeature),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                }
            }

            item {
                InsetGroupedSection {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenPlateSheet)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "车辆号牌",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Surface(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(enabled = !state.isRecognizingPlate, onClick = onRecognizePlate),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (state.isRecognizingPlate) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 1.8.dp,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoAwesome,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    Text(
                                        text = if (state.isRecognizingPlate) "云端识别中…" else "云端一键识牌",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LicensePlateBadge(
                                plate = state.plate,
                                size = PlateBadgeSize.Hero,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val caption = when {
                                    state.plateStale -> "媒体已变 · 需重识"
                                    state.plateConfirmed && !state.plate.isNullOrBlank() -> "已确认 · 修改"
                                    else -> "手动录入"
                                }
                                Text(
                                    text = caption,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (state.plateStale) ext.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    InsetHairlineDivider(startIndent = 16.dp)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenMapPicker)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "停车地点",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = state.locationText.ifBlank { "点击在地图上选取或检索停车地点" },
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (state.locationText.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                                ),
                                color = if (state.locationText.isNotBlank()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (state.regionLabel.isNotBlank() || state.wgsCoordinateLabel != null) {
                                Text(
                                    text = listOfNotNull(
                                        state.regionLabel.takeIf { it.isNotBlank() },
                                        state.wgsCoordinateLabel,
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TabularNumberFeature),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    InsetHairlineDivider(startIndent = 16.dp)

                    Column(modifier = Modifier.fillMaxWidth().animateContentSize(zhengshenGentleSpring())) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onToggleDescription)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (state.description.isBlank()) "补充说明（选填）" else state.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (state.description.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (state.descriptionExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        AnimatedVisibility(visible = state.descriptionExpanded) {
                            TextField(
                                value = state.description,
                                onValueChange = onDescriptionChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                                minLines = 2,
                                maxLines = 4,
                                shape = RoundedCornerShape(12.dp),
                                placeholder = {
                                    Text("例如：占用人行横道或非机动车道（不超过 500 字）")
                                },
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                            )
                        }
                    }
                }
            }

            item {
                val passed = state.precheckPassed && state.precheckWarnings.isEmpty()
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenPrecheckSheet),
                    shape = RoundedCornerShape(12.dp),
                    color = if (passed) ext.successContainer else ext.warningContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (passed) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = if (passed) ext.onSuccessContainer else ext.onWarningContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (passed) {
                                "上传前预检通过 · 已满足基础证据形式要求"
                            } else {
                                "发现 ${state.precheckWarnings.size} 项预检提示 · 点击查看说明"
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = if (passed) ext.onSuccessContainer else ext.onWarningContainer,
                            modifier = Modifier.weight(1f),
                        )
                        if (!passed) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = ext.onWarningContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            item {
                ComplianceDisclaimerFooter()
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            tonalElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                HorizontalDivider(thickness = 0.5.dp, color = ext.hairline)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.isUploading) {
                        val percent = (state.uploadProgress.coerceIn(0f, 1f) * 100).toInt()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "正在原字节上传证据包…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "$percent%",
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TabularNumberFeature),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { state.uploadProgress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        )
                    } else {
                        Button(
                            onClick = onSubmit,
                            enabled = state.mediaItems.isNotEmpty() && !state.plate.isNullOrBlank() && state.locationText.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
                            Text(
                                text = "确认提交证据包",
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
private fun StagedMediaTile(
    item: StagedMediaUi,
    onRemove: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = 108.dp, height = 96.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF283548), Color(0xFF17202D)),
                ),
            ),
    ) {
        if (!item.filePath.isNullOrBlank()) {
            AsyncImage(
                model = File(item.filePath),
                contentDescription = item.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (item.isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(Color(0xA6000000))
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "移除媒体",
                tint = Color.White,
                modifier = Modifier.size(14.dp),
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color(0x88090B10))
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.durationLabel ?: item.timestampLabel,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TabularNumberFeature),
                color = Color.White,
                maxLines = 1,
            )
            if (item.hasExif) {
                Text(
                    text = "EXIF",
                    style = MaterialTheme.typography.labelSmall,
                    color = ZhengshenTheme.colors.cameraEmerald,
                )
            }
        }
    }
}

@Composable
fun PlateConfirmSheetContent(
    candidates: List<PlateCandidateUi>,
    editedPlate: String,
    isStale: Boolean,
    degradedMessage: String?,
    onEditedPlateChange: (String) -> Unit,
    onSelectCandidate: (String) -> Unit,
    onConfirmPlate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors
    val quickProvinces = listOf("京", "沪", "粤", "浙", "苏", "川", "鲁", "渝")

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "车牌云端识别二次确认",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "请核对原图号牌并确认采用，支持手动修正",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭")
            }
        }

        if (isStale) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = ext.warningContainer,
            ) {
                Text(
                    text = "当前媒体列表已变更，以下识别结果已过期，建议重新识别。",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.onWarningContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                )
            }
        }

        if (degradedMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Text(
                    text = degradedMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                )
            }
        }

        val matchedCandidate = candidates.firstOrNull { it.plate.equals(editedPlate, ignoreCase = true) }
            ?: candidates.firstOrNull()
        val decodedPreview = remember(matchedCandidate?.framePreviewBase64) {
            val raw = matchedCandidate?.framePreviewBase64?.substringAfter("base64,", matchedCandidate.framePreviewBase64)
            if (raw.isNullOrBlank()) {
                null
            } else {
                runCatching {
                    val bytes = Base64.decode(raw, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.horizontalGradient(listOf(Color(0xFF1B2433), Color(0xFF28374E)))),
            contentAlignment = Alignment.Center,
        ) {
            if (decodedPreview != null) {
                Image(
                    bitmap = decodedPreview,
                    contentDescription = "云端识牌抽帧预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                val bx = matchedCandidate?.bboxX
                val by = matchedCandidate?.bboxY
                val bw = matchedCandidate?.bboxW
                val bh = matchedCandidate?.bboxH
                if (bx != null && by != null && bw != null && bh != null) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(
                            color = ext.cameraEmerald,
                            topLeft = Offset(size.width * bx, size.height * by),
                            size = Size(size.width * bw, size.height * bh),
                            style = Stroke(width = 2.5.dp.toPx()),
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .border(2.dp, ext.cameraEmerald, RoundedCornerShape(10.dp))
                        .padding(6.dp),
                ) {
                    LicensePlateBadge(plate = editedPlate.ifBlank { null }, size = PlateBadgeSize.Hero)
                }
            }
        }

        if (candidates.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                candidates.forEach { item ->
                    val selected = item.plate.equals(editedPlate, ignoreCase = true)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectCandidate(item.plate) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                LicensePlateBadge(plate = item.plate, size = PlateBadgeSize.Compact)
                                Text(
                                    text = item.sourceLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = String.format(Locale.US, "%.0f%%", item.confidence * 100f),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = TabularNumberFeature,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        TextField(
            value = editedPlate,
            onValueChange = { onEditedPlateChange(it.uppercase()) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            placeholder = { Text("输入或修正完整车牌号（如 京AT0001）") },
            textStyle = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = TabularNumberFeature),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(quickProvinces) { _, province ->
                Surface(
                    modifier = Modifier
                        .size(width = 42.dp, height = 38.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val rest = if (editedPlate.isNotEmpty() && editedPlate.first().code > 127) {
                                editedPlate.drop(1)
                            } else {
                                editedPlate
                            }
                            onEditedPlateChange(province + rest)
                        },
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = province,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        Button(
            onClick = onConfirmPlate,
            enabled = editedPlate.trim().length >= 7,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                text = "确认采用此号牌",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

@Composable
fun PrecheckDetailSheetContent(
    warnings: List<PrecheckWarningUi>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "上传前轻量预检提示", style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭")
            }
        }
        warnings.forEach { warning ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DefectSeverityPill(severity = warning.severity)
                Text(
                    text = warning.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun DuplicateNoticeSheetContent(
    existingPackageNo: String,
    remark: String,
    onOpenExisting: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.size(52.dp),
            shape = CircleShape,
            color = ext.warningContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = ext.onWarningContainer,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Text(
            text = "已存在相同或重复时段证据",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "$remark（关联案件 $existingPackageNo）",
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TabularNumberFeature),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("留在此页")
            }
            Button(
                onClick = onOpenExisting,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("查看已有案件")
            }
        }
    }
}
