package me.rerere.rikkahub.data.extensions.runtime

import kotlinx.serialization.json.*
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.extensions.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.uuid.Uuid

/** No credential or record is stored in the model-supplied scope. Only QuickJS accepts a private run. */
internal data class DraftTestAccess(
    val purpose: String, val collection: String?, val fields: Set<String>,
    val url: String?, val responseFields: Set<String>,
) {
    companion object {
        const val ROW_LIMIT = 10
        fun parse(raw: JsonObject): DraftTestAccess {
            require(raw.keys.all { it in setOf("purpose", "collection", "fields", "url", "response_fields") })
            fun string(name: String) = raw[name]?.let { value ->
                require(value is JsonPrimitive && value.isString && value.content.isNotBlank())
                value.content
            }
            fun fields(name: String): Set<String> {
                val list = raw[name]?.jsonArray ?: return emptySet()
                require(list.size in 1..8)
                return list.map {
                    require(it is JsonPrimitive && it.isString && safeField(it.content))
                    it.content
                }.toSet().also { require(it.size == list.size) }
            }
            val purpose = requireNotNull(string("purpose"))
            require(purpose.length <= 120 && purpose.none { it.isISOControl() || Character.getType(it) == 16 })
            val url = string("url")
            val collection = string("collection")
            val fields = fields("fields")
            val response = fields("response_fields")
            require(url != null || collection != null)
            require((url != null) == response.isNotEmpty() && (collection != null) == fields.isNotEmpty())
            if (collection != null) require(collection.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
            if (url != null) {
                val request = DraftNetwork.request(buildJsonObject { put("url", url) })
                require(url.length <= 400 && url == request.url.toString() &&
                    request.url.encodedPath.matches(Regex("/[a-zA-Z0-9_/.-]*")) &&
                    request.url.query == null && request.url.fragment == null)
            }
            return DraftTestAccess(purpose, collection, fields, url, response)
        }
        private fun safeField(name: String) = name.matches(Regex("[a-zA-Z0-9_\\p{L}-]{1,64}")) &&
            !name.replace("_","").replace("-","").contains(
                Regex("apikey|password|secret|token|authorization|credential|cookie|privatekey", RegexOption.IGNORE_CASE))

        /** Project scalar fields only. Never forward a nested record or a raw response. */
        fun project(row: JsonObject, fields: Set<String>): JsonObject {
            val selected = row.filterKeys { it in fields }
            require(selected.isNotEmpty() && selected.values.all { it is JsonPrimitive && it.content.length <= 512 })
            return JsonObject(selected)
        }
    }

    fun matches(provider: ProviderSetting.OpenAI): Boolean {
        val target = url?.toHttpUrlOrNull() ?: return false
        val base = provider.baseUrl.toHttpUrlOrNull() ?: return false
        return provider.enabled && base.isHttps && base.username.isEmpty() && base.password.isEmpty() &&
            base.query == null && base.fragment == null && base.port == target.port && base.host == target.host &&
            target.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/")
    }

    fun check(manifest: ExtensionManifest, toolId: String, previous: ExtensionManifest?) {
        val tool = requireNotNull(manifest.tools.singleOrNull { it.toolId == toolId })
        val permissions = manifest.permissions + tool.permissions
        if (url != null) require(ExtensionPermissions.NETWORK_REQUEST in permissions)
        if (collection != null) {
            require(ExtensionPermissions.STORAGE_READ in permissions && previous?.appId == manifest.appId)
            require(manifest.storage?.collections.orEmpty().any { it.name == collection })
            require(previous?.storage?.collections.orEmpty().any { it.name == collection })
        }
    }
}

/** User choices are host-only. One run, one fixed GET, no redirects or retry and no data-dependent outgoing fields. */
internal class TestConsent(val request: String, val allowRows: Boolean, val providerId: Uuid?) {
    private val consumed = AtomicBoolean()
    fun consume(id: String, access: DraftTestAccess) {
        workspaceCheck(request == id && allowRows == (access.collection != null) &&
            (providerId != null) == (access.url != null) && consumed.compareAndSet(false, true), WorkspaceError.DENIED)
    }
}

internal data class PrivateToolTest(val tool: String, val cases: JsonArray, val access: DraftTestAccess)

/** Read only on user approval. The draft never receives the bearer token or chooses a provider. */
internal class PrivateTestSession(
    val request: PrivateToolTest, val consent: TestConsent,
    private val rows: suspend (String, String) -> List<JsonObject>,
    private val credential: () -> ProviderSetting.OpenAI?,
    private val send: suspend (String, String, () -> Unit) -> JsonObject = DraftNetwork::authenticated,
) {
    private val access get() = request.access
    private val sent = AtomicBoolean()
    private var hasResponse = false
    private var received = false
    // Keep provenance entirely in this session. The in-memory store and SDK envelopes retain
    // the original JSON objects until serialization. Equal values inserted by a tool are not
    // the same projection. No row identifiers or provenance markers are exposed to the script.
    private val projections = java.util.IdentityHashMap<JsonObject, Boolean>()
    private val observedFields = mutableSetOf<String>()
    val verified get() = (access.url == null || received) &&
        (access.collection == null || projections.isNotEmpty() && observedFields.containsAll(access.fields))
    val attemptedNetwork get() = sent.get()
    val networkOutcomeUnknown get() = attemptedNetwork && !hasResponse

    suspend fun prepare(appId: String, storage: InMemoryMiniAppStorage, authorize: () -> Unit) {
        val collection = access.collection ?: return
        authorize()
        val records = rows(appId, collection)
        require(records.size in 1..DraftTestAccess.ROW_LIMIT)
        for (row in records.asReversed()) {
            authorize()
            val projected = DraftTestAccess.project(row, access.fields)
            storage.seedProjection(collection, projected)
            projections[projected] = true
        }
    }

    fun noteRead(method: String, params: JsonObject, result: JsonObject) {
        if (access.collection == null || params["collection"] != JsonPrimitive(access.collection) ||
            result["ok"] != JsonPrimitive(true)) return
        val value = result["value"] as? JsonObject ?: return
        val rows = when (method) {
            "__evoliaStorageGet" -> listOf(value)
            "__evoliaStorageList" -> value["items"] as? JsonArray ?: return
            "__evoliaStorageListEntries" -> (value["items"] as? JsonArray)?.mapNotNull {
                (it as? JsonObject)?.get("data") as? JsonObject
            } ?: return
            else -> return
        }
        for (row in rows) if (row is JsonObject && projections.containsKey(row)) observedFields += row.keys
    }

    suspend fun network(params: JsonObject, authorize: () -> Unit): JsonObject {
        val target = requireNotNull(access.url)
        require(params.keys.all { it == "url" || it == "method" || it == "headers" && params[it] == JsonObject(emptyMap()) } && params["url"] == JsonPrimitive(target) &&
            (params["method"] == null || params["method"] == JsonPrimitive("GET")))
        authorize()
        val provider = requireNotNull(credential())
        require(provider.id == consent.providerId && access.matches(provider))
        val key = provider.apiKey.trim()
        require(key.length in 8..4096 && key.all { it.code in 33..126 } && !key.contains(','))
        require(sent.compareAndSet(false, true))
        val result = send(target, key, authorize)
        hasResponse = true
        authorize()
        val status = result.getValue("status").jsonPrimitive.int
        require(status in 200..299)
        val body = JsonInstant.parseToJsonElement(result.getValue("body").jsonPrimitive.content).jsonObject
        val fields = DraftTestAccess.project(body, access.responseFields)
        val projected = fields.toString()
        require(!projected.contains(key))
        received = fields.keys.containsAll(access.responseFields)
        return buildJsonObject { put("status", status); put("body", projected); put("contentType", "application/json") }
    }
}
