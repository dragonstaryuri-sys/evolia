package me.rerere.rikkahub.data.ai.tools.python

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.extensions.runtime.DraftNetwork
import okhttp3.Request

/** One job, one captured grant. The guest can send frames directly, so enforce every limit here. */
internal class PythonNetwork(
    private val permitted: () -> Boolean = { false },
    private val transport: suspend (Request, Int, () -> Unit) -> DraftNetwork.Download = DraftNetwork::download,
) {
    private var remaining = 8 * 1024 * 1024
    private var calls = 0

    private fun authorize() {
        if (!permitted()) throw SecurityException()
    }

    internal suspend fun fetch(params: JsonObject): DraftNetwork.Download {
        authorize()
        val request = DraftNetwork.request(params)
        val host = request.url.host
        require(host.substringAfterLast('.').any { it in 'a'..'z' })
        require(listOf(".local", ".localhost", ".internal", ".home.arpa").none(host::endsWith))
        val limit = minOf(remaining, 4 * 1024 * 1024)
        check(limit > 0)
        val result = transport(request, limit, ::authorize)
        authorize()
        check(result.status !in 300..399 && result.bytes.size <= limit)
        remaining -= result.bytes.size
        return result
    }

    suspend fun respond(input: DataInputStream, output: DataOutputStream) {
        check(++calls <= 8) { "PYTHON_NETWORK_LIMIT" }
        val size = input.readInt()
        require(size in 1..16384)
        val raw = ByteArray(size).also { input.readFully(it) }
        var body = ByteArray(0)
        val response = try {
            val result = fetch(Json.parseToJsonElement(raw.decodeToString(throwOnInvalidSequence = true)).jsonObject)
            body = result.bytes
            buildJsonObject {
                put("status", result.status)
                put("contentType", result.contentType?.take(512))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            buildJsonObject {
                put("error", when (e) {
                    is SecurityException -> "PYTHON_NETWORK_DISABLED"
                    is IOException -> "PYTHON_NETWORK_FAILED"
                    else -> "PYTHON_NETWORK_REJECTED"
                })
            }
        }
        val data = response.toString().encodeToByteArray()
        output.writeInt(data.size)
        output.write(data)
        output.writeInt(body.size)
        output.write(body)
        output.flush()
    }
}
