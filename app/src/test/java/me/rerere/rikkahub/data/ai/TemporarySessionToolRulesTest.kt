package me.rerere.rikkahub.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import me.rerere.rikkahub.core.data.model.LocalToolOption
import me.rerere.rikkahub.data.ai.tools.TemporarySessionToolRules

/**
 * 临时会话工具白名单规则单测（2026-11-12 与用户确认的禁用清单；
 * 2026-12-18 增补：文件管理（PythonEngine 整组）与后台任务工具）。
 * 禁用原则：写正式数据（DB/DataStore/文件）或现实副作用（真实邮件/设备动作/通话）的工具
 * 一律不可用；沙箱产物写助手正式目录跨会话残留，故 PythonEngine 整组禁用；
 * 只读工具保留；图片生成/打印/MCP 经用户确认保留。
 */
class TemporarySessionToolRulesTest {

    /** Release 模式主助手强制注入的 coreTools（ChatService.handleMessageComplete 同款清单） */
    private val releaseCoreTools = listOf(
        LocalToolOption.ScheduleManagement,
        LocalToolOption.JavascriptEngine,
        LocalToolOption.DeviceControl,
        LocalToolOption.PythonEngine,
        LocalToolOption.AgentAutomation,
        LocalToolOption.WebPageReader,
        LocalToolOption.PeekUser,
        LocalToolOption.UpdateProfile,
        LocalToolOption.TimeSense,
        LocalToolOption.RadioStation,
    )

    @Test
    fun `release coreTools filtered for temporary session keeps only js and read tools`() {
        val filtered = TemporarySessionToolRules.filterOptions(releaseCoreTools)
        // 保留：JS 纯计算 + 只读
        assertTrue(filtered.contains(LocalToolOption.JavascriptEngine))
        assertTrue(filtered.contains(LocalToolOption.WebPageReader))
        assertTrue(filtered.contains(LocalToolOption.TimeSense))
        // 禁用：写正式数据/现实副作用（含 PythonEngine 整组，2026-12-18）
        assertFalse(filtered.contains(LocalToolOption.ScheduleManagement))
        assertFalse(filtered.contains(LocalToolOption.DeviceControl))
        assertFalse(filtered.contains(LocalToolOption.AgentAutomation))
        assertFalse(filtered.contains(LocalToolOption.PeekUser))
        assertFalse(filtered.contains(LocalToolOption.UpdateProfile))
        assertFalse(filtered.contains(LocalToolOption.RadioStation))
        assertFalse(filtered.contains(LocalToolOption.PythonEngine))
    }

    @Test
    fun `filterOptions removes user named write tools from full option list`() {
        val allOptions = listOf(
            LocalToolOption.CallControl,
            LocalToolOption.AgentAutomation,
            LocalToolOption.ScheduleManagement,
            LocalToolOption.UpdateProfile,
            LocalToolOption.MilestoneManagement,
            LocalToolOption.RadioStation,
            LocalToolOption.PeekUser,
            LocalToolOption.EmailService,
            LocalToolOption.DeviceControl,
            LocalToolOption.JavascriptEngine,
            LocalToolOption.PythonEngine,
            LocalToolOption.WebPageReader,
            LocalToolOption.TimeSense,
            LocalToolOption.ImageGeneration,
            LocalToolOption.PrintContent,
        )
        val filtered = TemporarySessionToolRules.filterOptions(allOptions)
        val expectedKept = setOf(
            LocalToolOption.JavascriptEngine,
            LocalToolOption.WebPageReader,
            LocalToolOption.TimeSense,
            LocalToolOption.ImageGeneration,
            LocalToolOption.PrintContent,
        )
        assertEquals(expectedKept, filtered.toSet())
    }

    @Test
    fun `deprecated CameraCapture is blocked together with DeviceControl`() {
        // CameraCapture 运行时等同 DeviceControl（getTools 同一开关连带注册设备工具组）
        val filtered = TemporarySessionToolRules.filterOptions(
            listOf(@Suppress("DEPRECATION") LocalToolOption.CameraCapture)
        )
        assertTrue(filtered.isEmpty())
        assertTrue("camera_capture 必须在执行层黑名单", "camera_capture" in TemporarySessionToolRules.blockedToolNames)
    }

    @Test
    fun `blockedToolNames covers all tools of blocked options and memory writes`() {
        val expected = setOf(
            "call_control",
            "agent_task_manager",
            // ScheduleManagement：待办与日程规划两个工具同受一个开关注册
            "schedule_manager",
            "schedule_planner",
            "update_profile",
            "milestone_manager",
            "peek_user",
            "qq_email_service",
            "device_control",
            "device_alarm_timer_manager",
            "list_apps",
            "list_app_locks",
            "camera_capture",
            "get_radio_tool_schema",
            "call_radio_tool",
            // Extensions 双固定工具（临时会话禁止写正式 Mini App 数据，详设 10.5）
            "get_extension_tool_schema",
            "call_extension_tool",
            "ext_dev",
            "create_memory",
            "edit_memory",
            "delete_memory",
            // PythonEngine 沙箱组（2026-12-18：整组禁用，沙箱文件写正式目录跨会话残留）
            "eval_python",
            "sandbox_command",
            "list_sandbox_files",
            "import_attachment",
            // 通用后台任务（2026-12-18：background_tasks 正式表）
            "get_background_task",
            "cancel_background_task",
        )
        assertEquals(expected, TemporarySessionToolRules.blockedToolNames)
    }

    @Test
    fun `kept tools are not in blocked tool names`() {
        val keptToolNames = setOf(
            "eval_javascript",
            // 2026-12-18 起 PythonEngine 沙箱组（eval_python / sandbox_command /
            // list_sandbox_files / import_attachment）与后台任务双工具在临时会话禁用，
            // 不再出现在保留清单
            "fetch_url_content",
            "search_web",
            "generate_image",
            "print_content",
            "get_mcp_tool_schema",
            "call_mcp_tool",
            "retrieve_memory",
        )
        keptToolNames.forEach { name ->
            assertFalse("保留工具 $name 不应出现在黑名单", name in TemporarySessionToolRules.blockedToolNames)
        }
    }
}
