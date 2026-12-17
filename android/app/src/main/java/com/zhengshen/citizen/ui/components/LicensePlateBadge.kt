package com.zhengshen.citizen.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhengshen.citizen.ui.theme.TabularNumberFeature
import com.zhengshen.citizen.ui.theme.ZhengshenTheme

enum class PlateBadgeSize {
    Compact,
    Medium,
    Hero,
}

@Composable
fun LicensePlateBadge(
    plate: String?,
    modifier: Modifier = Modifier,
    size: PlateBadgeSize = PlateBadgeSize.Medium,
    placeholder: String = "待识别或录入车牌",
) {
    val clean = plate?.trim()?.uppercase().orEmpty()
    val compactClean = clean.replace("·", "").replace(" ", "").replace("-", "")
    val isEmpty = compactClean.isEmpty()
    val isEv = compactClean.length >= 8
    val displayPlate = when {
        isEmpty -> placeholder
        compactClean.length >= 3 && !clean.contains("·") -> "${compactClean.take(2)}·${compactClean.drop(2)}"
        else -> clean
    }

    val extended = ZhengshenTheme.colors
    val containerColor = when {
        isEmpty -> MaterialTheme.colorScheme.surfaceContainerLow
        isEv -> extended.plateGreenBg
        else -> extended.plateBlueBg
    }
    val contentColor = when {
        isEmpty -> MaterialTheme.colorScheme.onSurfaceVariant
        isEv -> extended.plateGreenFg
        else -> extended.plateBlueFg
    }
    val border = when {
        isEmpty -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        isEv -> BorderStroke(1.dp, extended.plateGreenAccent)
        else -> BorderStroke(1.dp, extended.plateBlueFg.copy(alpha = 0.28f))
    }

    val horizontalPadding = when (size) {
        PlateBadgeSize.Compact -> 8.dp
        PlateBadgeSize.Medium -> 10.dp
        PlateBadgeSize.Hero -> 14.dp
    }
    val verticalPadding = when (size) {
        PlateBadgeSize.Compact -> 3.dp
        PlateBadgeSize.Medium -> 5.dp
        PlateBadgeSize.Hero -> 7.dp
    }
    val textSize = when (size) {
        PlateBadgeSize.Compact -> 13.sp
        PlateBadgeSize.Medium -> 15.sp
        PlateBadgeSize.Hero -> 20.sp
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        border = border,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = displayPlate,
                color = contentColor,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = textSize,
                    lineHeight = (textSize.value + 5f).sp,
                    fontWeight = if (isEmpty) FontWeight.Medium else FontWeight.Bold,
                    letterSpacing = if (isEmpty) 0.sp else 0.8.sp,
                    fontFeatureSettings = TabularNumberFeature,
                ),
                maxLines = 1,
            )
        }
    }
}
