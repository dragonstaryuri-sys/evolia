package me.rerere.rikkahub.data.extensions.runtime

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class DraftTestAccessTest {
    private val provider = ProviderSetting.OpenAI(apiKey = "fixture-key-marker", baseUrl = "https://service.invalid/v1")
    private val target = "https://service.invalid/v1/budget"
    private val data = """"collection":"costs","fields":["amount"]"""
    private val key = """"url":"$target","response_fields":["rate"]"""
    private val cases = Json.parseToJsonElement("""[{"input":{},"expect":{"equals":2}}]""").jsonArray
    private fun access(options: String) = DraftTestAccess.parse(
        Json.parseToJsonElement("""{"purpose":"check sum",$options}""").jsonObject)
    private fun request(access: DraftTestAccess) = PrivateToolTest("sum", cases, access)
    private fun args(url: String) = buildJsonObject { put("url", url) }
    private fun response(body: String) = buildJsonObject { put("status", 200); put("body", body) }
    private fun consent(rows: Boolean, key: Boolean) = TestConsent("r", rows, provider.id.takeIf { key })

    @Test fun grantsAreIndependentScopedAndSingleUse() {
        for (rows in listOf(false, true)) for (secret in listOf(false, true)) {
            for ((raw, expected) in listOf(data to (rows && !secret), key to (secret && !rows), "$data,$key" to (rows && secret))) {
                val consent = consent(rows, secret)
                assertEquals(expected, runCatching { consent.consume("r", access(raw)) }.isSuccess)
                assertTrue(runCatching { consent.consume("r", access(raw)) }.isFailure)
            }
        }
        assertTrue(runCatching { consent(true, false).consume("other", access(data)) }.isFailure)
    }

    @Test fun modelCannotSupplyApprovalKeysHeadersOrDisguisedDestinations() {
        fun valid(raw: String) = DevOperationCatalog.validate(Json.parseToJsonElement(
            """{"op":"test","args":{"draft":"one","rev":1,"tool_id":"sum","cases":$cases,"access":{"purpose":"check",$raw}}}"""
        ).jsonObject, workspace = true, runtime = true) == null
        assertTrue(valid("$key,$data"))
        assertFalse(valid("""$key,"approved":true"""))
        assertFalse(valid("""$key,"api_key":"secret""""))
        assertFalse(valid("""$key,"provider":"abc""""))
        assertFalse(valid(key.replace(target, "https://127.0.0.1/")))
        assertFalse(valid(key.replace(target, "https://service.invalid/v1/budget?q=hidden")))
        assertFalse(valid(key.replace("rate", "access_token")))
        assertFalse(access(key).matches(provider.copy(baseUrl = "https://service.invalid/v")))
        assertFalse(access(key).matches(provider.copy(baseUrl = "https://other.invalid/v1")))
    }

    @Test fun privateNetworkIsBoundToOneRequestAndReturnsOnlyApprovedFields() = runBlocking {
        var sent = 0
        val session = PrivateTestSession(request(access(key)), consent(false, true), { _, _ -> error("no data") },
            { provider }) { url, token, check ->
            check()
            sent++
            assertEquals(target, url)
            assertEquals(provider.apiKey, token)
            response("""{"rate":2,"other":"private-marker"}""")
        }
        assertTrue(runCatching { session.network(args("$target/other")) {} }.isFailure)
        assertTrue(runCatching { session.network(JsonObject(args(target) + ("headers" to args("hack")))) {} }.isFailure)
        assertTrue(runCatching { session.network(args(target)) { error("revoked") } }.isFailure)
        assertEquals(0, sent)
        val result = session.network(args(target)) {}
        assertEquals("""{"rate":2}""", result.getValue("body").jsonPrimitive.content)
        assertFalse(result.toString().contains(provider.apiKey))
        assertTrue(session.verified)
        assertTrue(runCatching { session.network(args(target)) {} }.isFailure)
        assertEquals(1, sent)
    }

    @Test fun keyEchoNestedDataAndChangedProviderFailClosed() = runBlocking {
        for (raw in listOf("""{"rate":"fixture-key-marker"}""", """{"rate":{"raw":2}}""", """{"tomorrow":4}""")) {
            val session = PrivateTestSession(request(access(key)), consent(false, true), { _, _ -> emptyList() },
                { provider }) { _, _, _ -> response(raw) }
            assertTrue(runCatching { session.network(args(target)) {} }.isFailure)
            assertFalse(session.verified)
            assertTrue(session.attemptedNetwork)
        }
        val other = PrivateTestSession(request(access(key)), TestConsent("r", false, Uuid.random()), { _, _ -> emptyList() },
            { provider }) { _, _, _ -> error("no") }
        assertTrue(runCatching { other.network(args(target)) {} }.isFailure)
        assertFalse(other.attemptedNetwork)
    }

    @Test fun copiedDataIsProjectedReadOnlyAtSourceAndHasNoPublicFallback() = runBlocking {
        val row = buildJsonObject { put("amount", 2); put("memo", "private-marker") }
        val temp = InMemoryMiniAppStorage(listOf(ResolvedCollection("costs", 1, null)))
        val session = PrivateTestSession(request(access(data)), consent(true, false), { id, collection ->
            assertEquals("app", id)
            assertEquals("costs", collection)
            listOf(row)
        }, { error("no key") }) { _, _, _ -> error("offline") }
        session.prepare("app", temp) {}
        val sdk = DraftCapabilities("app", setOf(ExtensionPermissions.STORAGE_READ,
            ExtensionPermissions.NETWORK_REQUEST), temp, {}, session::network)
        val params = buildJsonObject { put("collection", "costs") }
        val result = sdk.invoke("__evoliaStorageList", params)
        assertFalse(result.toString().contains("private-marker"))
        assertFalse(session.verified)
        session.noteRead("__evoliaStorageList", params, result)
        assertTrue(session.verified)
        assertEquals(JsonPrimitive(false), sdk.invoke("__evoliaRequest", args(target))["ok"])
        assertFalse(session.attemptedNetwork)
        assertEquals(2, row.size)
    }

    @Test fun verificationRequiresReturnedProjectionNotAnEqualOrDifferentSelfWrittenRow() = runBlocking {
        val source = buildJsonObject { put("amount", 12) }
        val store = InMemoryMiniAppStorage(listOf(ResolvedCollection("costs", 1, null)))
        val s = PrivateTestSession(request(access(data)), consent(true, false), { _, _ -> listOf(source) }, { null })
        s.consent.consume("r", access(data))
        s.prepare("app", store) {}
        val sdk = DraftCapabilities("app", setOf("storage.read", "storage.write"), store, {})
        suspend fun page(number: Int): JsonElement {
            val query = buildJsonObject { put("collection", "costs"); put("page", number); put("pageSize", 1) }
            val reply = sdk.invoke("__evoliaStorageList", query)
            s.noteRead("__evoliaStorageList", query, reply)
            return reply.getValue("value").jsonObject.getValue("items").jsonArray.single()
        }
        for (value in listOf(99, 12)) {
            val row = buildJsonObject { put("amount", value) }
            val insert = buildJsonObject { put("collection", "costs"); put("data", row) }
            assertEquals(JsonPrimitive(true), sdk.invoke("__evoliaStorageInsert", insert)["ok"])
            assertEquals(row, page(1))
            assertFalse(s.verified)
        }
        assertEquals(source, page(3))
        assertTrue(s.verified)
    }

    @Test fun entriesExposeOnlyTemporaryIdsAndCountOnlyOriginalProjectionReads() = runBlocking {
        val store = InMemoryMiniAppStorage(listOf(ResolvedCollection("costs", 1, null)))
        val source = buildJsonObject { put("amount", 12); put("id", "private-id"); put("secret", 99) }
        val session = PrivateTestSession(request(access(data)), consent(true, false), { _, _ -> listOf(source) }, { null })
        session.prepare("app", store) {}
        val sdk = DraftCapabilities("app", setOf("storage.read"), store, {})
        val params = buildJsonObject { put("collection", "costs") }
        val method = "__evoliaStorageListEntries"
        val reply = sdk.invoke(method, params)
        val row = reply.getValue("value").jsonObject.getValue("items").jsonArray.single().jsonObject
        assertFalse(row.toString().contains("private-id"))
        assertEquals(buildJsonObject { put("amount", 12) }, row["data"])
        assertTrue(row.getValue("id").jsonPrimitive.content.isNotBlank())
        session.noteRead(method, params, Json.parseToJsonElement(reply.toString()).jsonObject)
        assertFalse(session.verified)
        session.noteRead(method, params, reply)
        assertTrue(session.verified)
    }

    @Test fun partialAuthorizationDoesNotProveTheMissingField() = runBlocking {
        val scope = access(data).copy(fields = setOf("amount", "currency"))
        val store = InMemoryMiniAppStorage(listOf(ResolvedCollection("costs", 1, null)))
        val s = PrivateTestSession(request(scope), consent(true, false),
            { _, _ -> listOf(buildJsonObject { put("amount", 12) }) }, { null })
        s.prepare("app", store) {}
        val sdk = DraftCapabilities("app", setOf("storage.read"), store, {})
        val params = buildJsonObject { put("collection", "costs") }
        s.noteRead("__evoliaStorageList", params, sdk.invoke("__evoliaStorageList", params))
        assertFalse(s.verified)
        val remote = PrivateTestSession(request(access(key).copy(responseFields = setOf("rate", "currency"))),
            consent(false, true), { _, _ -> emptyList() }, { provider }) { _, _, _ -> response("""{"rate":2}""") }
        remote.network(args(target)) {}
        assertFalse(remote.verified)
    }
}
