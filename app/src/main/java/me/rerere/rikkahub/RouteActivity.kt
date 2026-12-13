package me.rerere.rikkahub

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import okio.Path.Companion.toOkioPath
import androidx.compose.animation.AnimatedVisibility
import me.rerere.rikkahub.ui.components.ui.AppToasterHost
import me.rerere.rikkahub.ui.components.ui.rememberAppToasterState
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANTS
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getMainAssistant
import me.rerere.rikkahub.service.voice.VoiceCallManager
import me.rerere.rikkahub.service.voice.launchOverlayPermissionSettings
import me.rerere.rikkahub.ui.components.chat.CallScreen
import me.rerere.rikkahub.ui.components.chat.IncomingCallScreen
import me.rerere.rikkahub.ui.components.chat.MiniCallWindow
import me.rerere.rikkahub.ui.components.chat.OutgoingCallWaitingScreen
import org.koin.compose.koinInject
import kotlinx.serialization.Serializable
import kotlinx.coroutines.launch
import me.rerere.highlight.Highlighter
import me.rerere.highlight.LocalHighlighter
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.context.LocalAnimatedVisibilityScope
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalSharedTransitionScope
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.readStringPreference
import me.rerere.rikkahub.ui.hooks.rememberCustomTtsState
import me.rerere.rikkahub.ui.pages.assistant.AssistantPage
import me.rerere.rikkahub.ui.pages.assistant.AssistantSearchPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailPage
import me.rerere.rikkahub.ui.pages.assistant.AssistantImportDoubaoPage
import me.rerere.rikkahub.ui.pages.assistant.AssistantImportMemoryPage
import me.rerere.rikkahub.ui.pages.backup.BackupPage
import me.rerere.rikkahub.ui.pages.chat.ChatPage
import me.rerere.rikkahub.ui.pages.chat.TemporaryChatPage
import me.rerere.rikkahub.ui.pages.call.CallDetailPage
import me.rerere.rikkahub.ui.pages.call.HistoryCallPage
import me.rerere.rikkahub.ui.pages.developer.DeveloperPage
import me.rerere.rikkahub.ui.pages.imggen.ImageGenPage
import me.rerere.rikkahub.ui.pages.menu.MenuPage
import me.rerere.rikkahub.ui.pages.extension.ExtensionCreatorPage
import me.rerere.rikkahub.ui.pages.extension.ExtensionWorkshopPage
import me.rerere.rikkahub.ui.pages.extension.SettingMiniAppsPage
import me.rerere.rikkahub.ui.pages.miniapp.MiniAppPage
import me.rerere.rikkahub.ui.pages.miniapp.MiniAppPreviewPage
import me.rerere.rikkahub.ui.pages.setting.SettingAboutPage
import me.rerere.rikkahub.ui.pages.setting.SettingDisplayPage
import me.rerere.rikkahub.ui.pages.setting.SettingMcpPage
import me.rerere.rikkahub.ui.pages.setting.SettingMcpToolDescPage
import me.rerere.rikkahub.ui.pages.setting.SettingModelPage
import me.rerere.rikkahub.ui.pages.setting.SettingPage
import me.rerere.rikkahub.ui.pages.setting.SettingProviderDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingProviderPage
import me.rerere.rikkahub.ui.pages.setting.SandboxFileEditorPage
import me.rerere.rikkahub.ui.pages.setting.SettingSandboxFilePage
import me.rerere.rikkahub.ui.pages.setting.SettingSearchPage
import me.rerere.rikkahub.ui.pages.setting.SettingTTSPage
import me.rerere.rikkahub.ui.pages.setting.SettingRpOptimizationsPage
import me.rerere.rikkahub.ui.pages.setting.SettingPromptInjectionsPage
import me.rerere.rikkahub.ui.pages.setting.SettingModesPage
import me.rerere.rikkahub.ui.pages.setting.SettingLorebooksPage
import me.rerere.rikkahub.ui.pages.setting.SettingLorebookDetailPage
import me.rerere.rikkahub.ui.pages.share.handler.ShareHandlerPage
import me.rerere.rikkahub.ui.pages.webview.WebViewPage
import me.rerere.rikkahub.ui.pages.markdown.MarkdownViewerPage
import me.rerere.rikkahub.ui.pages.setting.SettingUICustomizationPage
import me.rerere.rikkahub.ui.pages.setting.SettingFontsPage
import me.rerere.rikkahub.ui.pages.setting.SettingEmailPage
import me.rerere.rikkahub.ui.pages.setting.SettingExtensionPage
import me.rerere.rikkahub.ui.pages.setting.SettingPrinterPage
import me.rerere.rikkahub.ui.pages.setting.SettingWakeWordPage
import me.rerere.rikkahub.ui.pages.setting.SettingUserProfilePage
import me.rerere.rikkahub.ui.pages.setting.SettingWidgetPage
import me.rerere.rikkahub.ui.pages.setting.SettingPermissionCheckPage
import me.rerere.rikkahub.ui.pages.setting.SettingNotificationPage
import me.rerere.rikkahub.ui.pages.setting.SettingCallRingtonePage
import me.rerere.rikkahub.ui.pages.home.HomePage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantVoicePage
import me.rerere.rikkahub.ui.pages.radio.RadioChannelPage
import me.rerere.rikkahub.ui.pages.radio.RadioEpisodePage
import me.rerere.rikkahub.ui.pages.radio.RadioHomePage
import me.rerere.rikkahub.ui.pages.discover.DiscoverPage
import me.rerere.rikkahub.ui.pages.discover.DiaryListPage
import me.rerere.rikkahub.ui.pages.discover.DiaryEditorPage
import me.rerere.rikkahub.ui.pages.discover.DiaryDetailPage
import me.rerere.rikkahub.ui.pages.discover.DiarySearchPage
import me.rerere.rikkahub.ui.pages.discover.HourLightPage
import me.rerere.rikkahub.ui.pages.favorites.FavoritesPage
import me.rerere.rikkahub.ui.pages.favorites.FavoriteDetailPage
import me.rerere.rikkahub.discover.ui.SchedulePlannerScreen
import me.rerere.rikkahub.discover.ui.TokenReportScreen
import me.rerere.rikkahub.discover.ui.BookShelfScreen
import me.rerere.rikkahub.discover.ui.BookReaderScreen
import me.rerere.rikkahub.ui.pages.chat.ChatHistorySearchPage
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import okhttp3.OkHttpClient
import org.koin.android.ext.android.inject
import me.rerere.rikkahub.utils.fileSizeToString
import me.rerere.rikkahub.service.AgentTaskScheduler
import kotlin.uuid.Uuid
import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.sync.WebdavSync
import me.rerere.rikkahub.common.utils.LogUtil
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import androidx.core.content.edit

