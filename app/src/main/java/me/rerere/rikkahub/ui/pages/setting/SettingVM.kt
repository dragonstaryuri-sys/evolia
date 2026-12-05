package me.rerere.rikkahub.ui.pages.setting

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.core.data.db.entity.ProfileHistoryEntity
import me.rerere.rikkahub.core.data.model.Lorebook
import me.rerere.rikkahub.core.data.repository.CallRecordRepository
import me.rerere.rikkahub.core.data.repository.ProfileHistoryRepository
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.UserProfile
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.service.voice.CallRecorder
import me.rerere.rikkahub.utils.IconStorageManager
import me.rerere.rikkahub.common.deleteAllChatFiles
import okhttp3.OkHttpClient

class SettingVM(
    private val settingsStore: SettingsStore,
    private val mcpManager: McpManager,
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val profileHistoryRepository: ProfileHistoryRepository,
    private val callRecordRepository: CallRecordRepository
) :
    ViewModel() {
    val settings: StateFlow<Settings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Lazily, Settings(init = true, providers = emptyList()))

    /**
     * 用户档案的历史版本流（按时间倒序）。一次 update_profile 调用算一个版本，
     * 仅保留最近 3 个版本（清理逻辑在仓库层 saveSnapshotBeforeUpdate 时触发）。
     */
    val userProfileHistory: StateFlow<List<ProfileHistoryEntity>> =
        profileHistoryRepository
            .getHistoryFlow(
                targetType = ProfileHistoryEntity.TARGET_USER,
                targetId = ProfileHistoryEntity.TARGET_USER
            )
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    fun updateSettings(newSettings: Settings) {
        viewModelScope.launch {
            val oldSettings = settings.value

            // 手动编辑用户档案：覆盖前把被改字段的旧值写入历史版本，
            // 与 AI update_profile 工具行为一致（fieldKey 保持相同，UI 按字段渲染）
            val profileChanges = ProfileHistoryRepository.diffFields(
                oldValues = oldSettings.userProfile.toHistoryFieldMap(),
                newValues = newSettings.userProfile.toHistoryFieldMap()
            )
            if (profileChanges.isNotEmpty()) {
                launch(Dispatchers.IO) {
                    runCatching {
                        profileHistoryRepository.saveSnapshotBeforeUpdate(
                            targetType = ProfileHistoryEntity.TARGET_USER,
                            targetId = ProfileHistoryEntity.TARGET_USER,
                            changes = profileChanges,
                            batchId = System.currentTimeMillis()
                        )
                    }.onFailure { Log.w("SettingVM", "saveUserProfileHistory failed", it) }
                }
            }

            settingsStore.update(newSettings)

            // Check if providers were removed and trigger icon cleanup
            val oldProviderIds = oldSettings.providers.map { it.id }.toSet()
            val newProviderIds = newSettings.providers.map { it.id }.toSet()

            if (oldProviderIds != newProviderIds) {
                // Providers changed, schedule cleanup in background
                launch(Dispatchers.IO) {
                    cleanupUnusedIcons(newSettings)
                }
            }
        }
    }

    /**
     * 世界书列表的原子增量修改：在 SettingsStore 写锁内基于最新快照执行，
     * 避免删除/撤销时使用陈旧快照，导致条目重复或误删同 id 条目。
     */
    fun updateLorebooks(transform: (List<Lorebook>) -> List<Lorebook>) {
        viewModelScope.launch {
            settingsStore.update { current ->
                val newLorebooks = transform(current.lorebooks)
                if (newLorebooks == current.lorebooks) current
                else current.copy(lorebooks = newLorebooks)
            }
        }
    }

    /**
     * 清理缓存：聊天上传的文件，以及未永久保存的通话录音。
     *
     * Agent 生图（files/images/）与 Python 沙箱文件不在此范围——
     * 两者均为用户可见的 Agent 产物，由「Agent 文件」页交由用户自主删除。
     *
     * 通话录音只删音频文件并清空 audio 字段，通话记录与转写完整保留；
     * 已永久保存（导出到公共目录）的录音不受影响。
     */
    fun clearCache(onComplete: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            // Agent 生图（files/images/）不再纳入缓存清理：已由「Agent 文件」页交由用户自主管理
            context.deleteAllChatFiles()

            // 清空 Coil 内存/磁盘缓存，避免文件已删但旧图片字节仍被复用（导致预览图与大图错位）
            runCatching {
                val imageLoader = coil3.SingletonImageLoader.get(context)
                imageLoader.memoryCache?.clear()
                imageLoader.diskCache?.clear()
            }

            val removedAudioPaths = runCatching {
                callRecordRepository.clearTransientAudio()
            }.onFailure {
                Log.w("SettingVM", "clearTransientAudio failed", it)
            }.getOrDefault(emptyList())
            removedAudioPaths.forEach { stored ->
                CallRecorder.resolveAudioFile(context, stored)?.let { file ->
                    if (file.exists()) {
                        runCatching { file.delete() }
                    }
                }
            }

            onComplete()
        }
    }

    /**
     * Clean up icons that are no longer used by any model/provider.
     */
    private fun cleanupUnusedIcons(settings: Settings) {
        val iconManager = IconStorageManager.getInstance(context, okHttpClient)

        // Collect all icon keys that are still in use
        val usedKeys = mutableSetOf<String>()

        for (provider in settings.providers) {
            // Add provider icon key (for both light and dark mode)
            val providerSlug = provider.name.lowercase().replace(" ", "-").replace("_", "-")
            usedKeys.add(IconStorageManager.generateIconKey(providerSlug, null, true))
            usedKeys.add(IconStorageManager.generateIconKey(providerSlug, null, false))

            // Add model icon keys
            for (model in provider.models) {
                val modelName = model.displayName.ifBlank { model.modelId }
                usedKeys.add(IconStorageManager.generateIconKey(model.providerSlug, modelName, true))
                usedKeys.add(IconStorageManager.generateIconKey(model.providerSlug, modelName, false))

                // Also add URL-based keys if model has iconUrl
                if (!model.iconUrl.isNullOrBlank()) {
                    usedKeys.add("url_${model.iconUrl.hashCode()}_dark")
                    usedKeys.add("url_${model.iconUrl.hashCode()}_light")
                }
            }
        }

        iconManager.cleanupUnusedIcons(usedKeys)
    }
}

/**
 * 用户档案 -> 历史版本 fieldKey 映射。
 * fieldKey 必须与 LocalTools.update_profile 工具使用的键保持一致，
 * 否则手动保存产生的历史无法渲染到 UI 对应字段下方。
 */
fun UserProfile.toHistoryFieldMap(): Map<String, String> = mapOf(
    "birthday" to birthday,
    "appearance" to appearance,
    "occupation" to occupation,
    "preferences" to preferences,
    "diet" to diet,
    "health" to health,
    "taboos" to taboos,
    "interaction_preferences" to interactionPreferences,
    "important_relationships" to importantRelationships
)
