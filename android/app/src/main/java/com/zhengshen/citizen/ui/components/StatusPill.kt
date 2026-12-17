package com.zhengshen.citizen.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.zhengshen.citizen.ui.theme.ZhengshenTheme

enum class UiPackageStatus {
    UPLOADED,
    DUPLICATE_BLOCKED,
    METADATA_PARSED,
    RULE_CHECKED,
    PREAUDIT_COMPLETED,
    PREAUDIT_FAILED,
    QUEUED,
    REVIEWING,
    ADOPTED,
    RETURNED_FOR_CORRECTION,
    REJECTED,
}

enum class UiDefectSeverity {
    HARD,
    RISK,
    SOFT,
}

@Composable
fun PackageStatusPill(
    status: UiPackageStatus,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val onPrimaryContainer = MaterialTheme.colorScheme.onPrimaryContainer
    val neutralContainer = MaterialTheme.colorScheme.surfaceContainerLow
    val onNeutral = MaterialTheme.colorScheme.onSurfaceVariant

    val (label, icon, bg, fg) = when (status) {
        UiPackageStatus.UPLOADED,
        UiPackageStatus.METADATA_PARSED,
        UiPackageStatus.RULE_CHECKED,
        UiPackageStatus.PREAUDIT_COMPLETED,
        -> Quadruple("云端预审中", Icons.Rounded.AutoAwesome, primaryContainer, onPrimaryContainer)

        UiPackageStatus.QUEUED -> Quadruple("待民警复核", Icons.Rounded.Schedule, primaryContainer, onPrimaryContainer)
        UiPackageStatus.REVIEWING -> Quadruple("民警复核中", Icons.Rounded.HourglassTop, primaryContainer, onPrimaryContainer)
        UiPackageStatus.ADOPTED -> Quadruple("已采信", Icons.Rounded.CheckCircle, ext.successContainer, ext.onSuccessContainer)
        UiPackageStatus.RETURNED_FOR_CORRECTION -> Quadruple("待补正退回", Icons.Rounded.Replay, ext.warningContainer, ext.onWarningContainer)
        UiPackageStatus.REJECTED -> Quadruple("不予采信", Icons.Rounded.Block, ext.dangerContainer, ext.onDangerContainer)
        UiPackageStatus.DUPLICATE_BLOCKED -> Quadruple("重复证据", Icons.Rounded.ContentCopy, ext.warningContainer, ext.onWarningContainer)
        UiPackageStatus.PREAUDIT_FAILED -> Quadruple("预审异常", Icons.Rounded.ErrorOutline, neutralContainer, onNeutral)
    }

    SemanticPill(
        label = label,
        icon = icon,
        containerColor = bg,
        contentColor = fg,
        modifier = modifier,
    )
}

@Composable
fun DefectSeverityPill(
    severity: UiDefectSeverity,
    modifier: Modifier = Modifier,
) {
    val ext = ZhengshenTheme.colors
    val (label, icon, bg, fg) = when (severity) {
        UiDefectSeverity.HARD -> Quadruple("硬性缺失", Icons.Rounded.ErrorOutline, ext.dangerContainer, ext.onDangerContainer)
        UiDefectSeverity.RISK -> Quadruple("风险核验", Icons.Rounded.GppMaybe, ext.warningContainer, ext.onWarningContainer)
        UiDefectSeverity.SOFT -> Quadruple("质量提示", Icons.Rounded.Info, MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.colorScheme.onSurfaceVariant)
    }

    SemanticPill(
        label = label,
        icon = icon,
        containerColor = bg,
        contentColor = fg,
        modifier = modifier,
    )
}

@Composable
fun SemanticPill(
    label: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)