private const val TAG = "RouteActivity"

class RouteActivity : AppCompatActivity() {
    private val highlighter by inject<Highlighter>()
    private val okHttpClient by inject<OkHttpClient>()
    private val settingsStore by inject<SettingsStore>()
    private val chatService by inject<me.rerere.rikkahub.service.ChatService>()
    private val mediaPlaybackController by inject<me.rerere.rikkahub.service.media.MediaPlaybackController>()
    private val agentTaskScheduler by inject<AgentTaskScheduler>()
    private val webdavSync by inject<WebdavSync>()
    private var navStack by mutableStateOf<NavHostController?>(null)
    private var pendingAssistantId by mutableStateOf<String?>(null)
    private var pendingConversationId by mutableStateOf<String?>(null)
    private var pendingRadioPlayerJump by mutableStateOf(false)

    // 临时会话活跃时被拦截的「进入普通会话」导航（通知点击 / 应用快捷方式）。
    // 不变式：用户要么停留在临时会话，要么退出临时会话进入普通会话，两者不能同时存在；
    // 跳转前必须经用户确认，确认即销毁临时会话（导航 popUpTo 触发 TemporaryChatVM.onCleared 兜底销毁），
    // 取消则丢弃本次导航、临时会话原样保留。
    private var pendingTempExitNavigation by mutableStateOf<PendingTempExitNav?>(null)

    private data class PendingTempExitNav(
        val conversationId: String? = null,
        val assistantId: String? = null,
        val targetScreen: String? = null,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        disableNavigationBarContrast()
        super.onCreate(savedInstanceState)

        // 启动自动任务心跳闹钟
        agentTaskScheduler.setupHeartbeatAlarm()
        agentTaskScheduler.checkAndRescheduleOverdueTasks()

        // 检测版本升级并触发数据迁移
        lifecycleScope.launch {
            checkVersionAndMigrate()
        }

        handleIntent(intent)

        setContent {
            val navStack = rememberNavController()
            this.navStack = navStack
            ShareHandler(navStack)
            NotificationHandler(navStack)
            RikkahubTheme {
                setSingletonImageLoaderFactory { context ->
                    ImageLoader.Builder(context)
                        .crossfade(true)
                        .memoryCache {
                            MemoryCache.Builder()
                                .maxSizePercent(context, 0.25)
                                .build()
                        }
                        .diskCache {
                            DiskCache.Builder()
                                .directory(context.filesDir.resolve("icon_cache").toOkioPath())
                                .maxSizeBytes(50 * 1024 * 1024)
                                .build()
                        }
                        .components {
                            add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                            add(SvgDecoder.Factory(scaleToDensity = true))
                        }
                        .build()
                }
                AppRoutes(navStack)
            }
        }
    }

