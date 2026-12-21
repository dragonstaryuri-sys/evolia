package me.rerere.rikkahub.data.extensions

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.runtime.DraftCapabilities
import org.junit.Assert.*
import org.junit.Test

class ExtensionStorageCallTest {
    private val store = InMemoryMiniAppStorage(listOf(ResolvedCollection("records", 1, null)))
    private val fields = buildJsonObject { put("collection", "records") }
    private val read = ExtensionPermissions.STORAGE_READ
    private val write = ExtensionPermissions.STORAGE_WRITE
    private val sdk = DraftCapabilities("a", setOf(read, write), store, {})

    @Test fun malformedWriteDoesNotReachStorageOrChangeTheOriginal() = runBlocking {
        val original = buildJsonObject { put("name", "unchanged") }
        val id = store.insert("a", "records", original)
        var writes = 0
        val spy = object : MiniAppStorage by store {
            override suspend fun insert(appId: String, collection: String, data: JsonObject): String {
                writes++
                return store.insert(appId, collection, data)
            }
            override suspend fun update(appId: String, collection: String, recordId: String, data: JsonObject): Boolean {
                writes++
                return store.update(appId, collection, recordId, data)
            }
        }
        for (value in listOf(null, JsonNull, JsonArray(emptyList()), JsonPrimitive("text"), JsonPrimitive(42), JsonPrimitive(false))) {
            val args = buildJsonObject {
                put("collection", "records"); put("id", id)
                if (value != null) put("data", value)
            }
            for (op in listOf(ExtensionStorageCall.INSERT, ExtensionStorageCall.UPDATE)) {
                try {
                    op.execute(spy, "a", args)
                    fail("write accepted")
                } catch (error: MiniAppStorage.StorageException) {
                    assertEquals("INVALID_ARGUMENTS", error.code)
                }
                assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), sdk.invoke(op.bridge, args)["code"])
            }
        }
        assertEquals(0, writes)
        assertEquals(original, store.get("a", "records", id))
        assertEquals(1, store.list("a", "records", 1, 10).total)
        val valid = buildJsonObject { put("collection", "records"); put("id", id); put("data", JsonObject(emptyMap())) }
        assertEquals(JsonPrimitive(true), ExtensionStorageCall.UPDATE.execute(store, "a", valid))
        assertEquals(JsonObject(emptyMap()), store.get("a", "records", id))
    }

    @Test fun entriesKeepHostIdSeparateFromUserIdAcrossPagesAndDeletes() = runBlocking {
        val rows = (1..101).associate {
            val data = buildJsonObject { put("id", it); put("amount", it) }
            store.insert("a", "records", data) to data
        }
        suspend fun page(number: Int, op: ExtensionStorageCall): JsonArray {
            val params = buildJsonObject { put("collection", "records"); put("page", number); put("pageSize", 100) }
            return sdk.invoke(op.bridge, params).getValue("value").jsonObject.getValue("items").jsonArray
        }
        val result = (1..2).flatMap { page(it, ExtensionStorageCall.LIST_ENTRIES) }
        assertEquals(101, result.size)
        assertEquals(rows, result.associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject["data"] })
        assertEquals(result.map { it.jsonObject["data"] }, (1..2).flatMap { page(it, ExtensionStorageCall.LIST) })
        val id = result.first().jsonObject.getValue("id").jsonPrimitive.content
        val args = JsonObject(fields + ("id" to JsonPrimitive(id)))
        for (expected in listOf(true, false)) {
            assertEquals(JsonPrimitive(expected), sdk.invoke("__evoliaStorageDelete", args)["value"])
        }
        val denied = DraftCapabilities("a", setOf(write), store, {})
        assertEquals(JsonPrimitive("PERMISSION_DENIED"), denied.invoke("__evoliaStorageListEntries", fields)["code"])
        assertEquals(100, store.list("a", "records", 1, 100).total)
    }
}
