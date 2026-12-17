package com.zhengshen.citizen.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.data.remote.dto.AdminRegionNodeDto
import com.zhengshen.citizen.data.remote.dto.LocationSearchItemDto
import com.zhengshen.citizen.ui.theme.ZhengshenTheme
import com.zhengshen.citizen.ui.theme.rememberReducedMotion
import com.zhengshen.citizen.ui.theme.tabCrossfadeSpec

data class SelectedRegionPath(
    val code: String,
    val province: String,
    val city: String,
    val district: String,
    val centerLng: Double,
    val centerLat: Double,
) {
    val label: String
        get() = listOf(province, city, district)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")
}

@Composable
fun RegionPickerSheetContent(
    tree: List<AdminRegionNodeDto>,
    isLoading: Boolean,
    errorMessage: String?,
    onSelectRegion: (SelectedRegionPath) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedProvince by remember(tree) { mutableStateOf<AdminRegionNodeDto?>(null) }
    var selectedCity by remember(tree) { mutableStateOf<AdminRegionNodeDto?>(null) }
    var activeLevel by remember { mutableIntStateOf(0) }
    val reducedMotion = rememberReducedMotion()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "全国行政区划选择", style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RegionLevelChip(
                text = selectedProvince?.name ?: "选择省份",
                selected = activeLevel == 0,
                onClick = { activeLevel = 0 },
            )
            if (selectedProvince != null) {
                RegionLevelChip(
                    text = selectedCity?.name ?: "选择城市",
                    selected = activeLevel == 1,
                    onClick = { activeLevel = 1 },
                )
            }
            if (selectedCity != null) {
                RegionLevelChip(
                    text = "选择区县",
                    selected = activeLevel == 2,
                    onClick = { activeLevel = 2 },
                )
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = ZhengshenTheme.colors.hairline)

        when {
            isLoading -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(strokeWidth = 2.5.dp)
            }
            errorMessage != null && tree.isEmpty() -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> AnimatedContent(
                targetState = activeLevel,
                transitionSpec = { tabCrossfadeSpec(reducedMotion) },
                label = "regionLevel",
            ) { level ->
                val list = when (level) {
                    0 -> tree
                    1 -> selectedProvince?.children.orEmpty()
                    else -> selectedCity?.children.orEmpty()
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 380.dp),
                ) {
                    items(list, key = { it.code }) { node ->
                        val isCurrent = (level == 0 && node.code == selectedProvince?.code) ||
                            (level == 1 && node.code == selectedCity?.code)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    when (level) {
                                        0 -> {
                                            selectedProvince = node
                                            selectedCity = null
                                            if (node.children.isEmpty()) {
                                                onSelectRegion(
                                                    SelectedRegionPath(
                                                        code = node.code,
                                                        province = node.name,
                                                        city = "",
                                                        district = "",
                                                        centerLng = node.centerLng,
                                                        centerLat = node.centerLat,
                                                    ),
                                                )
                                            } else {
                                                activeLevel = 1
                                            }
                                        }
                                        1 -> {
                                            selectedCity = node
                                            if (node.children.isEmpty()) {
                                                onSelectRegion(
                                                    SelectedRegionPath(
                                                        code = node.code,
                                                        province = selectedProvince?.name.orEmpty(),
                                                        city = node.name,
                                                        district = "",
                                                        centerLng = node.centerLng,
                                                        centerLat = node.centerLat,
                                                    ),
                                                )
                                            } else {
                                                activeLevel = 2
                                            }
                                        }
                                        else -> {
                                            onSelectRegion(
                                                SelectedRegionPath(
                                                    code = node.code,
                                                    province = selectedProvince?.name.orEmpty(),
                                                    city = selectedCity?.name.orEmpty(),
                                                    district = node.name,
                                                    centerLng = node.centerLng,
                                                    centerLat = node.centerLat,
                                                ),
                                            )
                                        }
                                    }
                                }
                                .padding(vertical = 13.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = node.name,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = ZhengshenTheme.colors.hairline)
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun RegionLevelChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
fun LocationSearchSheetContent(
    query: String,
    items: List<LocationSearchItemDto>,
    isSearching: Boolean,
    sourceLabel: String?,
    onQueryChange: (String) -> Unit,
    onSelectPoi: (LocationSearchItemDto) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "搜索停车地点", style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭")
            }
        }

        TextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingIcon = {
                if (isSearching) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清空", modifier = Modifier.size(18.dp))
                    }
                }
            },
            placeholder = { Text("输入道路、地标、地铁口或商圈") },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )

        if (!sourceLabel.isNullOrBlank() && items.isNotEmpty()) {
            Text(
                text = "检索来源：$sourceLabel · 共 ${items.size} 条结果",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 360.dp),
        ) {
            if (items.isEmpty() && !isSearching) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (query.isBlank()) "输入关键词即可按道路或地标检索 WGS-84 坐标" else "未匹配到相关地点，请换个关键词重试",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(items) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectPoi(item) }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(20.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOf(item.province, item.city, item.districtName, item.address)
                                    .filter { it.isNotBlank() }
                                    .distinct()
                                    .joinToString(" "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = ZhengshenTheme.colors.hairline)
                }
            }
        }
    }
}
