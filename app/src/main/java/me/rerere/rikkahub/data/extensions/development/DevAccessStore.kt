package me.rerere.rikkahub.data.extensions.development

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import me.rerere.rikkahub.data.ai.tools.python.PythonWorkerClient
import java.io.IOException
import kotlin.uuid.Uuid

/** One instance per SettingsStore. No assistant exports, settings backups or developer-mode override. */
class DevAccessStore internal constructor(store: DataStore<Preferences>?) : LocalAssistantAccess(store, durableEpoch = true) {
    companion object {
        private const val FILE = "extension_development.preferences_pb"

        fun forApp(context: Context): DevAccessStore {
            // Release 同样注册扩展开发入口（2026-12-26 仓库决定）：保留 Python 服务可用性检查，
            // 检查不过仍返回空 store（runtimeReady=false），下游设置入口/工具/按钮全部不出现。
            val verified = runCatching { PythonWorkerClient(context).available() }.getOrDefault(false)
            if (!verified) return DevAccessStore(null)
            return DevAccessStore(PreferenceDataStoreFactory.create { File(context.noBackupFilesDir, FILE) })
        }
    }
}

/** Each permission has its own local file, observable state and revocation epoch. */
open class LocalAssistantAccess internal constructor(
    private val store: DataStore<Preferences>?,
    private val durableEpoch: Boolean = false,
) {
    companion object {
        private val OWNER = stringPreferencesKey("authorized_main_id")
        private val EPOCH = longPreferencesKey("authorization_epoch")
        internal fun pythonNetwork(context: Context) = LocalAssistantAccess(
            PreferenceDataStoreFactory.create { File(context.noBackupFilesDir, "python_network.preferences_pb") }
        )
    }

    val runtimeReady get() = store != null
    private val lock = Mutex()
    private val state = MutableStateFlow(DevGrant())
    val grant = state.asStateFlow()

    /** Called before publishing an actual settings snapshot, never from the startup cache. */
    suspend fun bindMain(mainId: Uuid?) {
        val storage = store ?: return
        lock.withLock {
            val old = state.value
            if (old.epoch != 0L && old.mainId == mainId) return
            val revoked = DevGrant(mainId, epoch = old.epoch + 1)
            state.value = revoked
            try {
                val saved = storage.edit { prefs ->
                    // Only a matching first snapshot restores a grant. Extension test proofs
                    // survive a process restart, but must not survive a revoke/re-enable cycle.
                    val restoring = old.epoch == 0L && mainId != null && prefs[OWNER] == mainId.toString()
                    if (!restoring) prefs.remove(OWNER)
                    if (durableEpoch) {
                        val previous = prefs[EPOCH] ?: 0L
                        prefs[EPOCH] = if (restoring && previous > 0) previous
                            else maxOf(old.epoch, previous) + 1
                    }
                }
                state.value = revoked.copy(
                    enabled = mainId != null && saved[OWNER] == mainId.toString(),
                    epoch = if (durableEpoch) checkNotNull(saved[EPOCH]) else revoked.epoch,
                )
            } catch (_: IOException) {
                state.value = revoked.copy(storageError = true)
            }
        }
    }

    /** Reject stale UI callbacks. Revoke before disk I/O and grant only after a successful edit. */
    suspend fun setEnabled(assistantId: Uuid, expectedEpoch: Long, enabled: Boolean) {
        val storage = store ?: return
        lock.withLock {
            val old = state.value
            if (old.mainId != assistantId || old.epoch != expectedEpoch) return
            if (old.enabled == enabled && !old.storageError) return
            val revoked = DevGrant(assistantId, epoch = old.epoch + 1)
            state.value = revoked
            withContext(NonCancellable) {
                try {
                    val saved = storage.edit { prefs ->
                        if (enabled) prefs[OWNER] = assistantId.toString() else prefs.remove(OWNER)
                        if (durableEpoch) prefs[EPOCH] = maxOf(old.epoch, prefs[EPOCH] ?: 0L) + 1
                    }
                    state.value = revoked.copy(
                        enabled = enabled,
                        epoch = if (durableEpoch) checkNotNull(saved[EPOCH]) else revoked.epoch,
                    )
                } catch (_: IOException) {
                    state.value = revoked.copy(storageError = true)
                }
            }
        }
    }
}
