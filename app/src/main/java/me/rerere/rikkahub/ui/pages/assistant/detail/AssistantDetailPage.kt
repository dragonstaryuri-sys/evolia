package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.MoveToInbox
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.hooks.heroAnimation
import me.rerere.rikkahub.ui.pages.setting.components.SettingsGroup
import me.rerere.rikkahub.ui.pages.setting.components.SettingGroupItem
import me.rerere.rikkahub.ui.theme.AppShapes
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import me.rerere.rikkahub.utils.AssistantExportImport
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.LocalNavController


// Sub-routes within assistant detail
private object AssistantDetailRoutes {
    const val HOME = "home"
    const val PROFILE = "profile"
    const val MODEL = "model"
    const val PROMPTS = "prompts"
    const val CONTEXT_MANAGEMENT = "context_management"
    const val LOREBOOKS = "lorebooks"
    const val TOOLS = "tools"
    const val MEMORY = "memory"
    const val UI = "ui"
    const val ADVANCED = "advanced"
    const val EXTENDED_EDIT = "extended_edit"
    const val IMPORT = "import"
    // 2026-12「关系与记忆」分类：里程碑管理 / 关系档案管理 / 记忆管理
    const val MILESTONES = "milestones"
    const val MILESTONE_EDIT = "milestone_edit/{id}"
    const val MASTER_MEMORY = "master_memory"
    const val MEMORY_MANAGE = "memory_manage"
}

