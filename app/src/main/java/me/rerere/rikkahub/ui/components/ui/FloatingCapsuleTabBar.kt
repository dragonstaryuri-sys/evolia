package me.rerere.rikkahub.ui.components.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.AppShapes

/**
 * 底部浮动胶囊 tab bar（Phase 3 抽取，收敛 5 套逐行复制的实现）。
 *
 * 使用规则（2026-11-21 拍板「分层保留」）：底部胶囊只用于**场景/视图切换**
 * （日记视图、电台栏目、模式/世界书、提供商三区）；设置分区请用 [SettingsTabRow]。
 *
 * @param fab 需要与胶囊同层显示的操作按钮（如新增），用 `Modifier.align(Alignment.CenterEnd)`
 */
@Composable
fun FloatingCapsuleTabBar(
    modifier: Modifier = Modifier,
    fab: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp)
    ) {
        Surface(
            modifier = Modifier.align(Alignment.Center),
            shape = AppShapes.CardLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier.padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                content = content
            )
        }
        fab?.invoke(this)
    }
}

/** 胶囊 tab 的单个图标按钮：选中态 primaryContainer 圆底，未选中可点击切换。 */
@Composable
fun RowScope.CapsuleTab(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String?,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .then(
                if (selected) {
                    Modifier.background(MaterialTheme.colorScheme.primaryContainer)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(24.dp)
        )
    }
}

/**
 * 内联胶囊 tab 容器：与 [FloatingCapsuleTabBar] 同款视觉，但不悬浮、
 * 不吸底，用于页面内容顶部需要「场景/视图切换」的文字胶囊分组
 * （如拓展中心的 市场 / 我的拓展 / 草稿箱）。
 */
@Composable
fun CapsuleTabRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = AppShapes.CardLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = content
        )
    }
}

/** 文字胶囊 tab：选中态 primaryContainer 胶囊底，未选中透明；等宽平分。 */
@Composable
fun RowScope.CapsuleTextTab(
    selected: Boolean,
    onClick: () -> Unit,
    text: String,
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            Color.Transparent
        },
        label = "capsuleTextTabContainer"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "capsuleTextTabContent"
    )
    Surface(
        onClick = { if (!selected) onClick() },
        shape = AppShapes.ButtonPill,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.weight(1f)
    ) {
        Box(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
