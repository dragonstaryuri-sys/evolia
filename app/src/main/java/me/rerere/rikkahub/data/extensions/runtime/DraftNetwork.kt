package me.rerere.rikkahub.data.extensions.runtime

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Public read-only requests. No app interceptors, cookies, stored credentials or automatic redirects. */
internal object DraftNetwork {
    private const val MAX_BODY = 24 * 1024
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            Dns.SYSTEM.lookup(hostname).takeIf { it.isNotEmpty() && it.all(::publicAddress) }
                ?: throw UnknownHostException()
    }
    private val client by lazy {
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(dns)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(10, TimeUnit.SECONDS).build()
    }

    internal fun publicAddress(address: InetAddress): Boolean {
        val b = address.address.map { it.toInt() and 255 }
        if (b.size == 16) {
            // Global unicast only. Exclude documentation, tunnelling and transition ranges.
            return b[0] in 32..63 && !(b[0] == 32 &&
                (b[1] == 2 || b[1] == 1 && (b[2] < 2 || b[2] == 13 && b[3] == 184)))
        }
        if (b.size != 4 || b[0] in setOf(0, 10, 127) || b[0] >= 224) return false
        return when (b[0]) {
            100 -> b[1] !in 64..127
            169 -> b[1] != 254
            172 -> b[1] !in 16..31
            192 -> b[1] !in setOf(0, 168) && !(b[1] == 88 && b[2] == 99)
            198 -> b[1] !in 18..19 && !(b[1] == 51 && b[2] == 100)
            203 -> b[1] != 0 || b[2] != 113
            else -> true
        }
    }

    internal fun request(params: JsonObject): Request {
        fun field(name: String) = (params[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(params.keys.all { it in setOf("url", "method", "headers") })
        val url = requireNotNull(field("url")?.toHttpUrlOrNull())
        require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty())
        // Literal addresses can bypass OkHttp DNS callbacks. Accept DNS names only.
        require(':' !in url.host && url.host.contains('.') && url.host.any { it in 'a'..'z' })
        val method = if ("method" in params) field("method")?.uppercase() else "GET"
        require(method == "GET" || method == "HEAD")
        val request = Request.Builder().url(url).method(method, null)
        if ("headers" in params) {
            val headers = requireNotNull(params["headers"] as? JsonObject)
            headers.forEach { (key, value) ->
                require(key.lowercase() in setOf("accept", "accept-language") && value is JsonPrimitive && value.isString)
                request.header(key, value.content)
            }
        }
        return request.build()
    }

    suspend fun fetch(params: JsonObject, authorize: () -> Unit): JsonObject = exchange(request(params), authorize)

    internal suspend fun authenticated(url: String, key: String, authorize: () -> Unit): JsonObject {
        val request = request(buildJsonObject { put("url", url) })
        return exchange(request.newBuilder().header("Authorization", "Bearer $key").build(), authorize)
    }

    internal data class Download(val status: Int, val contentType: String?, val bytes: ByteArray)

    private suspend fun exchange(request: Request, authorize: () -> Unit): JsonObject {
        val result = download(request, MAX_BODY, authorize)
        return buildJsonObject {
            put("status", result.status)
            put("body", result.bytes.decodeToString())
            put("contentType", result.contentType)
        }
    }

    internal suspend fun download(request: Request, limit: Int, authorize: () -> Unit): Download {
        val call = client.newCall(request)
        authorize()
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.isRedirect) throw IOException()
                            val source = it.body.source()
                            if (source.request(limit + 1L)) throw IOException()
                            val body = source.readByteArray()
                            authorize()
                            Download(it.code, it.header("Content-Type"), body)
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }
    }
}
