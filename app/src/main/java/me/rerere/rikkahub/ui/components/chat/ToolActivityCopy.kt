package me.rerere.rikkahub.ui.components.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import me.rerere.ai.activity.ActivityEvent
import me.rerere.ai.activity.AgentActivityType
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import me.rerere.rikkahub.data.extensions.development.ExtensionDevTools

/**
 * Agent 活动文案单一来源（UI 层）。
 *
 * 规范（AGENTS.md §1.11）：
 * - 文案一律通过 stringResource 出多语言，禁止在数据层 / UI 层硬编码展示文案；
 * - 数据层只上报结构化信息（toolName / param / detail），可爱文案由本文件按类型解析；
 * - 新增工具无需新增活动状态：未命中逐工具映射时自动落入通用兜底句式。
 *
 * 三套文案各司其职：
 * - [activityPhaseLabel]：非工具阶段的进行中文案（上下文 / 等待模型等）；
 * - [activityToolRunningLabel]：工具执行中的「脑内独白」文案；
 * - [toolActionLabel]：中性记录标签，用于推导态 ToolUse 胶囊与时间线工具行。
 */

/**
 * Categorize a tool name into activity type.
 * get_mcp_tool_schema / call_mcp_tool 是 MCP 按需加载的两个固定工具。
 */
internal fun categorizeToolName(toolName: String): ActivityType = when (toolName) {
    "search_web", "scrape_web" -> ActivityType.SEARCH
    "eval_python", "pip_install", "write_sandbox_file",
    "read_sandbox_file", "list_sandbox_files", "delete_sandbox_file",
    "sandbox_command" -> ActivityType.PYTHON
    "get_mcp_tool_schema", "call_mcp_tool" -> ActivityType.MCP
    else -> if (toolName.startsWith("mcp_")) ActivityType.MCP else ActivityType.TOOL_OTHER
}

/**
 * 工具名 → 图标（实时胶囊与时间线共用，覆盖面比 [categorizeToolName] 更细）。
 */
internal fun toolActivityIcon(toolName: String): ImageVector = when (toolName) {
    "search_web", "scrape_web", "fetch_url_content" -> Icons.Rounded.Public
    "eval_python", "eval_javascript", "pip_install" -> Icons.Rounded.Terminal
    "write_sandbox_file", "read_sandbox_file",
    "list_sandbox_files", "delete_sandbox_file", "sandbox_command" -> Icons.Rounded.Folder
    "import_attachment" -> Icons.Rounded.AttachFile
    "generate_image" -> Icons.Rounded.Image
    "create_memory", "edit_memory", "delete_memory" -> Icons.Rounded.Bookmark
    "schedule_manager", "schedule_planner" -> Icons.Rounded.Event
    "device_control" -> Icons.Rounded.Smartphone
    "device_alarm_timer_manager" -> Icons.Rounded.Alarm
    "camera_capture" -> Icons.Rounded.PhotoCamera
    "qq_email_service" -> Icons.Rounded.Email
    "agent_task_manager" -> Icons.Rounded.Schedule
    "update_profile" -> Icons.Rounded.Person
    "milestone_manager" -> Icons.Rounded.Flag
    "peek_user" -> Icons.Rounded.Visibility
    "get_mcp_tool_schema", "call_mcp_tool" -> Icons.Rounded.Memory
    "get_radio_tool_schema", "call_radio_tool" -> Icons.Rounded.Radio
    "get_extension_tool_schema", "call_extension_tool", ExtensionDevTools.NAME -> Icons.Rounded.Widgets
    "get_background_task", "cancel_background_task" -> Icons.Rounded.Sync
    "print_content" -> Icons.Rounded.Print
    else -> if (toolName.startsWith("mcp_")) Icons.Rounded.Memory else Icons.Rounded.Build
}

/**
 * 非工具阶段的进行中文案；null 表示该类型无专属文案（由调用方兜底 event.title）。
 */