    private suspend fun checkVersionAndMigrate() {
        val prefs = getSharedPreferences("app_version_prefs", MODE_PRIVATE)
        val lastVersion: Int = prefs.getInt("last_version_code", 0)
        val currentVersion: Int = BuildConfig.VERSION_CODE.toInt()

        if (currentVersion > lastVersion) {
            LogUtil.i(TAG, "Detecting app upgrade ($lastVersion -> $currentVersion), triggering data migration...")
            webdavSync.triggerDataMigration()

            // 沙箱目录名从完整 UUID 改为助手 id 前 4 位短哈希（2026-12，versionCode 43 起）。
            // 一次性把旧 UUID 目录的内容各自归位到 take(4) 短哈希目录，幂等。
            if (lastVersion in 1..42) {
                try {
                    val mainAssistant = settingsStore.settingsFlow.first().getMainAssistant()
                    if (mainAssistant != null) {
                        val pythonSandbox = me.rerere.rikkahub.data.ai.tools.PythonSandbox(applicationContext)
                        val io = kotlinx.coroutines.Dispatchers.IO
                        val sandboxCount = withContext(io) {
                            pythonSandbox.migrateLegacyDirsToMainAgent(mainAssistant.id)
                        }
                        // 历史生图从 images/<UUID>/ 平铺到 images/ 根，并同步 GenMedia DB path
                        val imagesMapping = withContext(io) {
                            pythonSandbox.flattenLegacyImagesToRoot()
                        }
                        if (imagesMapping.isNotEmpty()) {
                            try {
                                val genMediaRepository = org.koin.core.context.GlobalContext.get()
                                    .get<me.rerere.rikkahub.core.data.db.repository.GenMediaRepository>()
                                kotlinx.coroutines.runBlocking {
                                    val all = genMediaRepository.getAllMediaList()
                                    imagesMapping.forEach { (oldPath, newPath) ->
                                        all.firstOrNull { it.path == oldPath }?.let {
                                            genMediaRepository.updateMediaPath(it.id, newPath)
                                        }
                                    }
                                }
                            } catch (e: Throwable) {
                                LogUtil.w(TAG, "Sync GenMedia path skipped: ${e.message}")
                            }
                        }
                        LogUtil.i(TAG, "Legacy sandbox dirs migrated: $sandboxCount, images flattened: ${imagesMapping.size}")
                    }
                } catch (e: Throwable) {
                    LogUtil.w(TAG, "migrateLegacyDirs skipped: ${e.message}")
                }
            }

            prefs.edit { putInt("last_version_code", currentVersion) }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getStringExtra("target_screen") == "radio_player") {
            pendingRadioPlayerJump = true
        }
        val targetScreen = intent?.getStringExtra("target_screen")
        val intentAssistantId = intent?.getStringExtra("assistantId")
        val intentConversationId = intent?.getStringExtra("conversationId")

        if (intentConversationId != null) {
            pendingConversationId = intentConversationId
        }

        if (intentAssistantId != null) {
            lifecycleScope.launch {
                while (navStack == null) {
                    kotlinx.coroutines.delay(50)
                }
                try {
                    val assistantId = Uuid.parse(intentAssistantId)
                    // 临时会话活跃且目标是普通会话页（日记页不是会话视图，不拦截）：
                    // 直接跳转会以 popUpTo(0) 静默清栈销毁临时会话，必须先经用户确认
                    if (chatService.hasActiveTemporarySession() && targetScreen != "diary") {
                        pendingTempExitNavigation =
                            PendingTempExitNav(assistantId = intentAssistantId, targetScreen = targetScreen)
                        return@launch
                    }
                    performAssistantIntentNavigation(assistantId, targetScreen)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun performAssistantIntentNavigation(assistantId: Uuid, targetScreen: String?) {
        lifecycleScope.launch {
            // 取消全局当前助手（2026-11）：不再写全局指针，
            // 会话身份经路由 assistantId 参数显式传递；仅记录最近使用助手
            settingsStore.markAssistantUsed(assistantId)

            if (targetScreen == "diary") {
                navStack?.navigate(Screen.DiaryList(assistantId.toString()))
            } else {
                navStack?.navigate(Screen.Home) { popUpTo(0) { inclusive = true } }
                navStack?.navigate(Screen.Home) {
                    popUpTo(0) { inclusive = true }
                }
                navStack?.navigate(
                    Screen.Chat(
                        id = Uuid.random().toString(),
                        assistantId = assistantId.toString()
                    )
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 不在此清空通知：AI 消息通知与图标角标由 AiUnreadNotificationManager 按未读表维护，
        // 无条件 cancelAll 会把「还有未读」的角标错误清零。
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun disableNavigationBarContrast() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    @Composable
    private fun ShareHandler(navBackStack: NavHostController) {
        val shareIntent = remember {
            Intent().apply {
                action = intent?.action
                putExtra(Intent.EXTRA_TEXT, intent?.getStringExtra(Intent.EXTRA_TEXT))
                putExtra(Intent.EXTRA_STREAM, intent?.getStringExtra(Intent.EXTRA_STREAM))
            }
        }

        LaunchedEffect(navBackStack) {
            if (shareIntent.action == Intent.ACTION_SEND) {
                val text = shareIntent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
                val imageUri = shareIntent.getStringExtra(Intent.EXTRA_STREAM)
                navBackStack.navigate(Screen.ShareHandler(text, imageUri))
            }
        }
    }

    @Composable
    private fun NotificationHandler(navBackStack: NavHostController) {
        val conversationIdStr = pendingConversationId
        LaunchedEffect(conversationIdStr) {
            if (conversationIdStr != null) {
                pendingConversationId = null
                if (chatService.hasActiveTemporarySession()) {
                    // 临时会话活跃：点通知进普通会话 = 退出临时会话，必须先经用户确认
                    pendingTempExitNavigation = PendingTempExitNav(conversationId = conversationIdStr)
                } else {
                    navBackStack.navigate(Screen.Chat(conversationIdStr))
                }
            }
        }
        TempExitConfirmDialog(navBackStack)
        // 媒体通知点击：按当前播放项状态驱动导航（电台节目 → 节目详情；通话录音 → 通话详情）
        val radioPlayerJump = pendingRadioPlayerJump
        LaunchedEffect(radioPlayerJump) {
            if (radioPlayerJump) {
                pendingRadioPlayerJump = false
                val currentItem = mediaPlaybackController.state.value.currentItem
                when (currentItem?.sourceType) {
                    me.rerere.rikkahub.service.media.PlaybackSourceType.RADIO_EPISODE ->
                        navBackStack.navigate(me.rerere.rikkahub.Screen.RadioEpisode(episodeId = currentItem.id))

                    me.rerere.rikkahub.service.media.PlaybackSourceType.CALL_RECORDING -> {
                        runCatching {
                            navBackStack.navigate(me.rerere.rikkahub.Screen.CallDetail(callId = currentItem.id))
                        }
                    }

                    null -> Unit
                }
            }
        }
    }

    /**
     * 临时会话退出确认弹窗：被拦截的「进入普通会话」导航（通知点击 / 快捷方式）在此收口。
     * 确认 = 销毁临时会话并执行原导航；取消 = 丢弃导航，临时会话原样保留。
     */
    @Composable
    private fun TempExitConfirmDialog(navBackStack: NavHostController) {
        val pending = pendingTempExitNavigation ?: return
        ConfirmDialog(
            onDismissRequest = { pendingTempExitNavigation = null },
            onConfirm = {
                val target = pendingTempExitNavigation
                pendingTempExitNavigation = null
                if (target?.conversationId != null) {
                    if (chatService.hasActiveTemporarySession()) {
                        // 临时会话页仍在栈顶：弹出它（TemporaryChatVM.onCleared 兜底销毁），
                        // 同时进入通知指向的普通会话，保证两视图不同时存在
                        val tempDestinationId = navBackStack.currentDestination?.id
                        navBackStack.navigate(Screen.Chat(target.conversationId)) {
                            if (tempDestinationId != null) {
                                popUpTo(tempDestinationId) { inclusive = true }
                            }
                        }
                    } else {
                        // 用户在弹窗期间已自行退出临时会话，直接进入目标会话
                        navBackStack.navigate(Screen.Chat(target.conversationId))
                    }
                } else if (target?.assistantId != null) {
                    runCatching {
                        performAssistantIntentNavigation(Uuid.parse(target.assistantId), target.targetScreen)
                    }.onFailure { it.printStackTrace() }
                }
            },
            title = stringResource(R.string.temp_exit_to_chat_title),
            text = stringResource(R.string.temp_exit_to_chat_message),
            confirmText = stringResource(R.string.temp_exit_to_chat_confirm),
            dismissText = stringResource(R.string.temp_exit_to_chat_cancel),
            dangerous = true
        )
    }

    @Composable
    fun AppRoutes(navBackStack: NavHostController) {
        val toastState = rememberAppToasterState()
        val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
        val tts = rememberCustomTtsState()
        SharedTransitionLayout {
            CompositionLocalProvider(
                LocalNavController provides navBackStack,
                LocalSharedTransitionScope provides this,
                LocalSettings provides settings,
                LocalHighlighter provides highlighter,
                LocalToaster provides toastState,
                LocalTTSState provides tts,
            ) {
                LaunchedEffect(Unit) {
                    val prefs = this@RouteActivity.getSharedPreferences("backup_cleanup", MODE_PRIVATE)
                    val unsupportedBytes = prefs.getLong("unsupported_bytes", 0)
                    val issuesFixed = prefs.getInt("issues_fixed", 0)
                    val skippedRows = prefs.getInt("db_skipped_rows", 0)

                    if (unsupportedBytes > 0 || issuesFixed > 0 || skippedRows > 0) {
                        prefs.edit().clear().apply()
                        val parts = mutableListOf<String>()
                        if (unsupportedBytes > 0) parts.add("${unsupportedBytes.fileSizeToString()} of unsupported data")
                        if (issuesFixed > 0) parts.add("$issuesFixed invalid references")
                        if (skippedRows > 0) parts.add("$skippedRows corrupt items removed")
                        toastState.show("Import completed: ${parts.joinToString(", ")}", type = me.rerere.rikkahub.ui.components.ui.ToastType.Info)
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                NavHost(
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                    startDestination = Screen.Home,
                    navController = navBackStack,
                    enterTransition = { slideInHorizontally(animationSpec = tween(200, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(animationSpec = tween(150)) },
                    exitTransition = { slideOutHorizontally(animationSpec = tween(200, easing = FastOutSlowInEasing)) { -it / 4 } + fadeOut(animationSpec = tween(100)) },
                    popEnterTransition = { slideInHorizontally(animationSpec = tween(200, easing = FastOutSlowInEasing)) { -it / 4 } + fadeIn(animationSpec = tween(150)) },
                    popExitTransition = { slideOutHorizontally(animationSpec = tween(200, easing = FastOutSlowInEasing)) { it / 2 } + fadeOut(animationSpec = tween(100)) }
                ) {
                    composable<Screen.Home> {
                        HomePage()
                    }

                    composable<Screen.Chat>(
                        enterTransition = { fadeIn() },
                        exitTransition = { fadeOut() },
                    ) { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.Chat>()
                        ChatPage(
                            id = Uuid.parse(route.id),
                            text = route.text,
                            files = route.files.map { it.toUri() },
                            assistantId = route.assistantId,
                            // 历史搜索页经本 entry 的 savedStateHandle 回传命中消息，
                            // 由同一个 ChatPage 内切换消息浏览窗口
                            savedStateHandle = backStackEntry.savedStateHandle
                        )
                    }

                    composable<Screen.TemporaryChat>(
                        enterTransition = { fadeIn() },
                        exitTransition = { fadeOut() },
                    ) { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.TemporaryChat>()
                        TemporaryChatPage(assistantId = Uuid.parse(route.assistantId))
                    }

                    composable<Screen.ShareHandler> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.ShareHandler>()
                        ShareHandlerPage(text = route.text, image = route.streamUri)
                    }

                    composable<Screen.Assistant> {
                        CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                            AssistantPage()
                        }
                    }

                    composable<Screen.AssistantSearch> {
                        AssistantSearchPage()
                    }

                    composable<Screen.AssistantDetail> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.AssistantDetail>()
                        CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                            AssistantDetailPage(id = route.id, startRoute = route.startRoute, initialMemoryTab = route.initialMemoryTab, scrollToMemoryId = route.scrollToMemoryId)
                        }
                    }

                    composable<Screen.ChatHistorySearch> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.ChatHistorySearch>()
                        ChatHistorySearchPage(assistantId = route.assistantId)
                    }

                    composable<Screen.CallDetail> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.CallDetail>()
                        CallDetailPage(callId = route.callId)
                    }

                    composable<Screen.HistoryCall> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.HistoryCall>()
                        HistoryCallPage(assistantId = route.assistantId)
                    }

                    composable<Screen.AssistantImportDoubao> {
                        AssistantImportDoubaoPage()
                    }

                    composable<Screen.AssistantImportMemory> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.AssistantImportMemory>()
                        AssistantImportMemoryPage(
                            assistantId = route.assistantId,
                            isMain = route.isMain,
                            sessionCount = route.sessionCount
                        )
                    }

                    composable<Screen.Menu> { MenuPage() }
                    composable<Screen.Setting> { SettingPage() }
                    composable<Screen.Backup> { BackupPage() }
                    composable<Screen.ImageGen> { ImageGenPage() }
                    composable<Screen.WebView> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.WebView>()
                        WebViewPage(route.url, route.content, route.title)
                    }
                    composable<Screen.MarkdownViewer> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.MarkdownViewer>()
                        MarkdownViewerPage(route.title, route.content, route.uri)
                    }
                    composable<Screen.SettingDisplay> { SettingDisplayPage() }
                    composable<Screen.SettingProvider> { SettingProviderPage() }
                    composable<Screen.SettingProviderDetail> {
                        val route = it.toRoute<Screen.SettingProviderDetail>()
                        SettingProviderDetailPage(id = Uuid.parse(route.providerId))
                    }
                    composable<Screen.SettingModels> { SettingModelPage() }
                    composable<Screen.SettingAbout> { SettingAboutPage() }
                    composable<Screen.SettingSearch> { SettingSearchPage() }
                    composable<Screen.SettingSandboxFiles> { backStackEntry ->
                        SettingSandboxFilePage(savedStateHandle = backStackEntry.savedStateHandle)
                    }
                    composable<Screen.SandboxFileEditor> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.SandboxFileEditor>()
                        SandboxFileEditorPage(route.fileId)
                    }
                    composable<Screen.SettingTTS> { SettingTTSPage() }
                    composable<Screen.SettingMcp> { SettingMcpPage() }
                    composable<Screen.SettingMcpToolDesc> { SettingMcpToolDescPage() }
                    composable<Screen.SettingPermissionCheck> { SettingPermissionCheckPage() }
                    composable<Screen.SettingRpOptimizations> { SettingRpOptimizationsPage() }
                    composable<Screen.SettingPromptInjections> { SettingPromptInjectionsPage() }
                    composable<Screen.SettingModes> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.SettingModes>()
                        SettingModesPage(scrollToModeId = route.scrollToModeId)
                    }
                    composable<Screen.SettingLorebooks> { SettingLorebooksPage() }
                    composable<Screen.SettingLorebookDetail> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.SettingLorebookDetail>()
                        SettingLorebookDetailPage(id = route.id, scrollToEntryId = route.scrollToEntryId)
                    }
                    composable<Screen.Developer> { DeveloperPage() }
                    composable<Screen.SettingUICustomization> { SettingUICustomizationPage() }
                    composable<Screen.SettingFonts> { SettingFontsPage() }
                    composable<Screen.SettingEmail> { SettingEmailPage() }
                    composable<Screen.SettingExtensions> { SettingExtensionPage() }
                    composable<Screen.SettingPrinter> { SettingPrinterPage() }
                    composable<Screen.SettingWidget> { SettingWidgetPage() }
                    composable<Screen.SettingWakeWord> { SettingWakeWordPage() }
                    composable<Screen.SettingUserProfile> { SettingUserProfilePage() }
                    composable<Screen.SettingNotification> { SettingNotificationPage() }
                    composable<Screen.SettingCallRingtone> { SettingCallRingtonePage() }
                    composable<Screen.SettingPermissionCheck> { SettingPermissionCheckPage() }
                    composable<Screen.Discover> { DiscoverPage() }
                    composable<Screen.DiaryList> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.DiaryList>()
                        DiaryListPage(assistantId = route.assistantId)
                    }
                    composable<Screen.DiaryEditor> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.DiaryEditor>()
                        DiaryEditorPage(diaryId = route.diaryId, entryType = route.entryType)
                    }
                    composable<Screen.DiaryDetail> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.DiaryDetail>()
                        DiaryDetailPage(diaryId = route.diaryId)
                    }
                    composable<Screen.DiarySearch> {
                        DiarySearchPage()
                    }
                    composable<Screen.AssistantVoice> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.AssistantVoice>()
                        AssistantVoicePage(assistantId = route.assistantId)
                    }
                    composable<Screen.RadioHome> {
                        RadioHomePage()
                    }
                    // ---------- Evolia Extensions ----------
                    composable<Screen.SettingMiniApps> {
                        SettingMiniAppsPage(navController = navBackStack)
                    }
                    composable<Screen.ExtensionWorkshop> {
                        ExtensionWorkshopPage(navController = navBackStack)
                    }
                    composable<Screen.ExtensionCreator> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.ExtensionCreator>()
                        ExtensionCreatorPage(draftId = route.draftId, navController = navBackStack)
                    }
                    composable<Screen.MiniApp> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.MiniApp>()
                        MiniAppPage(appId = route.appId, navController = navBackStack)
                    }
                    composable<Screen.MiniAppPreview> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.MiniAppPreview>()
                        MiniAppPreviewPage(draftId = route.draftId, navController = navBackStack)
                    }
                    composable<Screen.RadioChannel> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.RadioChannel>()
                        RadioChannelPage(channelId = route.channelId)
                    }
                    composable<Screen.RadioEpisode> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.RadioEpisode>()
                        RadioEpisodePage(episodeId = route.episodeId)
                    }
                    composable<Screen.HourLight> {
                        HourLightPage()
                    }
                    composable<Screen.Favorites> {
                        FavoritesPage()
                    }
                    composable<Screen.FavoriteDetail> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.FavoriteDetail>()
                        FavoriteDetailPage(id = route.id)
                    }
                    composable<Screen.Schedule> {
                        SchedulePlannerScreen(onBack = { navBackStack.popBackStack() })
                    }
                    composable<Screen.TokenReport> {
                        TokenReportScreen(onBack = { navBackStack.popBackStack() })
                    }
                    composable<Screen.BookShelf> {
                        BookShelfScreen(onBack = { navBackStack.popBackStack() })
                    }
                    composable<Screen.BookReader> { backStackEntry ->
                        val route = backStackEntry.toRoute<Screen.BookReader>()
                        BookReaderScreen(bookId = route.bookId, onBack = { navBackStack.popBackStack() })
                    }
                }
                // ===== 全局通话遮罩：来电响铃 / 用户拨号等待 / 已接通通话 =====
                // 从 ChatPage 上移到根级 Box，使通话页面能覆盖任意页面（对齐手机原生来电的全局体验）。
                GlobalCallOverlay(settings = settings)
                AppToasterHost(state = toastState)
                }
            }
        }
    }
}

