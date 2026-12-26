package me.rerere.rikkahub.data.extensions.runtime

import kotlinx.serialization.json.*

/** Offline only. A mismatched fixture must never fall through to a real transport. */
internal object DraftFixtures {
    private fun target(value: JsonObject): Pair<String, String> {
        fun field(key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val url = requireNotNull(field("url"))
        val method = if ("method" in value) requireNotNull(field("method")).uppercase() else "GET"
        require(method in setOf("GET", "HEAD", "POST", "PUT", "DELETE"))
        require(url.length <= 400)
        DraftNetwork.request(buildJsonObject { put("url", url) })
        return url to method
    }

    fun valid(raw: JsonObject): Boolean = runCatching {
        target(raw)
        val code = raw["status"] as? JsonPrimitive ?: return false
        raw.keys.all { it in setOf("url", "method", "status", "body") } && !code.isString &&
            (code.intOrNull ?: 0) in 100..599 && raw["body"] is JsonObject && raw.toString().length <= 4096
    }.getOrDefault(false)

    fun network(raw: JsonObject?): suspend (JsonObject, () -> Unit) -> JsonObject {
        if (raw == null) return DraftNetwork::fetch
        require(valid(raw))
        val expected = target(raw)
        return { request, authorize ->
            authorize()
            require(target(request) == expected)
            buildJsonObject {
                put("status", raw.getValue("status"))
                put("body", raw.getValue("body").toString())
                put("contentType", "application/json")
            }
        }
    }
}
