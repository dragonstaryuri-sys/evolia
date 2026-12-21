package me.rerere.rikkahub.ui.pages.home

import me.rerere.rikkahub.ui.theme.AppShapes
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Velocity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.ui.components.ui.ItemPosition
import me.rerere.rikkahub.ui.components.ui.PhysicsSwipeToDelete
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.pages.assistant.AssistantVM
import me.rerere.rikkahub.ui.pages.assistant.AssistantCreationSheet
import me.rerere.rikkahub.service.UnreadRules
import me.rerere.rikkahub.ui.pages.chat.ChatListVM
import me.rerere.rikkahub.ui.pages.discover.DiscoverPage
import me.rerere.rikkahub.ui.pages.setting.SettingPage
import org.koin.androidx.compose.koinViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.ui.components.ui.ChatModelWarningBanner
import me.rerere.rikkahub.ui.components.ui.ProviderConfigWarningCard

enum class HomeTab {
    CHATS, DISCOVER, ME
}

@Composable
fun HomePage() {
    var currentTab by rememberSaveable { mutableStateOf(HomeTab.CHATS) }
    val navController = LocalNavController.current

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == HomeTab.CHATS,
                    onClick = { currentTab = HomeTab.CHATS },
                    icon = { Icon(Icons.Rounded.ChatBubble, null) },
                    label = { Text(stringResource(R.string.chat_page_title)) }
                )
                NavigationBarItem(
                    selected = currentTab == HomeTab.DISCOVER,
                    onClick = { currentTab = HomeTab.DISCOVER },
                    icon = { Icon(Icons.Rounded.Explore, null) },
                    label = { Text(stringResource(R.string.discover_page_title)) }
                )
                NavigationBarItem(
                    selected = currentTab == HomeTab.ME,
                    onClick = { currentTab = HomeTab.ME },
                    icon = { Icon(Icons.Rounded.Person, null) },
                    label = { Text(stringResource(R.string.settings)) }
                )
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(bottom = innerPadding.calculateBottomPadding())
                .fillMaxSize()
        ) {
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "home_tab_content"
            ) { tab ->
                when (tab) {
                    HomeTab.CHATS -> AgentListPage()
                    HomeTab.DISCOVER -> DiscoverPage()
                    HomeTab.ME -> SettingPage()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentListPage() {
    val chatVm: ChatListVM = koinViewModel()
    val assistantVm: AssistantVM = koinViewModel()
    val navController = LocalNavController.current
    val settings by assistantVm.settings.collectAsStateWithLifecycle()
    val lastMessages by chatVm.assistantsLastMessages.collectAsStateWithLifecycle()
    // 未读角标数据源：按 Agent 汇总的未读消息数量（数据库 Flow 自动驱动）
    val unreadCounts by chatVm.assistantUnreadCounts.collectAsStateWithLifecycle()

    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val repo = org.koin.compose.koinInject<me.rerere.rikkahub.core.data.repository.ConversationRepository>()

    // Import state
    var pendingImportResult by remember { mutableStateOf<me.rerere.rikkahub.utils.AssistantExportImport.ImportResult.Configurable?>(null) }
    var isImporting by remember { mutableStateOf(false) }

    val createState = useEditState<Assistant> {
        assistantVm.addAssistant(it)
    }
    val context = LocalContext.current
    val msgImported = stringResource(R.string.assistant_importer_imported_successfully)
    val msgImportFailed = stringResource(R.string.assistant_importer_import_failed_with_message)
    val msgImportError = stringResource(R.string.assistant_importer_import_error_with_message)
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val res = me.rerere.rikkahub.utils.AssistantExportImport.parseImport(uri, context)
                    when (res) {
                        is me.rerere.rikkahub.utils.AssistantExportImport.ImportResult.Success -> {
                            assistantVm.addAssistant(res.assistant)
                            toaster.show(msgImported)
                        }

                        is me.rerere.rikkahub.utils.AssistantExportImport.ImportResult.Configurable -> {
                            pendingImportResult = res
                        }

                        is me.rerere.rikkahub.utils.AssistantExportImport.ImportResult.Error -> {
                            toaster.show(String.format(msgImportFailed, res.message))
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    toaster.show(String.format(msgImportError, e.localizedMessage ?: ""))
                }
            }
        }
    }

    val mainAgents = remember(settings.assistants) {
        settings.assistants.filter { it.isMain }.distinctBy { it.id }
    }
    val otherAgents = remember(settings.assistants, mainAgents) {
        val mainIds = mainAgents.map { it.id }.toSet()
        settings.assistants.filter { !it.isMain && it.id !in mainIds }.distinctBy { it.id }
    }

    val lazyListState = rememberLazyListState()

    // ── 小应用下拉面板（参考微信：默认隐藏，列表顶部下拉唤出）──
    val density = LocalDensity.current
    val pullThresholdPx = remember(density) { with(density) { 120.dp.toPx() } }
    val flingOpenPx = remember(density) { with(density) { 700.dp.toPx() } }
    var pullFraction by remember { mutableFloatStateOf(0f) }
    var miniAppsOpen by rememberSaveable { mutableStateOf(false) }
    val pullAnimJob = remember { mutableStateOf<Job?>(null) }
    fun animateMiniAppsPull(target: Float) {
        pullAnimJob.value?.cancel()
        pullAnimJob.value = scope.launch {
            Animatable(pullFraction).animateTo(target, tween(durationMillis = 220)) {
                pullFraction = value
            }
        }
    }
    fun closeMiniAppsPanel() {
        miniAppsOpen = false
        animateMiniAppsPull(0f)
    }
    val miniAppsPullConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || miniAppsOpen) return Offset.Zero
                if (available.y < 0f && pullFraction > 0f) {
                    // 已拉出面板后向上回拖：先收回面板，再滚动列表
                    pullAnimJob.value?.cancel()
                    val newFraction = (pullFraction + available.y / pullThresholdPx).coerceAtLeast(0f)
                    val consumed = (newFraction - pullFraction) * pullThresholdPx
                    pullFraction = newFraction
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || miniAppsOpen) return Offset.Zero
                val atTop = lazyListState.firstVisibleItemIndex == 0 &&
                    lazyListState.firstVisibleItemScrollOffset == 0
                if (available.y <= 0f || !atTop) return Offset.Zero
                // 列表已在顶部仍向下拖：面板跟随手指拉出
                pullAnimJob.value?.cancel()
                val newFraction = (pullFraction + available.y / pullThresholdPx).coerceAtMost(1.4f)
                val consumed = (newFraction - pullFraction) * pullThresholdPx
                pullFraction = newFraction
                return Offset(0f, consumed)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (miniAppsOpen || pullFraction <= 0f) return Velocity.Zero
                return if (pullFraction >= 0.55f || available.y > flingOpenPx) {
                    miniAppsOpen = true
                    animateMiniAppsPull(1f)
                    available
                } else {
                    animateMiniAppsPull(0f)
                    available
                }
            }
        }
    }
    BackHandler(enabled = miniAppsOpen) { closeMiniAppsPanel() }

    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        // 精确累计 otherAgents 之前的 item 数：警示卡(0/1) + 主智能体数 + 主/其他间隔(0/1)
        val hasBanner = settings.isNotConfigured() || settings.findModelById(settings.chatModelId) == null
        val offset = (if (hasBanner) 1 else 0) + mainAgents.size +
            (if (mainAgents.isNotEmpty() && otherAgents.isNotEmpty()) 1 else 0)
        val fromIndex = from.index - offset
        val toIndex = to.index - offset

        if (fromIndex >= 0 && toIndex >= 0 && fromIndex < otherAgents.size && toIndex < otherAgents.size) {
            val newOthers = otherAgents.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
            assistantVm.updateSettings(settings.copy(assistants = mainAgents + newOthers))
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.chat_page_title),
                            fontWeight = FontWeight.Bold
                        )
                    },
                    actions = {
                        IconButton(onClick = { navController.navigate(Screen.AssistantSearch) }) {
                            Icon(Icons.Rounded.Search, contentDescription = "Search")
                        }
                        IconButton(onClick = {
                            createState.open(
                                Assistant(
                                    chatModelId = settings.chatModelId,
                                    memoryModelId = settings.memoryModelId,
                                    diaryModelId = settings.diaryModelId,
                                )
                            )
                        }) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.95f)
                    )
                )
            },
            containerColor = Color.Transparent
        ) { innerPadding ->
            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .nestedScroll(miniAppsPullConnection)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                val isNotConfigured = settings.isNotConfigured()
                if (isNotConfigured) {
                    item {
                        ProviderConfigWarningCard(navController)
                    }
                } else {
                    val noDefaultChatModel = settings.findModelById(settings.chatModelId) == null
                    if (noDefaultChatModel) {
                        item {
                            ChatModelWarningBanner(navController)
                        }
                    }
                }


                itemsIndexed(mainAgents, key = { _, assistant -> assistant.id }) { index, assistant ->
                    PhysicsSwipeToDelete(
                        onDelete = {},
                        position = if (mainAgents.size == 1) ItemPosition.ONLY else if (index == 0) ItemPosition.FIRST else if (index == mainAgents.lastIndex) ItemPosition.LAST else ItemPosition.MIDDLE,
                        deleteEnabled = false,
                        modifier = Modifier.fillMaxWidth(),
                        groupCornerRadius = 24.dp
                    ) { _ ->
                        AgentItem(
                            assistant = assistant,
                            lastMessage = lastMessages[assistant.id] ?: "",
                            unreadCount = unreadCounts[assistant.id] ?: 0,
                            onClick = {
                                scope.launch {
                                    // 轻量单列查询定位最新会话（置顶优先），禁止全量水合该助手全部会话
                                    // 只为取一条 ID（历史 OOM 根因，AGENTS.md 8.7 红线）
                                    val chatId = repo.getFirstConversationMetaIdOfAssistant(assistant.id)
                                        ?: Uuid.random()
                                    // 会话身份经路由参数显式传递（2026-11 取消全局当前助手）
                                    navController.navigate(
                                        Screen.Chat(id = chatId.toString(), assistantId = assistant.id.toString())
                                    )
                                }
                            }
                        )
                    }
                }

                if (mainAgents.isNotEmpty() && otherAgents.isNotEmpty()) {
                    item { Spacer(Modifier.height(12.dp)) }
                }

                itemsIndexed(otherAgents, key = { _, assistant -> assistant.id }) { index, assistant ->
                    val position = when {
                        otherAgents.size == 1 -> ItemPosition.ONLY
                        index == 0 -> ItemPosition.FIRST
                        index == otherAgents.lastIndex -> ItemPosition.LAST
                        else -> ItemPosition.MIDDLE
                    }

                    ReorderableItem(
                        state = reorderableState,
                        key = assistant.id
                    ) { isDragging ->
                        PhysicsSwipeToDelete(
                            position = position,
                            deleteEnabled = true,
                            onDelete = {
                                assistantVm.removeAssistant(assistant)
                                toaster.show(
                                    message = context.getString(R.string.assistant_deleted, assistant.name),
                                    action = me.rerere.rikkahub.ui.components.ui.ToastAction(
                                        label = context.getString(R.string.undo),
                                        onClick = { assistantVm.undoRemoveAssistant(assistant) }
                                    )
                                )
                            },
                            modifier = Modifier
                                .scale(if (isDragging) 0.95f else 1f)
                                .fillMaxWidth(),
                            groupCornerRadius = 24.dp
                        ) { _ ->
                            AgentItem(
                                assistant = assistant,
                                lastMessage = lastMessages[assistant.id] ?: "",
                                unreadCount = unreadCounts[assistant.id] ?: 0,
                                onClick = {
                                    scope.launch {
                                        // 轻量单列查询定位默认会话（置顶优先，与 getConversationsOfAssistant 列表序一致），
                                        // 禁止为取一条 ID 全量水合该助手全部会话（AGENTS.md 8.7 红线，与主智能体分支同规则）
                                        val chatId = repo.getFirstConversationMetaIdOfAssistant(assistant.id)
                                            ?: Uuid.random()
                                        // 会话身份经路由参数显式传递（2026-11 取消全局当前助手）
                                        navController.navigate(
                                            Screen.Chat(id = chatId.toString(), assistantId = assistant.id.toString())
                                        )
                                    }
                                },
                                onCopy = { assistantVm.copyAssistant(assistant) },
                                dragHandle = {
                                    IconButton(
                                        onClick = {},
                                        modifier = Modifier.longPressDraggableHandle(
                                            onDragStarted = { },
                                            onDragStopped = { }
                                        )
                                    ) {
                                        Icon(Icons.Rounded.DragIndicator, null)
                                    }
                                }
                            )
                        }
                    }
                }

                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 64.dp, bottom = 48.dp)
                            .padding(horizontal = 32.dp)
                            .alpha(0.35f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(20.dp))
                        @Suppress("DEPRECATION")
                        Text(
                            text = stringResource(R.string.app_slogan),
                            style = MaterialTheme.typography.bodySmall.copy(
                                lineHeight = 22.sp,
                                letterSpacing = 0.8.sp,
                                fontSize = 11.sp
                            ),
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // 小应用下拉面板：跟随手势进度显示，松手越过阈值后展开。
        // miniAppsOpen 可经 rememberSaveable 恢复而 pullFraction 不保留，
        // 此时按完全展开处理，避免出现 fraction=0 的隐形触摸拦截层。
        if (miniAppsOpen || pullFraction > 0f) {
            HomeMiniAppsOverlay(
                fraction = if (miniAppsOpen && pullFraction <= 0f) 1f else pullFraction.coerceIn(0f, 1f),
                onDismiss = { closeMiniAppsPanel() },
            )
        }
    }

    AssistantCreationSheet(
        state = createState,
        onImportClick = {
            createState.dismiss()
            importLauncher.launch(arrayOf("*/*"))
        },
        onImportOtherClick = {
            createState.dismiss()
            navController.navigate(Screen.AssistantImportDoubao)
        }
    )

    if (pendingImportResult != null) {
        val res = pendingImportResult!!
        me.rerere.rikkahub.ui.pages.assistant.ImportConfigDialog(
            onDismissRequest = { pendingImportResult = null },
            hasMemories = res.hasMemories,
            hasLorebooks = res.hasLorebooks,
            missingModels = res.missingModels,
            onConfirm = { m, l ->
                pendingImportResult = null
                scope.launch {
                    isImporting = true
                    try {
                        val assistant = if (res.exportV1 != null) {
                            me.rerere.rikkahub.utils.AssistantExportImport.finalizeEvoliaImport(res.exportV1, context, m, l)
                        } else {
                            res.assistant
                        }
                        val finalAssistant = me.rerere.rikkahub.utils.AssistantExportImport.clearMissingModels(assistant)
                        assistantVm.addAssistant(finalAssistant)
                        toaster.show(msgImported)
                    } finally {
                        isImporting = false
                    }
                }
            }
        )
    }

    me.rerere.rikkahub.common.ui.components.FullscreenLoadingOverlay(
        visible = isImporting,
        icon = Icons.Rounded.PersonAdd,
        hint = stringResource(R.string.import_config_importing)
    )
}

