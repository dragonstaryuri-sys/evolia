package me.rerere.rikkahub

import kotlinx.serialization.Serializable

@Serializable
sealed interface Screen {
    @Serializable
    data object Home : Screen

    @Serializable
    data class Chat(
        val id: String,
        val text: String? = null,
        val files: List<String> = emptyList(),
        /**
         * 新建会话时显式指定的归属助手（HomePage 卡片 / 搜索 / 分享 / 快捷方式入口传入）。
         * 为 null 且会话已存在时身份来自会话自身；新建会话缺省绑定主智能体。
         * 2026-11 取消全局当前助手：会话身份唯一依据是 Conversation.assistantId。
         */
        val assistantId: String? = null,
    ) : Screen

    /**
     * 临时会话独立页面：固定 assistantId 的短生命周期聊天房间。
     * 会话身份由 ChatService.TemporaryChatSessionRegistry 管理，不写任何正式数据库表，
     * 退出（经确认）即销毁全部临时数据。
     */
    @Serializable
    data class TemporaryChat(val assistantId: String) : Screen

    @Serializable
    data class ShareHandler(val text: String, val streamUri: String? = null) : Screen

    @Serializable
    data object Assistant : Screen

    @Serializable
    data object AssistantSearch : Screen

    @Serializable
    data class AssistantDetail(
        val id: String,
        val startRoute: String? = null,
        val initialMemoryTab: Int? = null,
        val scrollToMemoryId: Int? = null
    ) : Screen

    @Serializable
    data object AssistantImportDoubao : Screen

    @Serializable
    data class AssistantImportMemory(
        val assistantId: String,
        val isMain: Boolean,
        val sessionCount: Int
    ) : Screen

    @Serializable
    data class ChatHistorySearch(val assistantId: String) : Screen

    /** 通话详情页（只读）：播放录音 + 该 callId 的通话转写 + 录音保存/删除。 */
    @Serializable
    data class CallDetail(val callId: String) : Screen

    /** 智能体历史通话列表（4 种排序）。 */
    @Serializable
    data class HistoryCall(val assistantId: String) : Screen

    @Serializable
    data object Menu : Screen

    @Serializable
    data object Setting : Screen

    @Serializable
    data object Backup : Screen

    @Serializable
    data object ImageGen : Screen

    @Serializable
    data class WebView(val url: String = "", val content: String = "", val title: String? = null) : Screen

    @Serializable
    data class MarkdownViewer(val title: String, val content: String = "", val uri: String? = null) : Screen

    @Serializable
    data object SettingDisplay : Screen

    @Serializable
    data object SettingProvider : Screen

    @Serializable
    data class SettingProviderDetail(val providerId: String) : Screen

    @Serializable
    data object SettingModels : Screen

    @Serializable
    data object SettingAbout : Screen

    @Serializable
    data object SettingSearch : Screen

    /** 沙箱文件管理（设置 → 数据设置）。 */
    @Serializable
    data object SettingSandboxFiles : Screen

    /** 沙箱文本文件编辑（md/markdown/txt）。fileId 为 buildStableFileId 生成的稳定 ID。 */
    @Serializable
    data class SandboxFileEditor(val fileId: String) : Screen

    @Serializable
    data object SettingTTS : Screen

    @Serializable
    data object SettingMcp : Screen

    /**
     * MCP 工具描述管理页（高级设置）。
     * serverId 为可选的初始服务过滤条件（从某个服务的工具页签进入时携带）。
     */
    @Serializable
    data class SettingMcpToolDesc(val serverId: String? = null) : Screen

    @Serializable
    data object SettingPermissionCheck : Screen

    @Serializable
    data object SettingRpOptimizations : Screen

    @Serializable
    data object SettingPromptInjections : Screen

    @Serializable
    data class SettingModes(val scrollToModeId: String? = null) : Screen

    @Serializable
    data object SettingLorebooks : Screen

    @Serializable
    data class SettingLorebookDetail(val id: String, val scrollToEntryId: String? = null) : Screen

    @Serializable
    data object Developer : Screen

    @Serializable
    data object SettingUICustomization : Screen

    @Serializable
    data object SettingFonts : Screen

    @Serializable
    data object SettingEmail : Screen

    /** 扩展服务页（搜索服务 / 邮件服务 / 打印机服务聚合入口）。 */
    @Serializable
    data object SettingExtensions : Screen

    /** 打印机服务页（设备管理 / 自动打印 / 测试打印）。 */
    @Serializable
    data object SettingPrinter : Screen

    /** 桌面小组件管理页（纪念日小组件配置 + 浮岛形象管理）。 */
    @Serializable
    data object SettingWidget : Screen

    // ---------- Evolia Extensions（详设第四/十四/十五章） ----------

    /** Mini Apps 管理主页（已安装扩展列表 / 创建 / 导入）。 */
    @Serializable
    data object SettingMiniApps : Screen

    /** 应用中心（发现页）：扩展创建 / 导入 / 权限授权 / 更新 / 导出 / 卸载。 */
    @Serializable
    data object ExtensionWorkshop : Screen

    /** 本地扩展创建工作区（草稿编辑器）。 */
    @Serializable
    data class ExtensionCreator(val draftId: String? = null) : Screen

    /** Mini App 运行页（独立 WebView Runtime）。 */
    @Serializable
    data class MiniApp(val appId: String) : Screen

    /** Mini App 工作区预览页（草稿隔离预览，2026-11-20：数据不落库、权限静态判定）。 */
    @Serializable
    data class MiniAppPreview(val draftId: String) : Screen

    @Serializable
    data object SettingWakeWord : Screen

    @Serializable
    data object SettingUserProfile : Screen

    /** 通知设置页（5 个通知开关 + 提示音和铃声入口）。 */
    @Serializable
    data object SettingNotification : Screen

    /** 来电铃声设置页。 */
    @Serializable
    data object SettingCallRingtone : Screen

    @Serializable
    data object Discover : Screen

    @Serializable
    data class DiaryList(val assistantId: String? = null) : Screen

    @Serializable
    data class DiaryEditor(
        val diaryId: String,
        /**
         * 进入模式：
         * - "text"：直接记录（默认，正常文本编辑）
         * - "scan"：文档扫描模式（新建用户日记时，一进入就启动相册/拍照）
         */
        val entryType: String = "text"
    ) : Screen

    // ✨ 新增：日记详情页
    @Serializable
    data class DiaryDetail(val diaryId: String) : Screen

    // ✨ 新增：日记搜索页
    @Serializable
    data object DiarySearch : Screen

    // ✨ 新增：小时光（朋友圈）
    @Serializable
    data object HourLight : Screen

    @Serializable
    data object Favorites : Screen

    @Serializable
    data class FavoriteDetail(val id: Long) : Screen

    @Serializable
    data object Schedule : Screen

    @Serializable
    data object TokenReport : Screen

    @Serializable
    data object BookShelf : Screen

    // ===== 小机电台（Radio）=====
    @Serializable
    data object RadioHome : Screen

    @Serializable
    data class RadioChannel(val channelId: String) : Screen

    @Serializable
    data class RadioEpisode(val episodeId: String) : Screen

    @Serializable
    data class BookReader(val bookId: Int) : Screen

    @Serializable
    data class AssistantVoice(val assistantId: String) : Screen
}
