package me.rerere.rikkahub.data.ai.tools.python

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.runtime.DraftNetwork
import org.junit.Assert.*
import org.junit.Test

class PythonNetworkTest {
    private val valid = buildJsonObject { put("url", "https://www.example.invalid/data") }

    @Test fun disabledAndDisallowedRequestsNeverReachTransport() = runBlocking {
        var calls = 0
        var enabled = false
        val proxy = PythonNetwork({ enabled }) { _, _, _ ->
            calls++
            DraftNetwork.Download(200, null, ByteArray(0))
        }
        assertTrue(runCatching { proxy.fetch(valid) }.exceptionOrNull() is SecurityException)
        enabled = true
        for (url in listOf("http://site.invalid", "https://127.0.0.1", "https://[::1]",
            "https://admin@site.invalid/", "https://site.invalid:8080", "https://host.local",
            "https://localhost", "https://node.home.arpa", "https://bucket.internal")) {
            assertTrue(url, runCatching { proxy.fetch(buildJsonObject { put("url", url) }) }.isFailure)
        }
        for (extra in listOf(
            buildJsonObject { put("method", "POST") },
            buildJsonObject { put("authorized", true) },
            buildJsonObject { put("headers", buildJsonObject { put("Authorization", "token") }) },
            buildJsonObject { put("headers", buildJsonObject { put("Cookie", "token") }) },
        )) assertTrue(runCatching { proxy.fetch(JsonObject(valid + extra)) }.isFailure)
        assertEquals(0, calls)
    }

    @Test fun responseRequiresLiveGrantAndHasTransferLimits() = runBlocking {
        var enabled = true
        var status = 302
        var revoke = false
        var over = false
        val proxy = PythonNetwork({ enabled }) { request, limit, authorize ->
            authorize()
            assertNull(request.header("Authorization"))
            assertEquals("GET", request.method)
            if (revoke) enabled = false
            DraftNetwork.Download(status, null, ByteArray(if (over) limit + 1 else limit))
        }
        assertTrue(runCatching { proxy.fetch(valid) }.isFailure)
        status = 200
        over = true
        assertTrue(runCatching { proxy.fetch(valid) }.isFailure)
        over = false
        revoke = true
        assertTrue(runCatching { proxy.fetch(valid) }.exceptionOrNull() is SecurityException)
        enabled = true
        revoke = false
        repeat(2) { assertEquals(4194304, proxy.fetch(valid).bytes.size) }
        assertTrue(runCatching { proxy.fetch(valid) }.isFailure)
    }

    @Test fun rejectOversizeFramesAndNinthRequest() = runBlocking {
        val proxy = PythonNetwork()
        suspend fun frame(size: Int, network: PythonNetwork = proxy) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { it.writeInt(size); it.writeBytes("{}") }
            network.respond(DataInputStream(bytes.toByteArray().inputStream()), DataOutputStream(ByteArrayOutputStream()))
        }
        assertTrue(runCatching { frame(16385, PythonNetwork()) }.exceptionOrNull() is IllegalArgumentException)
        repeat(8) { frame(2) }
        assertEquals("PYTHON_NETWORK_LIMIT", runCatching { frame(2) }.exceptionOrNull()?.message)
    }
}