@Composable
fun AssistantDetailPage(
    id: String,
    startRoute: String? = null,
    initialMemoryTab: Int? = null,
    scrollToMemoryId: Int? = null
) {
    val vm: AssistantDetailVM = koinViewModel(
        parameters = {
            parametersOf(id)
        }
    )

    val navController = rememberNavController()
    val globalNavController = LocalNavController.current
    val toaster = LocalToaster.current
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val mcpServerConfigs by vm.mcpServerConfigs.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val memories by vm.memories.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbarMessage.collectAsStateWithLifecycle()
    val isArchivingL1 by vm.isArchivingL1.collectAsStateWithLifecycle()

    // 手动归档（L1）运行于 AssistantDetailVM.viewModelScope，退出整个详情页会静默取消；
    // 顶栏返回键与详情页根路由的系统返回都需要先确认，避免用户无感知丢掉剩余归档。
    var showArchiveExitConfirm by remember { androidx.compose.runtime.mutableStateOf(false) }
    // 里程碑编辑页的顶栏返回请求：有未保存修改时由编辑页弹出确认，而不是直接退出详情页
    val milestoneEditExitRequests = remember { androidx.compose.runtime.mutableIntStateOf(0) }

    val hasMemories by vm.hasMemories.collectAsStateWithLifecycle()
    val hasLorebooks by vm.hasLorebooks.collectAsStateWithLifecycle()

    val context = LocalContext.current

    val scope = rememberCoroutineScope()

    // Export state
    var showExportMenu by remember { androidx.compose.runtime.mutableStateOf(false) }
    var showExportOptionsDialog by remember { androidx.compose.runtime.mutableStateOf(false) }
    var pendingExportContent by remember { androidx.compose.runtime.mutableStateOf("") }
    var pendingExportBytes by remember { androidx.compose.runtime.mutableStateOf<ByteArray?>(null) }
    var isExporting by remember { androidx.compose.runtime.mutableStateOf(false) }

    // Export file launcher (JSON)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    context.contentResolver.openOutputStream(uri)?.use {
                        // 优先使用 ByteArray（Evolia Bundle 带 embedding，避免 String OOM）
                        if (pendingExportBytes != null) {
                            it.write(pendingExportBytes!!)
                        } else if (pendingExportContent.isNotEmpty()) {
                            it.write(pendingExportContent.toByteArray())
                        }
                    }
                    toaster.show(context.getString(R.string.export_success))
                } catch (e: Exception) {
                    e.printStackTrace()
                    toaster.show(context.getString(R.string.assistant_detail_export_failed, e.message ?: ""))
                }
                pendingExportContent = ""
                pendingExportBytes = null
            }
        }
    }

    // Export file launcher (PNG)
    val pngExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png")
    ) { uri ->
        if (uri != null && pendingExportBytes != null) {
            scope.launch {
                try {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(pendingExportBytes!!)
                    }
                    toaster.show(context.getString(R.string.export_success))
                } catch (e: Exception) {
                    e.printStackTrace()
                    toaster.show(context.getString(R.string.assistant_detail_export_failed, e.message ?: ""))
                }
                pendingExportBytes = null
            }
        }
    }


    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let {
            toaster.show(it)
            vm.clearSnackbarMessage()
        }
    }

    // Auto-navigate to start route if specified (e.g., for deep linking to memory)
    LaunchedEffect(startRoute) {
        when {
            // 定位到具体记忆条目的入口（initialMemoryTab / scrollToMemoryId）现在位于「记忆管理」
            startRoute == AssistantDetailRoutes.MEMORY && (initialMemoryTab != null || scrollToMemoryId != null) -> {
                navController.navigate(AssistantDetailRoutes.MEMORY_MANAGE) {
                    popUpTo(AssistantDetailRoutes.HOME) { inclusive = false }
                }
            }

            startRoute == AssistantDetailRoutes.MEMORY -> {
                navController.navigate(AssistantDetailRoutes.MEMORY) {
                    popUpTo(AssistantDetailRoutes.HOME) { inclusive = false }
                }
            }

            startRoute == AssistantDetailRoutes.MILESTONES -> {
                navController.navigate(AssistantDetailRoutes.MILESTONES) {
                    popUpTo(AssistantDetailRoutes.HOME) { inclusive = false }
                }
            }
        }
    }

    fun onUpdate(assistant: Assistant) {
        vm.update(assistant)
    }

    // 归档进行中拦截系统返回：仅在详情页根路由拦截（子页返回只是回到根，归档不受影响）
    BackHandler(enabled = isArchivingL1 && currentRoute == AssistantDetailRoutes.HOME) {
        showArchiveExitConfirm = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    // Show title only on sub-pages, not on home - fade in only, instant exit
                    AnimatedVisibility(
                        visible = currentRoute != null && currentRoute != AssistantDetailRoutes.HOME,
                        enter = fadeIn(),
                        exit = fadeOut(animationSpec = tween(0)) // Instant exit to avoid fade artifact
                    ) {
                        Text(
                            text = when (currentRoute) {
                                AssistantDetailRoutes.IMPORT -> stringResource(R.string.assistant_import_page_title)
                                AssistantDetailRoutes.EXTENDED_EDIT -> stringResource(R.string.assistant_extended_edit_title)
                                "agent_tasks" -> stringResource(R.string.agent_task_manager)
                                "agent_monitors" -> stringResource(R.string.agent_monitor_manager)
                                AssistantDetailRoutes.MILESTONES -> stringResource(R.string.assistant_milestone_page_title)
                                AssistantDetailRoutes.MILESTONE_EDIT -> {
                                    val editing = navBackStackEntry?.arguments?.getString("id")
                                    if (editing == null || editing == NEW_MILESTONE_ROUTE_ID) {
                                        stringResource(R.string.assistant_milestone_edit_title_new)
                                    } else {
                                        stringResource(R.string.assistant_milestone_edit_title_edit)
                                    }
                                }

                                AssistantDetailRoutes.MASTER_MEMORY -> stringResource(R.string.assistant_detail_master_memory_title)
                                AssistantDetailRoutes.MEMORY_MANAGE -> stringResource(R.string.assistant_detail_memory_manage_title)
                                else -> assistant.name.ifBlank {
                                    stringResource(R.string.assistant_page_default_assistant)
                                }
                            },
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    // 归档进行中时顶栏返回键点击会直接退出整个详情页（LocalNavController 是全局栈），同样需要确认
                    BackButton(onClick = {
                        when {
                            isArchivingL1 -> showArchiveExitConfirm = true
                            // 里程碑编辑页：顶栏返回同样要经过「放弃修改？」确认，由编辑页处理
                            currentRoute == AssistantDetailRoutes.MILESTONE_EDIT -> milestoneEditExitRequests.intValue++
                            else -> globalNavController.popBackStack()
                        }
                    })
                },
                actions = {
                    AnimatedVisibility(
                        visible = currentRoute == AssistantDetailRoutes.HOME,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                IconButton(onClick = { showExportMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Upload,
                                        contentDescription = stringResource(R.string.export_label)
                                    )
                                }

                                DropdownMenu(
                                    expanded = showExportMenu,
                                    onDismissRequest = { showExportMenu = false },
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = AppShapes.ButtonSquared
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.assistant_detail_export_bundle)) },
                                        onClick = {
                                            showExportMenu = false
                                            if (hasMemories || hasLorebooks) {
                                                showExportOptionsDialog = true
                                            } else {
                                                scope.launch {
                                                    isExporting = true
                                                    try {
                                                        val bytes = AssistantExportImport.exportToEvoliaBundle(
                                                            assistant = assistant,
                                                            context = context,
                                                            includeMemories = false,
                                                            includeLorebooks = false
                                                        )
                                                        pendingExportBytes = bytes
                                                        val fileName = AssistantExportImport.getSuggestedFileName(assistant, "evolia")
                                                        exportLauncher.launch(fileName)
                                                    } catch (e: Exception) {
                                                        e.printStackTrace()
                                                        toaster.show(context.getString(R.string.assistant_detail_export_failed, e.message ?: ""))
                                                    } finally {
                                                        isExporting = false
                                                    }
                                                }
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.assistant_detail_export_card_v2_json)) },
                                        onClick = {
                                            showExportMenu = false
                                            scope.launch {
                                                isExporting = true
                                                try {
                                                    val content = AssistantExportImport.exportToCharacterCardV2(assistant, context)
                                                    pendingExportContent = content
                                                    val fileName = AssistantExportImport.getSuggestedFileName(assistant, "card_v2")
                                                    exportLauncher.launch(fileName)
                                                } catch (e: Exception) {
                                                    e.printStackTrace()
                                                    toaster.show(context.getString(R.string.assistant_detail_export_failed, e.message ?: ""))
                                                } finally {
                                                    isExporting = false
                                                }
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.assistant_detail_export_card_v2_png)) },
                                        onClick = {
                                            showExportMenu = false
                                            scope.launch {
                                                isExporting = true
                                                try {
                                                    val bytes = AssistantExportImport.exportToCharacterCardPng(assistant, context)
                                                    if (bytes != null) {
                                                        pendingExportBytes = bytes
                                                        val fileName = AssistantExportImport.getSuggestedFileName(assistant, "card_v2_png")
                                                        pngExportLauncher.launch(fileName)
                                                    } else {
                                                        toaster.show(context.getString(R.string.assistant_detail_export_failed_png))
                                                    }
                                                } catch (e: Exception) {
                                                    e.printStackTrace()
                                                    toaster.show(context.getString(R.string.assistant_detail_export_failed, e.message ?: ""))
                                                } finally {
                                                    isExporting = false
                                                }
                                            }
                                        }
                                    )
                                }
                            }

                            // 迁移（搬家）按钮 - 只有主智能体显示
                            // 暂时隐藏导入按钮，待确认后再删除代码
                            /*
                            if (assistant.isMain) {
                                IconButton(onClick = { navController.navigate(AssistantDetailRoutes.IMPORT) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoveToInbox,
                                        contentDescription = stringResource(R.string.assistant_import_page_title)
                                    )
                                }
                            }
                            */
                        }
                    }
                }
            )
        },
    ) { innerPadding ->
        // 子页面（如里程碑编辑页）需要操作详情页内部导航栈来返回上一页
        CompositionLocalProvider(LocalAssistantDetailNavController provides navController) {
        NavHost(
            navController = navController,
            startDestination = AssistantDetailRoutes.HOME,
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
            enterTransition = {
                slideIntoContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.Left,
                    animationSpec = tween(300)
                ) + fadeIn(animationSpec = tween(300))
            },
            exitTransition = {
                slideOutOfContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.Left,
                    animationSpec = tween(300)
                ) + fadeOut(animationSpec = tween(300))
            },
            popEnterTransition = {
                slideIntoContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.Right,
                    animationSpec = tween(300)
                ) + fadeIn(animationSpec = tween(300))
            },
            popExitTransition = {
                slideOutOfContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.Right,
                    animationSpec = tween(300)
                ) + fadeOut(animationSpec = tween(300))
            }
        ) {
            composable(AssistantDetailRoutes.HOME) {
                AssistantDetailHome(
                    assistant = assistant,
                    onNavigateToProfile = { navController.navigate(AssistantDetailRoutes.PROFILE) },
                    onNavigateToModel = { navController.navigate(AssistantDetailRoutes.MODEL) },
                    onNavigateToPrompts = { navController.navigate(AssistantDetailRoutes.PROMPTS) },
                    onNavigateToContextManagement = { navController.navigate(AssistantDetailRoutes.CONTEXT_MANAGEMENT) },
                    onNavigateToTools = { navController.navigate(AssistantDetailRoutes.TOOLS) },
                    onNavigateToMemory = { navController.navigate(AssistantDetailRoutes.MEMORY) },
                    onNavigateToMasterMemory = { navController.navigate(AssistantDetailRoutes.MASTER_MEMORY) },
                    onNavigateToMemoryManage = { navController.navigate(AssistantDetailRoutes.MEMORY_MANAGE) },
                    onNavigateToMilestones = { navController.navigate(AssistantDetailRoutes.MILESTONES) },
                    onNavigateToUI = { navController.navigate(AssistantDetailRoutes.UI) },
                    onNavigateToAdvanced = { navController.navigate(AssistantDetailRoutes.ADVANCED) },
                    onNavigateToHistoryCall = {
                        globalNavController.navigate(Screen.HistoryCall(assistantId = id))
                    },
                    onNavigateToVoice = {
                        globalNavController.navigate(Screen.AssistantVoice(assistantId = id))
                    },
                    onClearConversationsAndSegments = { vm.clearConversationsAndSegmentMemory() }
                )
            }

            // Profile (Identity, Tags, Appearance)
            composable(AssistantDetailRoutes.PROFILE) {
                AssistantProfileSubPage(
                    assistant = assistant,
                    tags = tags,
                    onUpdate = ::onUpdate,
                    vm = vm,
                    onNavigateToExtendedEdit = { navController.navigate(AssistantDetailRoutes.EXTENDED_EDIT) }
                )
            }

            // Model (Chat model, parameters, reasoning)
            composable(AssistantDetailRoutes.MODEL) {
                AssistantModelSubPage(
                    assistant = assistant,
                    globalSettings = settings,
                    providers = providers,
                    onUpdate = ::onUpdate
                )
            }

            // Prompts
            composable(AssistantDetailRoutes.PROMPTS) {
                AssistantPromptSubPage(
                    assistant = assistant,
                    onUpdate = { onUpdate(it) },
                    vm = vm
                )
            }

            // Context Management
            composable(AssistantDetailRoutes.CONTEXT_MANAGEMENT) {
                AssistantContextManagementSubPage(
                    assistant = assistant,
                    onUpdate = { onUpdate(it) },
                    onNavigateToLorebooks = { navController.navigate(AssistantDetailRoutes.LOREBOOKS) },
                    onNavigateToModels = { navController.navigate(AssistantDetailRoutes.MODEL) }
                )
            }

            // Lorebooks (nested under Context Management)
            composable(AssistantDetailRoutes.LOREBOOKS) {
                AssistantLorebooksSubPage(
                    assistant = assistant,
                    onUpdate = ::onUpdate,
                    vm = vm
                )
            }

            // Tools
            composable(AssistantDetailRoutes.TOOLS) {
                AssistantToolsSubPage(
                    assistant = assistant,
                    onUpdate = ::onUpdate,
                    vm = vm,
                    mcpServerConfigs = mcpServerConfigs
                )
            }

            // Memory（记忆设置：记忆系统规则与参数；列表与关系档案拆到下面两个入口）
            composable(AssistantDetailRoutes.MEMORY) {
                val embeddingProgress by vm.embeddingProgress.collectAsStateWithLifecycle()
                val estimatedMemoryCapacity by vm.estimatedMemoryCapacity.collectAsStateWithLifecycle()
                val needsEmbeddingRegeneration by vm.needsEmbeddingRegeneration.collectAsStateWithLifecycle()
                val retrievalResults by vm.retrievalResults.collectAsStateWithLifecycle()
                AssistantMemorySettings(
                    assistant = assistant,
                    memories = memories,
                    onUpdateAssistant = { onUpdate(it) },
                    onDeleteMemory = { vm.deleteMemory(it) },
                    onAddMemory = { vm.addMemory(it) },
                    onUpdateMemory = { vm.updateMemory(it) },
                    onRegenerateSegment = { memory, requirement -> vm.regenerateSegment(memory, requirement) },
                    onRegenerateEmbeddings = { vm.regenerateEmbeddings() },
                    embeddingProgress = embeddingProgress,
                    onTestRetrieval = { vm.testRetrieval(it) },
                    retrievalResults = retrievalResults,
                    assistantDetailVM = vm,
                    estimatedMemoryCapacity = estimatedMemoryCapacity,
                    needsEmbeddingRegeneration = needsEmbeddingRegeneration,
                    initialMemoryTab = initialMemoryTab,
                    scrollToMemoryId = scrollToMemoryId,
                    onNavigateToModels = { navController.navigate(AssistantDetailRoutes.MODEL) }
                )
            }

            // 关系档案管理（原记忆页的「关系档案」区块）
            composable(AssistantDetailRoutes.MASTER_MEMORY) {
                AssistantMemorySettings(
                    assistant = assistant,
                    memories = memories,
                    onUpdateAssistant = { onUpdate(it) },
                    onDeleteMemory = { vm.deleteMemory(it) },
                    onAddMemory = { vm.addMemory(it) },
                    onUpdateMemory = { vm.updateMemory(it) },
                    onRegenerateSegment = { memory, requirement -> vm.regenerateSegment(memory, requirement) },
                    onRegenerateEmbeddings = { vm.regenerateEmbeddings() },
                    onTestRetrieval = { vm.testRetrieval(it) },
                    assistantDetailVM = vm,
                    estimatedMemoryCapacity = 0,
                    section = AssistantMemorySection.MASTER,
                    onNavigateToMemorySettings = { navController.navigate(AssistantDetailRoutes.MEMORY) }
                )
            }

            // 记忆管理（原记忆页的记忆统计与「管理记忆」区块）
            composable(AssistantDetailRoutes.MEMORY_MANAGE) {
                val estimatedMemoryCapacity by vm.estimatedMemoryCapacity.collectAsStateWithLifecycle()
                val needsEmbeddingRegeneration by vm.needsEmbeddingRegeneration.collectAsStateWithLifecycle()
                val retrievalResults by vm.retrievalResults.collectAsStateWithLifecycle()
                AssistantMemorySettings(
                    assistant = assistant,
                    memories = memories,
                    onUpdateAssistant = { onUpdate(it) },
                    onDeleteMemory = { vm.deleteMemory(it) },
                    onAddMemory = { vm.addMemory(it) },
                    onUpdateMemory = { vm.updateMemory(it) },
                    onRegenerateSegment = { memory, requirement -> vm.regenerateSegment(memory, requirement) },
                    onRegenerateEmbeddings = { vm.regenerateEmbeddings() },
                    onTestRetrieval = { vm.testRetrieval(it) },
                    retrievalResults = retrievalResults,
                    assistantDetailVM = vm,
                    estimatedMemoryCapacity = estimatedMemoryCapacity,
                    needsEmbeddingRegeneration = needsEmbeddingRegeneration,
                    initialMemoryTab = initialMemoryTab,
                    scrollToMemoryId = scrollToMemoryId,
                    section = AssistantMemorySection.MANAGE,
                    onNavigateToMemorySettings = { navController.navigate(AssistantDetailRoutes.MEMORY) }
                )
            }

            // 里程碑管理（仅主 Agent 有入口）
            composable(AssistantDetailRoutes.MILESTONES) {
                AssistantMilestonePage(
                    assistantId = id,
                    onNavigateToEdit = { milestoneId ->
                        navController.navigate(AssistantDetailRoutes.MILESTONE_EDIT.substringBefore("{") + milestoneId)
                    }
                )
            }

            // 里程碑编辑（id = new 表示新增）
            composable(AssistantDetailRoutes.MILESTONE_EDIT) { entry ->
                AssistantMilestoneEditPage(
                    assistantId = id,
                    milestoneId = entry.arguments?.getString("id") ?: NEW_MILESTONE_ROUTE_ID,
                    exitRequestCount = milestoneEditExitRequests
                )
            }

            // UI Customization
            composable(AssistantDetailRoutes.UI) {
                AssistantUISubPage(
                    assistant = assistant,
                    onUpdate = ::onUpdate
                )
            }

            // Advanced
            composable(AssistantDetailRoutes.ADVANCED) {
                AssistantAdvancedSubPage(
                    assistant = assistant,
                    onUpdate = { onUpdate(it) },
                    onNavigateToAgentTasks = { navController.navigate("agent_tasks") },
                    onNavigateToAgentMonitors = { navController.navigate("agent_monitors") }
                )
            }

            // Extended Edit
            composable(AssistantDetailRoutes.EXTENDED_EDIT) {
                AssistantExtendedEditPage(vm = vm)
            }

            // Agent Task
            composable("agent_tasks") {
                AssistantAgentTaskPage(assistantId = id)
            }

            // Agent Monitor
            composable("agent_monitors") {
                AssistantAgentMonitorPage(assistantId = id)
            }

            // 搬家页面入口
            composable(AssistantDetailRoutes.IMPORT) {
                AssistantImportPage(
                    assistant = assistant,
                    onUpdate = ::onUpdate,
                    vm = vm
                )
            }
        }
        }
    }

    if (showArchiveExitConfirm) {
        ConfirmDialog(
            onDismissRequest = { showArchiveExitConfirm = false },
            onConfirm = {
                showArchiveExitConfirm = false
                globalNavController.popBackStack()
            },
            title = stringResource(R.string.manual_archive_exit_confirm_title),
            text = stringResource(R.string.manual_archive_exit_confirm_message),
            confirmText = stringResource(R.string.manual_archive_exit_confirm_leave),
            dismissText = stringResource(R.string.manual_archive_exit_confirm_stay)
        )
    }

    if (showExportOptionsDialog) {
        me.rerere.rikkahub.ui.pages.chat.ExportOptionsDialog(
            title = stringResource(R.string.assistant_detail_export_options),
            onDismissRequest = { showExportOptionsDialog = false },
            showMemoriesOption = hasMemories,
            showLorebooksOption = hasLorebooks,
            onConfirm = { includeMemories, includeLorebooks ->
                showExportOptionsDialog = false
                scope.launch {
                    isExporting = true
                    try {
                        val bytes = AssistantExportImport.exportToEvoliaBundle(
                            assistant = assistant,
                            context = context,
                            includeMemories = includeMemories,
                            includeLorebooks = includeLorebooks
                        )
                        pendingExportBytes = bytes
                        val fileName = AssistantExportImport.getSuggestedFileName(assistant, "evolia")
                        exportLauncher.launch(fileName)
                    } catch (e: Exception) {
                        e.printStackTrace()
                        toaster.show(context.getString(R.string.assistant_detail_export_failed, e.message ?: ""))
                    } finally {
                        isExporting = false
                    }
                }
            }
        )
    }

    me.rerere.rikkahub.common.ui.components.FullscreenLoadingOverlay(
        visible = isExporting,
        icon = Icons.Rounded.Upload,
        hint = stringResource(R.string.assistant_importer_exporting)
    )
}

