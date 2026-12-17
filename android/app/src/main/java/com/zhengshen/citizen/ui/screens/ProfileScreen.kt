package com.zhengshen.citizen.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.ui.components.ComplianceDisclaimerFooter
import com.zhengshen.citizen.ui.components.InsetActionRow
import com.zhengshen.citizen.ui.components.InsetGroupedSection
import com.zhengshen.citizen.ui.components.InsetHairlineDivider
import com.zhengshen.citizen.ui.theme.ZhengshenTheme

data class ProfileUiState(
    val realName: String = "王市民",
    val username: String = "citizen01",
    val serverBaseUrl: String = "http://127.0.0.1:8080",
    val serverOnline: Boolean = true,
    val regionCacheSummary: String = "全国区划已缓存（24h 有效）",
    val amapPrivacySummary: String = "未配置 Key · 自动离线选点",
)

@Composable
fun ProfileScreen(
    state: ProfileUiState,
    onEditServerUrl: () -> Unit,
    onRefreshRegions: () -> Unit,
    onManageMapPrivacy: () -> Unit,
    onLogout: () -> Unit,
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
            top = 12.dp,
            bottom = contentBottomPadding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                text = "我的",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }

        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = state.realName.take(1).ifBlank { "市" },
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = state.realName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "@${state.username} · 市民采集账号",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            InsetGroupedSection(title = "连接与数据") {
                InsetActionRow(
                    title = "云端服务地址",
                    subtitle = state.serverBaseUrl,
                    leadingIcon = Icons.Rounded.Dns,
                    trailingContent = {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (state.serverOnline) ext.success else ext.warning),
                        )
                    },
                    onClick = onEditServerUrl,
                )
                InsetHairlineDivider(startIndent = 52.dp)
                InsetActionRow(
                    title = "全国行政区划缓存",
                    subtitle = state.regionCacheSummary,
                    leadingIcon = Icons.Rounded.Sync,
                    onClick = onRefreshRegions,
                )
                InsetHairlineDivider(startIndent = 52.dp)
                InsetActionRow(
                    title = "地图隐私与选点模式",
                    subtitle = state.amapPrivacySummary,
                    leadingIcon = Icons.Rounded.Map,
                    onClick = onManageMapPrivacy,
                )
            }
        }

        item {
            InsetGroupedSection(title = "规范与账号") {
                InsetActionRow(
                    title = "纯云端预审与原件保护说明",
                    subtitle = "原始照片与视频不压缩、不烧录标记，终审由民警人工签发",
                    leadingIcon = Icons.Rounded.Policy,
                    showChevron = false,
                )
                InsetHairlineDivider(startIndent = 52.dp)
                InsetActionRow(
                    title = "退出登录",
                    leadingIcon = Icons.AutoMirrored.Rounded.Logout,
                    destructive = true,
                    showChevron = false,
                    onClick = onLogout,
                )
            }
        }

        item {
            ComplianceDisclaimerFooter()
        }
    }
}