@Composable
internal fun activityPhaseLabel(type: AgentActivityType): String? = when (type) {
    AgentActivityType.CONTEXT_BUILDING -> stringResource(R.string.chat_activity_phase_ctx_building)
    AgentActivityType.CONTEXT_COMPACTING -> stringResource(R.string.chat_activity_phase_compacting)
    AgentActivityType.WAITING_MODEL -> stringResource(R.string.chat_activity_phase_waiting)
    AgentActivityType.REPLYING -> stringResource(R.string.chat_activity_replying)
    else -> null
}

/**
 * 工具执行中的「脑内独白」文案。
 *
 * @param toolName 工具名（模型侧标识符）
 * @param param 操作对象（如 MCP / 扩展的内层工具名，来自 args 提取），命中参数化句式时使用
 */
@Composable
internal fun activityToolRunningLabel(toolName: String, param: String? = null): String {
    return when (toolName) {
        ExtensionDevTools.NAME -> stringResource(
            when (param) {
                DevOperationCatalog.HELP -> R.string.chat_activity_tool_extension_dev_help
                DevOperationCatalog.DISCOVER -> R.string.chat_activity_tool_extension_dev_discover
                DevOperationCatalog.OPEN -> R.string.chat_activity_tool_extension_dev_open
                DevOperationCatalog.READ -> R.string.chat_activity_tool_extension_dev_read
                DevOperationCatalog.WRITE -> R.string.chat_activity_tool_extension_dev_write
                DevOperationCatalog.STATUS -> R.string.chat_activity_tool_extension_dev_status
                DevOperationCatalog.LIST -> R.string.chat_activity_tool_extension_dev_list
                DevOperationCatalog.SEARCH -> R.string.chat_activity_tool_extension_dev_search
                DevOperationCatalog.PATCH -> R.string.chat_activity_tool_extension_dev_patch
                DevOperationCatalog.ASSET -> R.string.chat_activity_tool_extension_dev_asset
                DevOperationCatalog.COPY -> R.string.chat_activity_tool_extension_dev_copy
                DevOperationCatalog.MOVE -> R.string.chat_activity_tool_extension_dev_move
                DevOperationCatalog.DELETE -> R.string.chat_activity_tool_extension_dev_delete
                DevOperationCatalog.CHECK -> R.string.chat_activity_tool_extension_dev_check
                DevOperationCatalog.TEST -> R.string.chat_activity_tool_extension_dev_test
                DevOperationCatalog.REPORT -> R.string.chat_activity_tool_extension_dev_report
                DevOperationCatalog.PREVIEW -> R.string.chat_activity_tool_extension_dev_preview
                DevOperationCatalog.INSTALL -> R.string.chat_activity_tool_extension_dev_install
                DevOperationCatalog.EXPORT -> R.string.chat_activity_tool_extension_dev_export
                else -> R.string.chat_activity_tool_extension_dev
            }
        )
        // 网关类工具：有内层工具名时显示「调用「xx」…」，取不到时退回各自的通用句，
        // 避免把 call_mcp_tool 这类原始标识符直接暴露给用户
        "call_mcp_tool", "call_extension_tool" -> {
            val subject = param?.takeIf { it.isNotBlank() }
            when {
                subject != null -> stringResource(R.string.chat_activity_tool_call_named, subject)
                toolName == "call_extension_tool" -> stringResource(R.string.chat_activity_tool_call_extension)
                else -> stringResource(R.string.chat_activity_tool_call_mcp)
            }
        }
        "search_web" -> stringResource(R.string.chat_activity_tool_search_web)
        "fetch_url_content", "scrape_web" -> stringResource(R.string.chat_activity_tool_fetch_url)
        "eval_python" -> stringResource(R.string.chat_activity_tool_eval_python)
        "eval_javascript" -> stringResource(R.string.chat_activity_tool_eval_javascript)
        "pip_install" -> stringResource(R.string.chat_activity_tool_pip_install)
        "write_sandbox_file" -> stringResource(R.string.chat_activity_tool_write_file)
        "read_sandbox_file" -> stringResource(R.string.chat_activity_tool_read_file)
        "list_sandbox_files" -> stringResource(R.string.chat_activity_tool_list_files)
        "delete_sandbox_file" -> stringResource(R.string.chat_activity_tool_delete_file)
        // 统一沙盒命令：param 为子命令名（ls/find/rg/...），命中时用参数化句式区分
        "sandbox_command" -> {
            val subject = param?.takeIf { it.isNotBlank() }
            when (subject) {
                "ls" -> stringResource(R.string.chat_activity_tool_sandbox_ls)
                "tree" -> stringResource(R.string.chat_activity_tool_sandbox_tree)
                "find" -> stringResource(R.string.chat_activity_tool_sandbox_find)
                "rg" -> stringResource(R.string.chat_activity_tool_sandbox_rg)
                "cat" -> stringResource(R.string.chat_activity_tool_sandbox_cat)
                "mkdir" -> stringResource(R.string.chat_activity_tool_sandbox_mkdir)
                "mv" -> stringResource(R.string.chat_activity_tool_sandbox_mv)
                "cp" -> stringResource(R.string.chat_activity_tool_sandbox_cp)
                "rm" -> stringResource(R.string.chat_activity_tool_sandbox_rm)
                "stat" -> stringResource(R.string.chat_activity_tool_sandbox_stat)
                "write" -> stringResource(R.string.chat_activity_tool_sandbox_write)
                "append" -> stringResource(R.string.chat_activity_tool_sandbox_append)
                "replace" -> stringResource(R.string.chat_activity_tool_sandbox_replace)
                "convert" -> stringResource(R.string.chat_activity_tool_sandbox_convert)
                "batch" -> stringResource(R.string.chat_activity_tool_sandbox_batch)
                else -> if (subject != null) {
                    stringResource(R.string.chat_activity_tool_sandbox_command_named, subject)
                } else {
                    stringResource(R.string.chat_activity_tool_sandbox_command)
                }
            }
        }
        "import_attachment" -> stringResource(R.string.chat_activity_tool_import_attachment)
        "generate_image" -> stringResource(R.string.chat_activity_tool_generate_image)
        "create_memory" -> stringResource(R.string.chat_activity_tool_create_memory)
        "edit_memory" -> stringResource(R.string.chat_activity_tool_edit_memory)
        "delete_memory" -> stringResource(R.string.chat_activity_tool_delete_memory)
        "print_content" -> stringResource(R.string.chat_activity_tool_print_content)
        "schedule_manager" -> stringResource(R.string.chat_activity_tool_schedule_manager)
        "schedule_planner" -> stringResource(R.string.chat_activity_tool_schedule_planner)
        "device_control" -> stringResource(R.string.chat_activity_tool_device_control)
        "device_alarm_timer_manager" -> stringResource(R.string.chat_activity_tool_alarm_timer)
        "camera_capture" -> stringResource(R.string.chat_activity_tool_camera_capture)
        "qq_email_service" -> stringResource(R.string.chat_activity_tool_email)
        "agent_task_manager" -> stringResource(R.string.chat_activity_tool_agent_task)
        "update_profile" -> stringResource(R.string.chat_activity_tool_update_profile)
        "milestone_manager" -> stringResource(R.string.chat_activity_tool_milestone)
        "peek_user" -> stringResource(R.string.chat_activity_tool_peek_user)
        "get_mcp_tool_schema" -> stringResource(R.string.chat_activity_tool_mcp_schema)
        "get_radio_tool_schema", "call_radio_tool" -> stringResource(R.string.chat_activity_tool_radio)
        "get_extension_tool_schema" -> stringResource(R.string.chat_activity_tool_extension_schema)
        "get_background_task" -> stringResource(R.string.chat_activity_tool_get_background_task)
        "cancel_background_task" -> stringResource(R.string.chat_activity_tool_cancel_background_task)
        else -> stringResource(R.string.chat_activity_tool_generic, toolName)
    }
}