@Composable
fun AgentItem(
    assistant: Assistant,
    lastMessage: String,
    onClick: () -> Unit,
    onCopy: (() -> Unit)? = null,
    dragHandle: (@Composable () -> Unit)? = null,
    unreadCount: Int = 0
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        color = Color.Transparent,
        shape = RectangleShape
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 未读角标：0 隐藏 / 1~99 数字 / >=100 显示 99+（UnreadRules 统一格式化）。
            // BadgedBox 叠加在头像右上角，不改变头像尺寸、不侵占点击区域、不影响拖动排序；
            // Badge 使用主题语义色（默认 error 配色），深浅色模式自动适配。
            val badgeText = UnreadRules.formatUnreadBadgeCount(unreadCount)
            BadgedBox(
                badge = {
                    if (badgeText != null) {
                        Badge {
                            // 轻量动画：数量变化时淡入淡出，避免生硬跳变
                            AnimatedContent(
                                targetState = badgeText,
                                transitionSpec = {
                                    (fadeIn(animationSpec = tween(150)) +
                                        scaleIn(initialScale = 0.6f, animationSpec = tween(150))) togetherWith
                                        (fadeOut(animationSpec = tween(150)) +
                                        scaleOut(targetScale = 0.6f, animationSpec = tween(150)))
                                },
                                label = "unread_badge_count"
                            ) { text ->
                                Text(text)
                            }
                        }
                    }
                }
            ) {
                UIAvatar(
                    name = assistant.name,
                    value = assistant.avatar,
                    modifier = Modifier.size(48.dp),
                    shape = AppShapes.Indicator
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = assistant.name,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (assistant.isMain) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = "Master",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    text = lastMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (onCopy != null) {
                IconButton(onClick = onCopy) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                    )
                }
            }
            dragHandle?.invoke()
        }
    }
}