/**
 * 全局通话遮罩：把来电响铃页 / 用户拨号等待页 / 已接通通话页统一放到根级，
 * 使通话页面能够覆盖任意界面（对齐手机原生来电的全局体验）。
 *
 * 三态由 VoiceCallManager 驱动：
 * - incomingCall != null           → 来电响铃（滑动接听 / 挂断）
 * - callPhase == OUTGOING_WAITING  → 用户拨号等待
 * - isActive                       → 已接通通话页
 */
@Composable
private fun GlobalCallOverlay(settings: Settings) {
    val voiceCallManager = koinInject<VoiceCallManager>()
    val context = LocalContext.current

    val isCallActive by voiceCallManager.isActive.collectAsStateWithLifecycle()
    val callStatus by voiceCallManager.callStatus.collectAsStateWithLifecycle()
    val isMuted by voiceCallManager.isMuted.collectAsStateWithLifecycle()
    val isSpeakerOn by voiceCallManager.isSpeakerOn.collectAsStateWithLifecycle()
    val isHeadsetConnected by voiceCallManager.isHeadsetConnected.collectAsStateWithLifecycle()
    val callTranscript by voiceCallManager.callTranscript.collectAsStateWithLifecycle()
    val isSubtitleEnabled by voiceCallManager.isSubtitleEnabled.collectAsStateWithLifecycle()
    val callListeningText by voiceCallManager.listeningText.collectAsStateWithLifecycle()
    val isProximityNear by voiceCallManager.isNearEar.collectAsStateWithLifecycle()
    val callPhase by voiceCallManager.callPhase.collectAsStateWithLifecycle()
    val incomingCall by voiceCallManager.incomingCall.collectAsStateWithLifecycle()
    val activeCallAssistantId by voiceCallManager.activeCallAssistantId.collectAsStateWithLifecycle()
    val isCallMinimized by voiceCallManager.isCallMinimized.collectAsStateWithLifecycle()
    val callDurationMs by voiceCallManager.callDurationMs.collectAsStateWithLifecycle()
    val overlayPermissionGranted by voiceCallManager.overlayPermissionGranted.collectAsStateWithLifecycle()

    // ON_RESUME 同步悬浮窗权限状态：用户从授权页返回后悬浮窗自动接管
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                voiceCallManager.refreshOverlayPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 悬浮窗权限引导弹窗：缩小通话时未授权则解释用途并跳转系统设置
    var showOverlayPermissionDialog by remember { mutableStateOf(false) }
    if (showOverlayPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showOverlayPermissionDialog = false },
            title = { Text(stringResource(R.string.call_overlay_permission_title)) },
            text = { Text(stringResource(R.string.call_overlay_permission_body)) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            confirmButton = {
                TextButton(
                    onClick = {
                        showOverlayPermissionDialog = false
                        context.launchOverlayPermissionSettings()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.call_overlay_permission_go_grant),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showOverlayPermissionDialog = false }) {
                    Text(
                        text = stringResource(R.string.cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }

    // 通话覆盖层兜底助手：按 id 解析失败（助手已删除）时回退主智能体
    // （2026-11 取消全局当前助手，不再回退任何全局指针）
    val currentAssistant = settings.getMainAssistant() ?: DEFAULT_ASSISTANTS.first()

    // 来电响铃覆盖页：未接通前只显示接听 / 拒绝，绝不显示为已接通
    AnimatedVisibility(
        visible = incomingCall != null,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        val info = incomingCall
        if (info != null) {
            val incomingAssistant = settings.assistants.find { it.id == info.assistantId } ?: currentAssistant
            IncomingCallScreen(
                assistant = incomingAssistant,
                onAccept = { voiceCallManager.acceptIncomingCall(info.callId) },
                onReject = { voiceCallManager.rejectIncomingCall(info.callId) },
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    // 用户拨号等待页（AI 决策是否接听中）：未接通前只提供取消
    AnimatedVisibility(
        visible = callPhase == VoiceCallManager.CallPhase.OUTGOING_WAITING,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        val waitingAssistant = activeCallAssistantId
            ?.let { id -> settings.assistants.find { it.id == id } }
            ?: currentAssistant
        OutgoingCallWaitingScreen(
            assistant = waitingAssistant,
            onCancel = { voiceCallManager.cancelUserCall() },
            modifier = Modifier.fillMaxSize()
        )
    }

    // 已接通通话页：全屏覆盖，盖住任意页面的 TopBar
    // 缩小状态下：已授权悬浮窗权限 → 由系统悬浮窄条接管（App 外也可见）；
    // 未授权 → 显示应用内迷你窗口兜底。
    val connectedAssistant = activeCallAssistantId
        ?.let { id -> settings.assistants.find { it.id == id } }
        ?: currentAssistant
    if (isCallActive && isCallMinimized && !overlayPermissionGranted) {
        // 迷你通话窗口：固定在顶部，不遮挡页面主要内容
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            MiniCallWindow(
                assistant = connectedAssistant,
                durationMs = callDurationMs,
                onExpand = { voiceCallManager.expandCall() },
                onHangup = { voiceCallManager.hangup() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            )
        }
    } else {
        AnimatedVisibility(
            // 已接通且已缩小 → 由迷你窗（应用内或系统悬浮）接管，全屏通话页必须退出，
            // 否则会与迷你窗共存并遮住 App 内容
            visible = isCallActive && !isCallMinimized,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            CallScreen(
                assistant = connectedAssistant,
                status = callStatus,
                isMuted = isMuted,
                isSpeakerOn = isSpeakerOn,
                isHeadsetConnected = isHeadsetConnected,
                durationMs = callDurationMs,
                subtitleEnabled = isSubtitleEnabled,
                transcript = callTranscript,
                listeningText = callListeningText,
                isNearEar = isProximityNear,
                onMuteToggle = { voiceCallManager.toggleMute() },
                onSpeakerToggle = { voiceCallManager.toggleSpeaker() },
                onHangup = { voiceCallManager.hangup() },
                onInterrupt = { voiceCallManager.manualInterrupt() },
                onMinimize = {
                    // 缩小照常生效（未授权时由应用内迷你窗兜底），未授权则同时引导授权
                    voiceCallManager.minimizeCall()
                    if (!overlayPermissionGranted) {
                        showOverlayPermissionDialog = true
                    }
                },
                onSubtitleToggle = { voiceCallManager.toggleSubtitle() },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