/**
 * Home screen with header and navigation cards
 */
@Composable
private fun AssistantDetailHome(
    assistant: Assistant,
    onNavigateToProfile: () -> Unit,
    onNavigateToModel: () -> Unit,
    onNavigateToPrompts: () -> Unit,
    onNavigateToContextManagement: () -> Unit,
    onNavigateToTools: () -> Unit,
    onNavigateToMemory: () -> Unit,
    onNavigateToMasterMemory: () -> Unit,
    onNavigateToMemoryManage: () -> Unit,
    onNavigateToMilestones: () -> Unit,
    onNavigateToUI: () -> Unit,
    onNavigateToAdvanced: () -> Unit,
    onNavigateToHistoryCall: () -> Unit,
    onNavigateToVoice: () -> Unit,
    onClearConversationsAndSegments: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        // ═══════════════════════════════════════════════════════════════════
        // HEADER SECTION - Assistant Profile Card
        // ═══════════════════════════════════════════════════════════════════
        Surface(
            onClick = onNavigateToProfile,
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Row(
                modifier = Modifier.padding(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Hero animation for smooth List ↔ Home transition
                UIAvatar(
                    value = assistant.avatar,
                    name = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) },
                    onUpdate = null, // Read-only in home view
                    modifier = Modifier
                        .size(64.dp)
                        .heroAnimation(key = "assistant_avatar_${assistant.id}")
                )

                Spacer(Modifier.width(20.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                }

                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // ═══════════════════════════════════════════════════════════════════
        // NAVIGATION CARDS - Grouped properly
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.assistant_detail_group_configuration)) {

            NavigationCard(
                icon = Icons.AutoMirrored.Rounded.Chat,
                title = stringResource(R.string.assistant_page_tab_prompt),
                description = stringResource(R.string.assistant_detail_prompts_desc),
                onClick = onNavigateToPrompts
            )

            NavigationCard(
                icon = Icons.Rounded.DataObject,
                title = stringResource(R.string.context_management_title),
                description = stringResource(R.string.context_management_desc),
                onClick = onNavigateToContextManagement
            )

            NavigationCard(
                icon = Icons.Rounded.Psychology,
                title = stringResource(R.string.assistant_detail_models_title),
                description = stringResource(R.string.assistant_detail_models_desc),
                onClick = onNavigateToModel
            )

            // 原「能力」分组：记忆设置（记忆系统规则与参数）、工具与搜索
            // 移到「配置」分组，与模型/上下文管理/提示词同级
            NavigationCard(
                icon = Icons.Rounded.Memory,
                title = stringResource(R.string.assistant_detail_memory_settings_title),
                description = stringResource(R.string.assistant_detail_memory_settings_desc),
                onClick = onNavigateToMemory
            )

            NavigationCard(
                icon = Icons.Rounded.Build,
                title = stringResource(R.string.assistant_detail_tools_search_title),
                description = stringResource(R.string.assistant_detail_tools_search_desc),
                onClick = onNavigateToTools
            )
        }

        // 关系与记忆：里程碑管理（仅主 Agent）/ 关系档案管理 / 记忆管理
        // 记忆设置（规则与参数）已移到上方「配置」分组，与「记忆管理」（管理已存储的内容）职责分开
        SettingsGroup(title = stringResource(R.string.assistant_detail_group_relation_memory)) {
            if (assistant.isMain) {
                NavigationCard(
                    icon = Icons.Rounded.Flag,
                    title = stringResource(R.string.assistant_detail_milestone_manage_title),
                    description = stringResource(R.string.assistant_detail_milestone_manage_desc),
                    onClick = onNavigateToMilestones
                )
            }

            NavigationCard(
                icon = Icons.Rounded.Favorite,
                title = stringResource(R.string.assistant_detail_master_memory_title),
                description = stringResource(R.string.assistant_detail_master_memory_desc),
                onClick = onNavigateToMasterMemory
            )

            NavigationCard(
                icon = Icons.Rounded.Category,
                title = stringResource(R.string.assistant_detail_memory_manage_title),
                description = stringResource(R.string.assistant_detail_memory_manage_desc),
                onClick = onNavigateToMemoryManage
            )
        }

        SettingsGroup(title = stringResource(R.string.assistant_detail_group_chat_call)) {
            NavigationCard(
                icon = Icons.Rounded.History,
                title = stringResource(R.string.assistant_detail_history_call_title),
                description = stringResource(R.string.assistant_detail_history_call_desc),
                onClick = onNavigateToHistoryCall
            )
            NavigationCard(
                icon = Icons.Rounded.RecordVoiceOver,
                title = stringResource(R.string.assistant_voice_title),
                description = stringResource(R.string.assistant_voice_entry_desc),
                onClick = onNavigateToVoice
            )
        }

        // 原「能力」分组已移除：记忆设置、工具与搜索并入上方「配置」分组

        SettingsGroup(title = stringResource(R.string.assistant_detail_group_other)) {
            NavigationCard(
                icon = Icons.Rounded.Palette,
                title = stringResource(R.string.assistant_detail_ui_customization_title),
                description = stringResource(R.string.assistant_detail_ui_customization_desc),
                onClick = onNavigateToUI
            )

            NavigationCard(
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.assistant_detail_advanced_title),
                description = stringResource(R.string.assistant_detail_advanced_desc),
                onClick = onNavigateToAdvanced
            )

            // 清空对话及片段记忆（危险操作，需二次确认）
            var showClearConfirmDialog by remember { mutableStateOf(false) }

            SettingGroupItem(
                title = stringResource(R.string.clear_conversations_and_segments_title),
                subtitle = stringResource(R.string.clear_conversations_and_segments_desc),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.CleaningServices,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                onClick = { showClearConfirmDialog = true }
            )

            if (showClearConfirmDialog) {
                ConfirmDialog(
                    onDismissRequest = { showClearConfirmDialog = false },
                    title = stringResource(R.string.clear_conversations_and_segments_title),
                    text = stringResource(R.string.clear_conversations_and_segments_confirm),
                    confirmText = stringResource(R.string.confirm),
                    dismissText = stringResource(R.string.cancel),
                    dangerous = true,
                    onConfirm = {
                        showClearConfirmDialog = false
                        onClearConversationsAndSegments()
                    }
                )
            }
        }

        Spacer(Modifier.height(32.dp))
    }
}

/**
 * Navigation card component with proper styling
 */
@Composable
private fun NavigationCard(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    SettingGroupItem(
        title = title,
        subtitle = description,
        icon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        onClick = onClick
    )
}
