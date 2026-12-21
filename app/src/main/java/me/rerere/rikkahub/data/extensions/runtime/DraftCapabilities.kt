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
    var failedMethod: String? = null
        private set
    var failure: String? = null
        private set
    var external = false
        private set

    suspend fun invoke(method: String, args: JsonObject): JsonObject {
        authorize()
        val operation = ExtensionStorageCall.entries.find { it.bridge == method }
        fun denied(code: String): JsonObject {
            failedMethod = operation?.let { "storage." + it.action } ?: when (method) {
                "__evoliaRequest" -> "network.request"
                "__evoliaToast" -> "ui.toast"
                "__evoliaDialog" -> "ui.dialog"
                else -> null
            }
            failure = code
            return buildJsonObject { put("ok", false); put("code", code) }
        }
        val permission = operation?.permission ?: when (method) {
            "__evoliaRequest" -> ExtensionPermissions.NETWORK_REQUEST
            "__evoliaToast" -> ExtensionPermissions.UI_TOAST
            "__evoliaDialog" -> ExtensionPermissions.UI_DIALOG
            else -> return denied("PERMISSION_DENIED")
        }
        if (permission !in permissions || "app_id" in args) return denied("PERMISSION_DENIED")
        fun string(name: String) = requireNotNull((args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        return try {
            val value = operation?.execute(storage, appId, args) ?: when (method) {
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

}
