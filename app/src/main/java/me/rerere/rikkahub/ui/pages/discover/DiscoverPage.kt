package me.rerere.rikkahub.ui.pages.discover

import androidx.compose.ui.input.nestedscroll.nestedScroll
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.common.FeatureConfig
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.discover.ui.components.ScheduleCard
import me.rerere.rikkahub.discover.ui.ScheduleViewModel
import me.rerere.rikkahub.ui.pages.assistant.AssistantVM
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.androidx.compose.koinViewModel
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.ui.components.ui.BetaBadge
import me.rerere.rikkahub.ui.components.ui.ChatModelWarningBanner
import me.rerere.rikkahub.ui.components.ui.ProviderConfigWarningCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverPage() {
    val navController = LocalNavController.current

    // 获取日程 ViewModel
    val scheduleViewModel: ScheduleViewModel = koinViewModel()
    val progress by scheduleViewModel.todayProgress.collectAsState()
    val completedCount by scheduleViewModel.todayCompletedCount.collectAsState()
    val unfinishedCount by scheduleViewModel.unfinishedCount.collectAsState()
    val allPendingSchedules by scheduleViewModel.allPendingSchedules.collectAsState()

    // 获取设置状态
    val assistantVm: AssistantVM = koinViewModel()
    val settings by assistantVm.settings.collectAsStateWithLifecycle()

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.discover_page_title),
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 配置提醒
            if (settings.isNotConfigured()) {
                item {
                    ProviderConfigWarningCard(navController)
                }
            }else {
                // 如果已经配置了 Provider，但默认聊天模型无效（比如被删了或者没选）
                val noDefaultChatModel = settings.findModelById(settings.chatModelId) == null
                if (noDefaultChatModel) {
                    item {
                        ChatModelWarningBanner(navController)
                    }
                }
            }

            // 1. 智能日程卡片
            item {
                ScheduleCard(
                    progress = progress,
                    completedCount = completedCount,
                    unfinishedCount = unfinishedCount,
                    recentTasks = allPendingSchedules,
                    onClick = {
                        navController.navigate(Screen.Schedule)
                    }
                )
            }

            // 2. 阅读功能 (隐藏中)
            if (FeatureConfig.enableSoulfulReading) {
                item {
                    DiscoverItem(
                        title = stringResource(me.rerere.rikkahub.discover.R.string.discover_reading_title),
                        description = stringResource(me.rerere.rikkahub.discover.R.string.discover_reading_desc),
                        icon = { Icon(Icons.Rounded.AutoStories, null, tint = MaterialTheme.colorScheme.primary) },
                        onClick = {
                            navController.navigate(Screen.BookShelf)
                        }
                    )
                }
            }

            // 3. Token 消耗统计
            item {
                DiscoverItem(
                    title = stringResource(R.string.discover_token_usage_title),
                    description = stringResource(R.string.discover_token_usage_desc),
                    icon = { Icon(Icons.Rounded.Token, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        navController.navigate(Screen.TokenReport)
                    }
                )
            }

            // 4. 收藏
            item {
                DiscoverItem(
                    title = stringResource(R.string.menu_page_favorites),
                    description = stringResource(R.string.favorites_page_title),
                    icon = { Icon(Icons.Rounded.Star, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        navController.navigate(Screen.Favorites)
                    }
                )
            }

            // 5. 现有功能：日记
            item {
                DiscoverItem(
                    title = stringResource(R.string.discover_page_diary),
                    description = stringResource(R.string.discover_page_diary_desc),
                    icon = { Icon(Icons.Rounded.Book, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        navController.navigate(Screen.DiaryList())
                    }
                )
            }

            // 6. 新增：小时光（朋友圈）
            item {
                DiscoverItem(
                    title = stringResource(R.string.discover_page_hour_light),
                    description = stringResource(R.string.discover_page_hour_light_desc),
                    icon = { Icon(Icons.Rounded.WbSunny, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        navController.navigate(Screen.HourLight)
                    }
                )
            }

            // 7. 小机电台
            item {
                DiscoverItem(
                    title = stringResource(R.string.radio_discover_title),
                    description = stringResource(R.string.radio_discover_desc),
                    icon = { Icon(Icons.Rounded.Radio, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        navController.navigate(Screen.RadioHome)
                    }
                )
            }

            // 8. 拓展中心（扩展创建 / 导入 / 权限 / 卸载，2026-11-18 从设置-小应用拆分；
            // 2026-11-19 由「应用中心」改名）
            item {
                DiscoverItem(
                    title = stringResource(R.string.extension_center_title),
                    description = stringResource(R.string.extension_center_discover_desc),
                    icon = { Icon(Icons.Rounded.Apps, null, tint = MaterialTheme.colorScheme.primary) },
                    badge = { BetaBadge() },
                    onClick = {
                        navController.navigate(Screen.ExtensionWorkshop)
                    }
                )
            }
        }
    }
}

@Composable
private fun DiscoverItem(
    title: String,
    description: String,
    icon: @Composable () -> Unit,
    badge: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = AppShapes.CardLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(40.dp),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (badge != null) {
                        badge()
                    }
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