/**
 * 中性记录标签：用于推导态 ToolUse 胶囊与时间线工具行（已完成动作的记录语境）。
 * 兜底复用消息内工具卡片的 generic 文案。
 *
 * @param param 网关类工具（call_mcp_tool / call_extension_tool）的内层工具名；
 *              有值时显示「调用「xx」」，否则退回该网关的中性标签
 */
@Composable
internal fun toolActionLabel(toolName: String, param: String? = null): String {
    // 网关类工具每轮调用的内层工具都不同，带上名字才能区分时间线里的多行
    if (toolName == "call_mcp_tool" || toolName == "call_extension_tool") {
        val subject = param?.takeIf { it.isNotBlank() }
        if (subject != null) return stringResource(R.string.chat_tool_label_call_named, subject)
    }
    return when (toolName) {
    ExtensionDevTools.NAME -> stringResource(
        when (param) {
            DevOperationCatalog.HELP -> R.string.chat_tool_label_extension_dev_help
            DevOperationCatalog.DISCOVER -> R.string.chat_tool_label_extension_dev_discover
            DevOperationCatalog.OPEN -> R.string.chat_tool_label_extension_dev_open
            DevOperationCatalog.READ -> R.string.chat_tool_label_extension_dev_read
            DevOperationCatalog.WRITE -> R.string.chat_tool_label_extension_dev_write
            DevOperationCatalog.STATUS -> R.string.chat_tool_label_extension_dev_status
            DevOperationCatalog.LIST -> R.string.chat_tool_label_extension_dev_list
            DevOperationCatalog.SEARCH -> R.string.chat_tool_label_extension_dev_search
            DevOperationCatalog.PATCH -> R.string.chat_tool_label_extension_dev_patch
            DevOperationCatalog.ASSET -> R.string.chat_tool_label_extension_dev_asset
            DevOperationCatalog.COPY -> R.string.chat_tool_label_extension_dev_copy
            DevOperationCatalog.MOVE -> R.string.chat_tool_label_extension_dev_move
            DevOperationCatalog.DELETE -> R.string.chat_tool_label_extension_dev_delete
            DevOperationCatalog.CHECK -> R.string.chat_tool_label_extension_dev_check
            DevOperationCatalog.TEST -> R.string.chat_tool_label_extension_dev_test
            DevOperationCatalog.REPORT -> R.string.chat_tool_label_extension_dev_report
            DevOperationCatalog.PREVIEW -> R.string.chat_tool_label_extension_dev_preview
            DevOperationCatalog.INSTALL -> R.string.chat_tool_label_extension_dev_install
            DevOperationCatalog.EXPORT -> R.string.chat_tool_label_extension_dev_export
            else -> R.string.chat_tool_label_extension_dev
        }
    )
    "search_web" -> stringResource(R.string.chat_tool_label_search_web)
    "fetch_url_content", "scrape_web" -> stringResource(R.string.chat_tool_label_fetch_url)
    "eval_python" -> stringResource(R.string.chat_tool_label_eval_python)
    "eval_javascript" -> stringResource(R.string.chat_tool_label_eval_javascript)
    "pip_install" -> stringResource(R.string.chat_tool_label_pip_install)
    "write_sandbox_file" -> stringResource(R.string.chat_tool_label_write_file)
    "read_sandbox_file" -> stringResource(R.string.chat_tool_label_read_file)
    "list_sandbox_files" -> stringResource(R.string.chat_tool_label_list_files)
    "delete_sandbox_file" -> stringResource(R.string.chat_tool_label_delete_file)
    "sandbox_command" -> {
        val subject = param?.takeIf { it.isNotBlank() }
        when (subject) {
            "ls" -> stringResource(R.string.chat_tool_label_sandbox_ls)
            "tree" -> stringResource(R.string.chat_tool_label_sandbox_tree)
            "find" -> stringResource(R.string.chat_tool_label_sandbox_find)
            "rg" -> stringResource(R.string.chat_tool_label_sandbox_rg)
            "cat" -> stringResource(R.string.chat_tool_label_sandbox_cat)
            "mkdir" -> stringResource(R.string.chat_tool_label_sandbox_mkdir)
            "mv" -> stringResource(R.string.chat_tool_label_sandbox_mv)
            "cp" -> stringResource(R.string.chat_tool_label_sandbox_cp)
            "rm" -> stringResource(R.string.chat_tool_label_sandbox_rm)
            "stat" -> stringResource(R.string.chat_tool_label_sandbox_stat)
            "write" -> stringResource(R.string.chat_tool_label_sandbox_write)
            "append" -> stringResource(R.string.chat_tool_label_sandbox_append)
            "replace" -> stringResource(R.string.chat_tool_label_sandbox_replace)
            "convert" -> stringResource(R.string.chat_tool_label_sandbox_convert)
            "batch" -> stringResource(R.string.chat_tool_label_sandbox_batch)
            else -> if (subject != null) {
                stringResource(R.string.chat_tool_label_sandbox_command_named, subject)
            } else {
                stringResource(R.string.chat_tool_label_sandbox_command)
            }
        }
    }
    "import_attachment" -> stringResource(R.string.chat_tool_label_import_attachment)
    "generate_image" -> stringResource(R.string.chat_tool_label_generate_image)
    "create_memory" -> stringResource(R.string.chat_tool_label_create_memory)
    "edit_memory" -> stringResource(R.string.chat_tool_label_edit_memory)
    "delete_memory" -> stringResource(R.string.chat_tool_label_delete_memory)
    "print_content" -> stringResource(R.string.chat_tool_label_print_content)
    "schedule_manager" -> stringResource(R.string.chat_tool_label_schedule_manager)
    "schedule_planner" -> stringResource(R.string.chat_tool_label_schedule_planner)
    "device_control" -> stringResource(R.string.chat_tool_label_device_control)
    "device_alarm_timer_manager" -> stringResource(R.string.chat_tool_label_alarm_timer)
    "camera_capture" -> stringResource(R.string.chat_tool_label_camera_capture)
    "qq_email_service" -> stringResource(R.string.chat_tool_label_email)
    "agent_task_manager" -> stringResource(R.string.chat_tool_label_agent_task)
    "update_profile" -> stringResource(R.string.chat_tool_label_update_profile)
    "milestone_manager" -> stringResource(R.string.chat_tool_label_milestone)
    "peek_user" -> stringResource(R.string.chat_tool_label_peek_user)
    "get_mcp_tool_schema" -> stringResource(R.string.chat_tool_label_mcp_schema)
    "call_mcp_tool" -> stringResource(R.string.chat_tool_label_call_mcp)
    "get_radio_tool_schema", "call_radio_tool" -> stringResource(R.string.chat_tool_label_radio)
    "get_extension_tool_schema", "call_extension_tool" -> stringResource(R.string.chat_tool_label_extension)
    "get_background_task" -> stringResource(R.string.chat_tool_label_get_background_task)
    "cancel_background_task" -> stringResource(R.string.chat_tool_label_cancel_background_task)
    else -> stringResource(R.string.chat_message_tool_call_generic, toolName)
    }
}

/**
 * 运行中实时活动的展示标题：把数据层的结构化事件解析成本地化文案。
 *
 * - TOOL_EXECUTING → 逐工具「脑内独白」句式；
 * - PROVIDER_PROGRESS → 模型自报进度文本原样（不映射）；
 * - 终态（COMPLETED/FAILED/CANCELLED）→ 事件 title 原样；
 * - 其余阶段 → 阶段文案，无专属文案时兜底 event.title。
 */
@Composable
internal fun liveActivityTitle(event: ActivityEvent): String = when (event.activityType) {
    AgentActivityType.TOOL_EXECUTING -> {
        val name = event.toolName?.takeIf { it.isNotBlank() }
        if (name != null) {
            activityToolRunningLabel(name, event.param)
        } else {
            event.title
        }
    }
    AgentActivityType.PROVIDER_PROGRESS -> event.title
    AgentActivityType.COMPLETED, AgentActivityType.FAILED, AgentActivityType.CANCELLED -> event.title
    else -> activityPhaseLabel(event.activityType) ?: event.title
}
