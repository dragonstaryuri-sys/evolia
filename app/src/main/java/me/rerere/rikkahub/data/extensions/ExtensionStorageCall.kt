package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.json.*

/** The caller must check permission and bind appId before dispatch. Never coerce a bad write to {}. */
internal enum class ExtensionStorageCall(val action: String, val write: Boolean = false) {
    GET("get"), LIST("list"), LIST_ENTRIES("listEntries"),
    INSERT("insert", true), UPDATE("update", true), DELETE("delete", true);

    val permission get() = if (write) ExtensionPermissions.STORAGE_WRITE else ExtensionPermissions.STORAGE_READ
    val bridge = "__evoliaStorage" + action.replaceFirstChar { it.uppercaseChar() }

    suspend fun execute(storage: MiniAppStorage, appId: String, args: JsonObject): JsonElement {
        fun invalid(): Nothing = throw MiniAppStorage.StorageException(
            ExtensionToolError.INVALID_ARGUMENTS, ExtensionToolError.INVALID_ARGUMENTS
        )
        fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
            ?.content ?: invalid()
        fun data() = args["data"] as? JsonObject ?: invalid()
        if ("app_id" in args) invalid()
        val collection = string("collection")
        return when (this) {
            GET -> storage.get(appId, collection, string("id")) ?: JsonNull
            INSERT -> JsonPrimitive(storage.insert(appId, collection, data()))
            UPDATE -> JsonPrimitive(storage.update(appId, collection, string("id"), data()))
            DELETE -> JsonPrimitive(storage.delete(appId, collection, string("id")))
            LIST, LIST_ENTRIES -> {
                val page = (args["page"] as? JsonPrimitive)?.intOrNull ?: 1
                val size = (args["pageSize"] as? JsonPrimitive)?.intOrNull ?: MiniAppStorageService.DEFAULT_PAGE_SIZE
                if (page !in 1..1_000_000) invalid()
                val result = storage.list(appId, collection, page, size)
                val items = if (this == LIST) result.items else {
                    check(result.recordIds.size == result.items.size)
                    result.items.mapIndexed { i, row ->
                        buildJsonObject { put("id", result.recordIds[i]); put("data", row) }
                    }
                }
                buildJsonObject {
                    put("items", JsonArray(items))
                    put("total", result.total)
                    put("page", result.page)
                    put("pageSize", result.pageSize)
                }
            }
        }
    }
}
