package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** 顶部设置分区 tab 的一项。 */
data class SettingsTabItem(
    val title: String,
    val icon: ImageVector? = null,
)

/**
 * 顶部设置分区 tab（Phase 3 抽取，统一 PrimaryTabRow/SecondaryTabRow/TabRow 三种实现）。
 *
 * 使用规则（2026-11-21 拍板「分层保留」）：顶部 tab 只用于**同一对象的设置分区**
 * （语音 TTS/ASR、MCP、拓展工作坊、沙箱文件、记忆）；场景切换请用 [FloatingCapsuleTabBar]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTabRow(
    tabs: List<SettingsTabItem>,
    selectedTabIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Transparent,
) {
    SecondaryTabRow(
        selectedTabIndex = selectedTabIndex,
        modifier = modifier,
        containerColor = containerColor,
    ) {
        tabs.forEachIndexed { index, item ->
            Tab(
                selected = selectedTabIndex == index,
                onClick = { onTabSelected(index) },
                text = { Text(item.title) },
                icon = item.icon?.let { icon ->
                    {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            )
        }
    }
}
