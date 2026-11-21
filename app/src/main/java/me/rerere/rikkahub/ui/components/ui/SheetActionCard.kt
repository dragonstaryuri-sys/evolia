package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.sheetNestedItemColor

/**
 * 弹层内操作行卡片（Phase 2.5 抽取，消息操作弹层家族 K5）。
 *
 * 收敛自 ChatMessageActionsSheet 与 VoiceMessageActionsSheet 两套逐行复制的操作卡：
 * CardMedium 形状 + 弹层嵌套项色（深色 Lowest）+ 16dp 间距/内边距。
 * [destructive] 使用 errorContainer 容器；图标/文字色默认取容器内容色，可单独覆盖。
 */
@Composable
fun SheetActionCard(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    iconTint: Color? = null,
    labelColor: Color? = null,
) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = AppShapes.CardMedium,
        colors = CardDefaults.cardColors(
            containerColor = if (destructive) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                sheetNestedItemColor()
            }
        )
    ) {
        val contentColor = LocalContentColor.current
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth()
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.padding(4.dp),
                tint = iconTint ?: contentColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = labelColor ?: contentColor
            )
        }
    }
}
