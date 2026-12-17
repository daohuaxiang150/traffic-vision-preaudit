package com.zhengshen.citizen.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.ui.components.InsetGroupedSection
import com.zhengshen.citizen.ui.components.InsetHairlineDivider
import com.zhengshen.citizen.ui.components.LicensePlateBadge
import com.zhengshen.citizen.ui.components.PlateBadgeSize
import com.zhengshen.citizen.ui.theme.ZhengshenTheme

enum class RecordFilterTab(val label: String) {
    ALL("全部"),
    IN_PROGRESS("处理中"),
    RETURNED("待补正"),
    ADOPTED("已采信"),
    DRAFTS("草稿箱"),
}

data class DraftItemUi(
    val draftId: String,
    val plate: String?,
    val locationText: String,
    val mediaCount: Int,
    val statusText: String,
    val updatedLabel: String,
)

data class MyReportsUiState(
    val selectedFilter: RecordFilterTab = RecordFilterTab.ALL,
    val searchPlate: String = "",
    val packages: List<RecentPackageSummaryUi> = emptyList(),
    val drafts: List<DraftItemUi> = emptyList(),
)

@Composable
fun MyReportsScreen(
    state: MyReportsUiState,
    onSelectFilter: (RecordFilterTab) -> Unit,
    onSearchPlateChange: (String) -> Unit,
    onOpenPackageDetail: (String) -> Unit,
    onRetryDraft: (String) -> Unit,
    onResumeDraft: (String) -> Unit,
    onDeleteDraft: (String) -> Unit,
    contentBottomPadding: PaddingValues = PaddingValues(bottom = 24.dp),
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = contentBottomPadding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                text = "我的举报",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }

        item {
            TextField(
                value = state.searchPlate,
                onValueChange = onSearchPlateChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = CircleShape,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                placeholder = {
                    Text(
                        text = "按车牌号筛选记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline,
                    )
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(RecordFilterTab.entries) { tab ->
                    val active = tab == state.selectedFilter
                    val label = if (tab == RecordFilterTab.DRAFTS && state.drafts.isNotEmpty()) {
                        "${tab.label} ${state.drafts.size}"
                    } else {
                        tab.label
                    }
                    Surface(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onSelectFilter(tab) },
                        shape = CircleShape,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }

        if (state.selectedFilter == RecordFilterTab.DRAFTS) {
            item {
                InsetGroupedSection(title = "离线草稿与弱网重传队列") {
                    if (state.drafts.isEmpty()) {
                        EmptyListBlock(
                            title = "草稿箱为空",
                            subtitle = "弱网未上传成功或手动暂存的证据包会安全保存在这里",
                        )
                    } else {
                        state.drafts.forEachIndexed { index, draft ->
                            if (index > 0) InsetHairlineDivider(startIndent = 16.dp)
                            DraftQueueRow(
                                draft = draft,
                                onRetry = { onRetryDraft(draft.draftId) },
                                onResume = { onResumeDraft(draft.draftId) },
                                onDelete = { onDeleteDraft(draft.draftId) },
                            )
                        }
                    }
                }
            }
        } else {
            item {
                InsetGroupedSection {
                    if (state.packages.isEmpty()) {
                        EmptyListBlock(
                            title = "暂无符合条件的举报记录",
                            subtitle = "可切换状态筛选或回到首页发起新的合规取证",
                        )
                    } else {
                        state.packages.forEachIndexed { index, pkg ->
                            if (index > 0) InsetHairlineDivider(startIndent = 16.dp)
                            RecentPackageRow(
                                item = pkg,
                                onClick = { onOpenPackageDetail(pkg.packageId) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DraftQueueRow(
    draft: DraftItemUi,
    onRetry: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val ext = ZhengshenTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onResume)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LicensePlateBadge(plate = draft.plate, size = PlateBadgeSize.Compact)
            Surface(shape = CircleShape, color = ext.warningContainer) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudUpload,
                        contentDescription = null,
                        tint = ext.onWarningContainer,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = draft.statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.onWarningContainer,
                    )
                }
            }
        }
        Text(
            text = "${draft.locationText.ifBlank { "待选停车位置" }} · ${draft.mediaCount} 件原件 · ${draft.updatedLabel}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除草稿",
                    tint = ext.danger,
                    modifier = Modifier.size(20.dp),
                )
            }
            TextButton(onClick = onResume) {
                Text("继续编辑")
            }
            TextButton(onClick = onRetry) {
                Text("立即重传")
            }
        }
    }
}

@Composable
private fun EmptyListBlock(
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
