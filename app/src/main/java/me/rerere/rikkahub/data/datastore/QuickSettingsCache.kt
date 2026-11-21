package me.rerere.rikkahub.data.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Quick settings cache using SharedPreferences for synchronous initial load.
 * This caches key settings values so the app can show the correct UI immediately
 * on startup without waiting for DataStore to load.
 *
 * 2026-11 取消全局当前助手：不再缓存 assistantId（会话身份唯一依据是
 * Conversation.assistantId，冷启动阶段无会话身份可用，按需由主智能体解析）。
 */
class QuickSettingsCache(context: Context) {

    companion object {
        private const val PREFS_NAME = "quick_settings_cache"

        // Cache keys
        private const val KEY_HAS_CACHED_VALUES = "has_cached_values"
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Check if we have cached values available
     */
    val hasCachedValues: Boolean
        get() = prefs.getBoolean(KEY_HAS_CACHED_VALUES, false)

    /**
     * Update the cache with current settings values.
     * Call this whenever settings are updated.
     */
    fun updateCache(settings: Settings) {
        if (settings.init) return // Don't cache dummy settings

        prefs.edit {
            putBoolean(KEY_HAS_CACHED_VALUES, true)
        }
    }

    /**
     * Create a Settings object for the initial state before DataStore loads.
     * Marked as init so updates don't save it.
     */
    fun createCachedSettings(): Settings {
        return Settings(
            init = true, // Still marked as init so updates don't save it
        )
    }
}
