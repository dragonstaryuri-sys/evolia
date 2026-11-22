package me.rerere.rikkahub.service.notification

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import me.leolin.shortcutbadger.ShortcutBadger
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.core.data.db.entity.UnreadNodeDetail
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getMainAssistant
import kotlin.uuid.Uuid

/**
 * 未读消息的外部通知与图标角标统一出口。
 *
 * 设计要点：
 * - 唯一数据源是 chat_unread_messages：通知文案、通知内数字、应用图标角标全部由它派生，
 *   与应用内首页角标天然一致；
 * - 主智能体（Assistant.isMain）最多一条通知，正文为最新一条未读消息，点击直达该会话；
 * - 其他智能体合并为一条汇总通知，点击进入首页；
 * - 应用图标角标 = 全部未读总数（ShortcutBadger 跨 OEM 写入，通知上的 setNumber 作为原生兜底）；
 * - 通知是否弹出仍受「AI 消息提醒」与「生成消息后启用通知」两个既有开关控制，
 *   角标只跟随未读总数。
 */
class AiUnreadNotificationManager(
    private val context: Context,
    private val appScope: AppScope,
    private val settingsStore: SettingsStore,
    private val conversationRepository: ConversationRepository,
) {

    companion object {
        private const val TAG = "AiUnreadNotif"
        const val MAIN_NOTIFICATION_ID = 91001
        const val OTHER_NOTIFICATION_ID = 91002

        /** 重复提醒去重窗口（毫秒）。 */
        private const val ALERT_DEDUPE_WINDOW_MS = 800L
    }

    private val notificationManager = NotificationManagerCompat.from(context)

    @Volatile
    private var started = false

    /** App 是否在前台：前台只静默更新通知，不响铃振动。 */
    private var appForeground = false

    /** 进程启动后的首帧只作为静默基线，避免把历史未读当成新消息提醒。 */
    private var initialPassDone = false
    private var lastMainNodeId: String? = null
    private var lastOtherCount = 0

    /**
     * 同一条未读可能同时触发两条路径（未读表 Flow 首帧 + Worker 显式触发），
     * 用短窗口去重，避免同一消息响两次。
     */
    private var lastMainAlertAt = 0L
    private var lastOtherAlertAt = 0L

    fun start() {
        if (started) return
        started = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                appForeground = true
            }

            override fun onStop(owner: LifecycleOwner) {
                appForeground = false
            }
        })
        appScope.launch {
            combine(
                conversationRepository.observeUnreadNodeDetails(),
                settingsStore.settingsFlow
            ) { rows, settings -> rows to settings }
                .distinctUntilChanged()
                .collect { (rows, settings) -> apply(rows, settings) }
        }
    }

    /**
     * 后台 Worker 落库后主动触发一次刷新。
     * 进程刚被 Worker 拉起时 Flow 首帧会被当作静默基线，需要显式补一次声音提醒。
     */
    fun onExternalUnread(conversationId: Uuid) {
        appScope.launch {
            val rows = runCatching { conversationRepository.getUnreadNodeDetails() }
                .onFailure { Log.w(TAG, "load unread details failed", it) }
                .getOrNull() ?: return@launch
            apply(
                rows = rows,
                settings = settingsStore.settingsFlow.value,
                alertConversationId = conversationId.toString()
            )
        }
    }

    private suspend fun apply(
        rows: List<UnreadNodeDetail>,
        settings: Settings,
        alertConversationId: String? = null
    ) {
        val summary = UnreadNotificationRules.summarize(rows, settings.getMainAssistant()?.id)
        updateBadge(summary.total)

        val notificationsEnabled = settings.notificationAiReplyEnabled &&
            settings.displaySetting.enableNotificationOnMessageGeneration
        if (!notificationsEnabled) {
            notificationManager.cancel(MAIN_NOTIFICATION_ID)
            notificationManager.cancel(OTHER_NOTIFICATION_ID)
            lastMainNodeId = null
            lastOtherCount = 0
            initialPassDone = true
            return
        }

        val alertIsMain = alertConversationId != null &&
            summary.mainRows.any { it.conversationId == alertConversationId }
        val alertIsOther = alertConversationId != null && !alertIsMain

        val mainAssistant = settings.getMainAssistant()
        val latestMain = summary.mainRows.firstOrNull()
        if (mainAssistant == null || latestMain == null) {
            notificationManager.cancel(MAIN_NOTIFICATION_ID)
            lastMainNodeId = null
        } else {
            val content = resolveContent(latestMain)
                ?: context.getString(R.string.notification_unread_new_message)
            val shouldAlert = !appForeground && (
                alertIsMain ||
                    (initialPassDone && latestMain.nodeId != lastMainNodeId)
                ) && allowAlert(lastMainAlertAt)
            if (shouldAlert) lastMainAlertAt = System.currentTimeMillis()
            post(
                id = MAIN_NOTIFICATION_ID,
                title = mainAssistant.name,
                text = content,
                subText = context.getString(
                    R.string.notification_unread_count_format,
                    summary.mainRows.size
                ),
                number = summary.mainRows.size,
                conversationId = latestMain.conversationId,
                shouldAlert = shouldAlert
            )
            lastMainNodeId = latestMain.nodeId
        }

        if (summary.otherCount <= 0) {
            notificationManager.cancel(OTHER_NOTIFICATION_ID)
        } else {
            val shouldAlert = !appForeground && (
                alertIsOther ||
                    (initialPassDone && summary.otherCount > lastOtherCount)
                ) && allowAlert(lastOtherAlertAt)
            if (shouldAlert) lastOtherAlertAt = System.currentTimeMillis()
            post(
                id = OTHER_NOTIFICATION_ID,
                title = context.getString(R.string.notification_unread_others_title),
                text = context.getString(
                    R.string.notification_unread_count_format,
                    summary.otherCount
                ),
                subText = null,
                number = summary.otherCount,
                conversationId = null,
                shouldAlert = shouldAlert
            )
        }
        lastOtherCount = summary.otherCount
        initialPassDone = true
    }

    private suspend fun resolveContent(row: UnreadNodeDetail): String? {
        val conversationId = runCatching { Uuid.parse(row.conversationId) }.getOrNull() ?: return null
        val conversation = conversationRepository.getConversationById(conversationId) ?: return null
        val node = conversation.messageNodes.firstOrNull { it.id.toString() == row.nodeId } ?: return null
        return node.currentMessage.toPreviewText().take(120).ifBlank { null }
    }

    private fun post(
        id: Int,
        title: String,
        text: String,
        subText: String?,
        number: Int,
        conversationId: String?,
        shouldAlert: Boolean
    ) {
        if (!hasPostPermission()) return

        val intent = Intent(context, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            conversationId?.let { putExtra("conversationId", it) }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            id,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, NotificationSoundManager.AI_MESSAGES_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(subText)
            .setNumber(number)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!shouldAlert)
        if (!shouldAlert) {
            builder.setSilent(true)
        }
        runCatching { notificationManager.notify(id, builder.build()) }
            .onFailure { Log.w(TAG, "post notification failed: id=$id", it) }
    }

    private fun allowAlert(lastAlertAt: Long): Boolean =
        System.currentTimeMillis() - lastAlertAt > ALERT_DEDUPE_WINDOW_MS

    private fun updateBadge(total: Int) {
        val count = UnreadNotificationRules.badgeCount(total)
        runCatching {
            if (count > 0) {
                ShortcutBadger.applyCount(context, count)
            } else {
                ShortcutBadger.removeCount(context)
            }
        }.onFailure { Log.w(TAG, "update badge failed: count=$count", it) }
    }

    private fun hasPostPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }
}
