package me.rerere.rikkahub.ui.pages.assistant.detail

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import me.rerere.rikkahub.ui.components.ui.BetaBadge
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.ToolLoopGuard
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.core.data.model.LocalToolOption
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.AssistantSearchMode
import me.rerere.rikkahub.data.datastore.SecretKeyManager
import me.rerere.rikkahub.data.datastore.SettingsStore
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.ui.components.ai.ExtensionPickerButton
import me.rerere.rikkahub.ui.components.ai.McpPickerButton
import me.rerere.rikkahub.ui.components.ai.pickerCandidates
import me.rerere.rikkahub.ui.components.ui.Select
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.setting.components.SettingsGroup
import me.rerere.rikkahub.ui.pages.setting.components.SettingGroupItem
import me.rerere.rikkahub.ui.pages.setting.components.CollapsibleSettingsGroup
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.groupContainerColor
import me.rerere.search.SearchServiceOptions
import org.koin.compose.koinInject

/**
 * Tools & Search tab - Combined search, local tools, and MCP settings.
 * Designed with cohesive SettingsGroup pattern.
 */
@Composable
fun AssistantToolsSubPage(
    assistant: Assistant,
    onUpdate: (Assistant) -> Unit,
    vm: AssistantDetailVM,
    mcpServerConfigs: List<McpServerConfig>
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val secretKeyManager = koinInject<SecretKeyManager>()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        // ═══════════════════════════════════════════════════════════════════
        // SEARCH GROUP
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.assistant_tools_group_search)) {
            // Build options list for Select
            val currentSearchMode = assistant.searchMode

            // Create sealed class options for the selector
            data class SearchOption(val mode: AssistantSearchMode, val displayName: String)

            val searchOptions = buildList {
                add(SearchOption(AssistantSearchMode.Off, stringResource(R.string.assistant_tools_search_off)))
                settings.searchServices.forEachIndexed { index, service ->
                    val name = SearchServiceOptions.TYPES[service::class] ?: "Provider ${index + 1}"
                    add(SearchOption(AssistantSearchMode.Provider(index), name))
                }
            }

            val selectedOption = searchOptions.find { option ->
                when (val mode = option.mode) {
                    is AssistantSearchMode.Off -> currentSearchMode is AssistantSearchMode.Off || currentSearchMode is AssistantSearchMode.BuiltIn
                    is AssistantSearchMode.BuiltIn -> currentSearchMode is AssistantSearchMode.BuiltIn
                    is AssistantSearchMode.Provider -> currentSearchMode is AssistantSearchMode.Provider && currentSearchMode.index == mode.index
                }
            } ?: searchOptions.first()

            SettingGroupItem(
                title = stringResource(R.string.assistant_tools_search_provider),
                subtitle = selectedOption.displayName,
                trailing = {
                    Select(
                        options = searchOptions,
                        selectedOption = selectedOption,
                        onOptionSelected = { option ->
                            onUpdate(assistant.copy(searchMode = option.mode))
                        },
                        optionToString = { it.displayName },
                        modifier = Modifier.width(150.dp)
                    )
                }
            )

            // Prefer Built-in Search
            SettingGroupItem(
                title = stringResource(R.string.assistant_tools_prefer_built_in_search),
                subtitle = stringResource(R.string.assistant_tools_prefer_built_in_search_desc),
                trailing = {
                    HapticSwitch(
                        checked = assistant.preferBuiltInSearch,
                        onCheckedChange = { onUpdate(assistant.copy(preferBuiltInSearch = it)) }
                    )
                }
            )
        }

        // ═══════════════════════════════════════════════════════════════════
        // TOOL CALLING GROUP
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.assistant_tools_group_tool_calling)) {
            // 连续调用工具次数（单次用户请求内允许的最大工具调用轮次），范围 10~30。
            // 越界的历史/导入数据先收敛进合法区间再展示；滑动结束才写回助手配置。
            val configuredToolRounds = assistant.maxToolRounds.coerceIn(
                ToolLoopGuard.MIN_TOOL_ROUNDS,
                ToolLoopGuard.MAX_TOOL_ROUNDS
            )
            var toolRoundsSliderValue by remember(configuredToolRounds) {
                mutableFloatStateOf(configuredToolRounds.toFloat())
            }

            SliderSettingCard(
                title = stringResource(R.string.assistant_tools_max_tool_rounds_title),
                value = toolRoundsSliderValue,
                valueText = stringResource(
                    R.string.assistant_tools_max_tool_rounds_value,
                    toolRoundsSliderValue.roundToInt()
                ),
                description = stringResource(R.string.assistant_tools_max_tool_rounds_desc),
                onValueChange = { toolRoundsSliderValue = it },
                onValueChangeFinished = {
                    val newValue = toolRoundsSliderValue.roundToInt()
                    onUpdate(assistant.copy(maxToolRounds = newValue))
                },
                valueRange = ToolLoopGuard.MIN_TOOL_ROUNDS.toFloat()..ToolLoopGuard.MAX_TOOL_ROUNDS.toFloat(),
                steps = ToolLoopGuard.MAX_TOOL_ROUNDS - ToolLoopGuard.MIN_TOOL_ROUNDS - 1
            )
        }

        // ═══════════════════════════════════════════════════════════════════
        // LOCAL TOOLS GROUP（2026-11-22：按用途拆成 4 个可折叠分组，
        // 默认展开「有已启用项」的分组，减少长列表噪音）
        // ═══════════════════════════════════════════════════════════════════
        val deviceControlPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            val newLocalTools = assistant.localTools + LocalToolOption.DeviceControl
            onUpdate(assistant.copy(localTools = newLocalTools))
        }

        val callControlPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                val newLocalTools = assistant.localTools + LocalToolOption.CallControl
                onUpdate(assistant.copy(localTools = newLocalTools))
            }
        }

        // 摄像头拍照功能已合并到 Device Control 开关下（共享 CAMERA 权限申请）

        // ---------- 系统与设备 ----------
        CollapsibleLocalToolGroup(
            title = "系统与设备",
            tools = buildList {
                if (assistant.isMain) {
                    add(LocalToolOption.DeviceControl)
                    add(LocalToolOption.PeekUser)
                }
                add(LocalToolOption.CallControl)
                add(LocalToolOption.PrintContent)
            },
            enabledTools = assistant.localTools,
        ) {
            if (assistant.isMain) {
                // Device Control（含摄像头拍照功能，已合并）
                SettingGroupItem(
                    title = stringResource(R.string.assistant_tools_device_control_title),
                    subtitle = stringResource(R.string.assistant_tools_device_control_desc),
                    trailing = {
                        HapticSwitch(
                            checked = assistant.localTools.any {
                                it is LocalToolOption.DeviceControl ||
                                    @Suppress("DEPRECATION") it is LocalToolOption.CameraCapture
                            },
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    val permissions = buildList {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                        add(Manifest.permission.CAMERA)
                                        add(Manifest.permission.CHANGE_WIFI_STATE)
                                    }

                                    deviceControlPermissionLauncher.launch(permissions.toTypedArray())
                                } else {
                                    // 同时清理 DeviceControl 和废弃的 CameraCapture
                                    val newLocalTools = assistant.localTools.filterNot {
                                        it is LocalToolOption.DeviceControl ||
                                            @Suppress("DEPRECATION") it is LocalToolOption.CameraCapture
                                    }
                                    onUpdate(assistant.copy(localTools = newLocalTools))
                                }
                            }
                        )
                    }
                )

                // Peek User (手机状态监控)
                SettingGroupItem(
                    title = stringResource(R.string.assistant_page_local_tools_peek_user_title),
                    subtitle = stringResource(R.string.tool_peek_user_desc),
                    trailing = {
                        HapticSwitch(
                            checked = assistant.localTools.contains(LocalToolOption.PeekUser),
                            onCheckedChange = { enabled ->
                                val newLocalTools = if (enabled) {
                                    assistant.localTools + LocalToolOption.PeekUser
                                } else {
                                    assistant.localTools - LocalToolOption.PeekUser
                                }
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        )
                    }
                )
            }

            // Call Control（语音通话控制：拨打/挂断）
            val callControlEnabled = assistant.localTools.contains(LocalToolOption.CallControl)
            SettingGroupItem(
                title = "语音通话控制",
                subtitle = "允许 AI 主动拨打或挂断与你的语音通话。挂断和拨打都由 AI 通过工具调用控制，不再额外消耗背景模型调用。",
                trailing = {
                    HapticSwitch(
                        checked = callControlEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                callControlPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                val newLocalTools = assistant.localTools - LocalToolOption.CallControl
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        }
                    )
                },
                onClick = {
                    val enabled = !assistant.localTools.contains(LocalToolOption.CallControl)
                    if (enabled) {
                        callControlPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        val newLocalTools = assistant.localTools - LocalToolOption.CallControl
                        onUpdate(assistant.copy(localTools = newLocalTools))
                    }
                }
            )

            // Print Content：打印内容到热敏打印机
            val printContentEnabled = assistant.localTools.contains(LocalToolOption.PrintContent)
            SettingGroupItem(
                title = stringResource(R.string.assistant_page_local_tools_print_content_title),
                subtitle = stringResource(R.string.assistant_page_local_tools_print_content_desc),
                trailing = {
                    HapticSwitch(
                        checked = printContentEnabled,
                        onCheckedChange = { enabled ->
                            val newLocalTools = if (enabled) {
                                assistant.localTools + LocalToolOption.PrintContent
                            } else {
                                assistant.localTools - LocalToolOption.PrintContent
                            }
                            onUpdate(assistant.copy(localTools = newLocalTools))
                        }
                    )
                },
                onClick = {
                    val enabled = !printContentEnabled
                    val newLocalTools = if (enabled) {
                        assistant.localTools + LocalToolOption.PrintContent
                    } else {
                        assistant.localTools - LocalToolOption.PrintContent
                    }
                    onUpdate(assistant.copy(localTools = newLocalTools))
                }
            )
        }

        // ---------- 执行环境（仅主智能体） ----------
        if (assistant.isMain) {
            CollapsibleLocalToolGroup(
                title = "执行环境",
                tools = listOf(
                    LocalToolOption.JavascriptEngine,
                    LocalToolOption.PythonEngine,
                ),
                enabledTools = assistant.localTools,
            ) {
                // JavaScript Engine
                SettingGroupItem(
                    title = stringResource(R.string.assistant_page_local_tools_javascript_engine_title),
                    subtitle = stringResource(R.string.assistant_page_local_tools_javascript_engine_desc),
                    trailing = {
                        HapticSwitch(
                            checked = assistant.localTools.contains(LocalToolOption.JavascriptEngine),
                            onCheckedChange = { enabled ->
                                val newLocalTools = if (enabled) {
                                    assistant.localTools + LocalToolOption.JavascriptEngine
                                } else {
                                    assistant.localTools - LocalToolOption.JavascriptEngine
                                }
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        )
                    }
                )

                // Python Engine
                val pythonOption = assistant.localTools.filterIsInstance<LocalToolOption.PythonEngine>().firstOrNull()
                SettingGroupItem(
                    title = stringResource(R.string.assistant_page_local_tools_python_engine_title),
                    subtitle = stringResource(R.string.assistant_page_local_tools_python_engine_desc),
                    trailing = {
                        HapticSwitch(
                            checked = pythonOption != null,
                            onCheckedChange = { enabled ->
                                val newLocalTools = if (enabled) {
                                    assistant.localTools + LocalToolOption.PythonEngine
                                } else {
                                    assistant.localTools.filterNot { it is LocalToolOption.PythonEngine }
                                }
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        )
                    }
                )
                if (pythonOption != null) {
                    val access = koinInject<SettingsStore>().pythonNetworkAccess
                    val grant by access.grant.collectAsStateWithLifecycle()
                    val scope = rememberCoroutineScope()
                    val epoch = grant.epoch
                    SettingGroupItem(
                        title = stringResource(R.string.assistant_page_local_tools_python_internet_title),
                        subtitle = stringResource(
                            if (grant.storageError) R.string.python_network_storage_error
                            else R.string.assistant_page_local_tools_python_internet_desc
                        ),
                        trailing = {
                            HapticSwitch(
                                checked = grant.mainId == assistant.id && grant.enabled,
                                enabled = grant.mainId == assistant.id,
                                optimistic = false,
                                onCheckedChange = { enabled ->
                                    scope.launch { access.setEnabled(assistant.id, epoch, enabled) }
                                },
                            )
                        },
                    )
                }
            }
        }

        // ---------- 日程与自动化（仅主智能体） ----------
        if (assistant.isMain) {
            CollapsibleLocalToolGroup(
                title = "日程与自动化",
                tools = listOf(
                    LocalToolOption.ScheduleManagement,
                    LocalToolOption.AgentAutomation,
                ),
                enabledTools = assistant.localTools,
            ) {
                // Schedule Management
                SettingGroupItem(
                    title = stringResource(R.string.discover_page_schedule),
                    subtitle = stringResource(R.string.schedule_button_tip),
                    trailing = {
                        HapticSwitch(
                            checked = assistant.localTools.contains(LocalToolOption.ScheduleManagement),
                            onCheckedChange = { enabled ->
                                val newLocalTools = if (enabled) {
                                    assistant.localTools + LocalToolOption.ScheduleManagement
                                } else {
                                    assistant.localTools - LocalToolOption.ScheduleManagement
                                }
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        )
                    },
                    onClick = {
                        val enabled = !assistant.localTools.contains(LocalToolOption.ScheduleManagement)
                        val newLocalTools = if (enabled) {
                            assistant.localTools + LocalToolOption.ScheduleManagement
                        } else {
                            assistant.localTools - LocalToolOption.ScheduleManagement
                        }
                        onUpdate(assistant.copy(localTools = newLocalTools))
                    }
                )

                val automationEnabled = assistant.localTools.contains(LocalToolOption.AgentAutomation)
                SettingGroupItem(
                    title = stringResource(R.string.agent_automation_title),
                    subtitle = stringResource(R.string.agent_automation_desc),
                    trailing = {
                        HapticSwitch(
                            checked = automationEnabled,
                            onCheckedChange = { enabled ->
                                val newLocalTools = if (enabled) {
                                    assistant.localTools + LocalToolOption.AgentAutomation
                                } else {
                                    assistant.localTools - LocalToolOption.AgentAutomation
                                }
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        )
                    }
                )
            }
        }

        // ---------- 沟通与创作 ----------
        CollapsibleLocalToolGroup(
            title = "沟通与创作",
            tools = buildList {
                add(LocalToolOption.EmailService)
                add(LocalToolOption.RadioStation)
                add(LocalToolOption.ImageGeneration)
                if (assistant.isMain) add(LocalToolOption.UpdateProfile)
            },
            enabledTools = assistant.localTools,
        ) {
            // Email Service (Available for all assistants)
            val emailEnabled = assistant.localTools.contains(LocalToolOption.EmailService)
            SettingGroupItem(
                title = stringResource(R.string.assistant_page_local_tools_email_service_title),
                subtitle = stringResource(R.string.assistant_page_local_tools_email_service_desc),
                trailing = {
                    HapticSwitch(
                        checked = emailEnabled,
                        onCheckedChange = { enabled ->
                            val newLocalTools = if (enabled) {
                                assistant.localTools + LocalToolOption.EmailService
                            } else {
                                assistant.localTools - LocalToolOption.EmailService
                            }
                            onUpdate(assistant.copy(localTools = newLocalTools))
                        }
                    )
                }
            )

            // 警告提示：如果开启了邮件工具但没配置全局账号/授权码
            val isEmailConfigured =
                settings.emailConfig.account.isNotBlank() && secretKeyManager.getEmailPassword("").isNotBlank()
            AnimatedVisibility(visible = emailEnabled && !isEmailConfigured) {
                SettingGroupItem(
                    title = stringResource(R.string.assistant_tools_email_not_configured_warning),
                    subtitle = stringResource(R.string.assistant_tools_email_not_configured_warning_desc),
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    onClick = {
                        navController.navigate(Screen.SettingEmail)
                    }
                )
            }

            // 小机电台（按需 Schema 双固定工具，AGENTS.md 12.4）
            val radioEnabled = assistant.localTools.contains(LocalToolOption.RadioStation)
            SettingGroupItem(
                title = stringResource(R.string.assistant_tools_radio_title),
                subtitle = stringResource(R.string.assistant_tools_radio_desc),
                trailing = {
                    HapticSwitch(
                        checked = radioEnabled,
                        onCheckedChange = { enabled ->
                            val newLocalTools = if (enabled) {
                                assistant.localTools + LocalToolOption.RadioStation
                            } else {
                                assistant.localTools - LocalToolOption.RadioStation
                            }
                            onUpdate(assistant.copy(localTools = newLocalTools))
                        }
                    )
                }
            )

            // Image Generation
            SettingGroupItem(
                title = stringResource(R.string.img_gen_title),
                subtitle = stringResource(R.string.assistant_page_local_tools_image_generation_desc),
                trailing = {
                    HapticSwitch(
                        checked = assistant.localTools.contains(LocalToolOption.ImageGeneration),
                        onCheckedChange = { enabled ->
                            val newLocalTools = if (enabled) {
                                assistant.localTools + LocalToolOption.ImageGeneration
                            } else {
                                assistant.localTools - LocalToolOption.ImageGeneration
                            }
                            onUpdate(assistant.copy(localTools = newLocalTools))
                        }
                    )
                }
            )

            // Update Profile (资料维护)：仅主智能体
            if (assistant.isMain) {
                val updateProfileEnabled = assistant.localTools.contains(LocalToolOption.UpdateProfile)
                SettingGroupItem(
                    title = stringResource(R.string.assistant_page_local_tools_update_profile_title),
                    subtitle = stringResource(R.string.assistant_page_local_tools_update_profile_desc),
                    trailing = {
                        HapticSwitch(
                            checked = updateProfileEnabled,
                            onCheckedChange = { enabled ->
                                val newLocalTools = if (enabled) {
                                    assistant.localTools + LocalToolOption.UpdateProfile
                                } else {
                                    assistant.localTools - LocalToolOption.UpdateProfile
                                }
                                onUpdate(assistant.copy(localTools = newLocalTools))
                            }
                        )
                    }
                )
            }
        }
        // ═══════════════════════════════════════════════════════════════════
        // 拓展工具（2026-11-19 合并：Mini Apps 与 Tools 合并为一个模块，
        // 模块内分「小应用 / 工具」两个条目；MCP 服务器卡片+抽屉同款交互；
        // 开关 = 该助手是否可调用对应扩展内已全局启用的 Tools。无工具的
        // Mini App 不在此展示——本页只配置助手可调用的工具）
        // ═══════════════════════════════════════════════════════════════════
        val extensionRegistry = koinInject<ExtensionRegistry>()
        val installedExtensions = extensionRegistry.installedExtensions.value
        val devAccess = koinInject<SettingsStore>().extensionDevAccess
        val canConfigureDev = devAccess.runtimeReady && assistant.isMain &&
            settings.assistants.singleOrNull { it.isMain }?.id == assistant.id
        if (canConfigureDev || pickerCandidates(installedExtensions, ExtensionType.MINI_APP).isNotEmpty() ||
            pickerCandidates(installedExtensions, ExtensionType.TOOL).isNotEmpty()
        ) {
            SettingsGroup(title = stringResource(R.string.assistant_tools_extension_title), badge = { BetaBadge() }) {
                if (canConfigureDev) {
                    val grant by devAccess.grant.collectAsStateWithLifecycle()
                    val scope = rememberCoroutineScope()
                    val epoch = grant.epoch
                    SettingGroupItem(
                        title = stringResource(R.string.assistant_extension_dev),
                        subtitle = stringResource(
                            if (grant.storageError) R.string.assistant_extension_dev_storage_error
                            else R.string.assistant_extension_dev_desc
                        ),
                        trailing = {
                            HapticSwitch(
                                checked = grant.mainId == assistant.id && grant.enabled,
                                enabled = grant.mainId == assistant.id,
                                optimistic = false,
                                onCheckedChange = { enabled ->
                                    scope.launch { devAccess.setEnabled(assistant.id, epoch, enabled) }
                                },
                            )
                        },
                    )
                }
                if (pickerCandidates(installedExtensions, ExtensionType.MINI_APP).isNotEmpty()) {
                    SettingGroupItem(
                        title = stringResource(R.string.extension_kind_mini_apps),
                        subtitle = stringResource(R.string.assistant_tools_mini_apps_desc),
                        trailing = {
                            ExtensionPickerButton(
                                assistant = assistant,
                                registry = extensionRegistry,
                                kind = ExtensionType.MINI_APP,
                                onUpdateAssistant = onUpdate,
                            )
                        }
                    )
                }
                if (pickerCandidates(installedExtensions, ExtensionType.TOOL).isNotEmpty()) {
                    SettingGroupItem(
                        title = stringResource(R.string.extension_kind_tools),
                        subtitle = stringResource(R.string.assistant_tools_tools_desc),
                        trailing = {
                            ExtensionPickerButton(
                                assistant = assistant,
                                registry = extensionRegistry,
                                kind = ExtensionType.TOOL,
                                onUpdateAssistant = onUpdate,
                            )
                        }
                    )
                }
            }
        }
        // ═══════════════════════════════════════════════════════════════════
        // MCP GROUP (only show if servers configured)
        // ═══════════════════════════════════════════════════════════════════
        if (mcpServerConfigs.isNotEmpty()) {
            SettingsGroup(title = stringResource(R.string.assistant_page_tab_mcp)) {
                SettingGroupItem(
                    title = stringResource(R.string.assistant_tools_mcp_servers_title),
                    subtitle = stringResource(R.string.assistant_tools_mcp_servers_desc),
                    trailing = {
                        McpPickerButton(
                            assistant = assistant,
                            servers = mcpServerConfigs,
                            mcpManager = org.koin.compose.koinInject(),
                            onUpdateAssistant = onUpdate
                        )
                    }
                )
            }
        }
    }
}

/**
 * 滑条设置卡片（与 AssistantContextManagementSubPage 同款样式）。
 */

/**
 * 本地工具的可折叠分类分组：标题行显示「已开启 x/y」，
 * 默认展开有已启用项的分组；展开状态用 rememberSaveable 保持。
 */
@Composable
private fun CollapsibleLocalToolGroup(
    title: String,
    tools: List<LocalToolOption>,
    enabledTools: List<LocalToolOption>,
    content: @Composable ColumnScope.() -> Unit
) {
    // 旧数据的 CameraCapture 等价于 DeviceControl，计入已开启数量
    val normalizedEnabled = enabledTools.map {
        @Suppress("DEPRECATION")
        if (it is LocalToolOption.CameraCapture) LocalToolOption.DeviceControl else it
    }
    val enabledCount = tools.count { normalizedEnabled.contains(it) }
    var expanded by rememberSaveable(title) { mutableStateOf(enabledCount > 0) }
    CollapsibleSettingsGroup(
        title = title,
        expanded = expanded,
        onToggle = { expanded = !expanded },
        badge = "已开启 $enabledCount/${tools.size}",
        content = content
    )
}

