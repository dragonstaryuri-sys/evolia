package me.rerere.rikkahub.data.extensions.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.*

/** The app id, operation table, permissions and storage handle are supplied by the host. */
internal class DraftCapabilities(
    private val appId: String,
    private val permissions: Set<String>,
    private val storage: MiniAppStorage,
    private val authorize: () -> Unit,
    private val network: suspend (JsonObject, () -> Unit) -> JsonObject = DraftNetwork::fetch,
) {
    var failure: String? = null
        private set
    var external = false
        private set

    suspend fun invoke(method: String, args: JsonObject): JsonObject {
        authorize()
        val permission = when (method) {
            "__evoliaStorageGet", "__evoliaStorageList" -> ExtensionPermissions.STORAGE_READ
            "__evoliaStorageInsert", "__evoliaStorageUpdate", "__evoliaStorageDelete" -> ExtensionPermissions.STORAGE_WRITE
            "__evoliaRequest" -> ExtensionPermissions.NETWORK_REQUEST
            "__evoliaToast" -> ExtensionPermissions.UI_TOAST
            "__evoliaDialog" -> ExtensionPermissions.UI_DIALOG
            else -> return denied("PERMISSION_DENIED")
        }
        if (permission !in permissions || "app_id" in args) return denied("PERMISSION_DENIED")
        fun string(name: String) = requireNotNull((args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        fun collection() = string("collection")
        fun data() = requireNotNull(args["data"] as? JsonObject)
        return try {
            val value = when (method) {
                "__evoliaStorageGet" -> storage.get(appId, collection(), string("id")) ?: JsonNull
                "__evoliaStorageList" -> {
                    val page = args["page"]?.jsonPrimitive?.int ?: 1
                    val count = args["pageSize"]?.jsonPrimitive?.int ?: 20
                    require(page in 1..1_000_000)
                    val result = storage.list(appId, collection(), page, count)
                    buildJsonObject {
                        put("items", JsonArray(result.items))
                        put("page", result.page)
                        put("pageSize", result.pageSize)
                        put("total", result.total)
                    }
                }
                "__evoliaStorageInsert" -> JsonPrimitive(storage.insert(appId, collection(), data()))
                "__evoliaStorageUpdate" -> JsonPrimitive(storage.update(appId, collection(), string("id"), data()))
                "__evoliaStorageDelete" -> JsonPrimitive(storage.delete(appId, collection(), string("id")))
                "__evoliaRequest" -> {
                    external = true
                    network(args, authorize)
                }
                "__evoliaDialog" -> {
                    // Only validate permission and payload. A user or a matching, scripted page
                    // step provides the actual boolean. No prompt is allowed into the installer.
                    require(args.keys.all { it in setOf("title", "message", "confirmText", "cancelText") })
                    require(string("title").length <= 256 && string("message").length <= 4096)
                    JsonNull
                }
                else -> { string("message"); JsonNull } // do not display untrusted test notifications
            }
            authorize()
            buildJsonObject { put("ok", true); put("value", value) }
        } catch (e: CancellationException) { throw e }
        catch (e: WorkspaceException) { throw e }
        catch (e: MiniAppStorage.StorageException) { denied(e.code) }
        catch (_: IllegalArgumentException) { denied("INVALID_ARGUMENTS") }
        catch (_: Exception) { denied("SDK_CALL_FAILED") }
    }

    private fun denied(code: String): JsonObject {
        failure = code
        return buildJsonObject { put("ok", false); put("code", code) }
    }
}
