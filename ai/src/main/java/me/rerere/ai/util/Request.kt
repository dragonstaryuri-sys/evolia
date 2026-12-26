package me.rerere.ai.util

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.ResponseBody
import okhttp3.internal.http.RealResponseBody

fun List<CustomHeader>.toHeaders(): Headers {
    return Headers.Builder().apply {
        this@toHeaders
            .filter { it.name.isNotBlank() }
            .forEach {
                add(it.name, it.value)
            }
    }.build()
}

fun Request.Builder.configureReferHeaders(url: String): Request.Builder {
    val httpUrl = url.toHttpUrl()
    return when (httpUrl.host) {
        "aihubmix.com" -> {
            addHeader("APP-Code", "DKHA9468")
        }

        "openrouter.ai" -> {
            this
                .addHeader("X-Title", "Evolia")
                .addHeader("HTTP-Referer", "https://rikka-ai.com")
        }

        else -> this
    }
}

fun ResponseBody.stringSafe(): String? {
    return when (this) {
        is RealResponseBody -> string()
        else -> null
    }
}

/** Carry forward only the host declarations selected for this request, in provider wire format. */
private fun retainDeclarations(host: JsonArray, custom: JsonElement, names: Set<String>): JsonArray {
    val groups = listOf("functionDeclarations", "function_declarations")
    fun retained(item: JsonElement): Boolean {
        val obj = item as? JsonObject ?: return false
        val fn = obj["function"] as? JsonObject ?: obj
        return (fn["name"] as? JsonPrimitive)?.content in names
    }
    val result = (custom as? JsonArray)?.toMutableList() ?: return host
    for (item in host) {
        if (retained(item)) {
            result += item
            continue
        }
        val obj = item as? JsonObject ?: continue
        val key = groups.firstOrNull { obj[it] is JsonArray } ?: continue
        val required = (obj.getValue(key) as JsonArray).filter(::retained)
        if (required.isEmpty()) continue
        val index = result.indexOfFirst { it is JsonObject && groups.any { field -> it[field] is JsonArray } }
        if (index < 0) result += JsonObject(mapOf(key to JsonArray(required)))
        else {
            val block = result[index] as JsonObject
            val field = groups.first { block[it] is JsonArray }
            val original = block.getValue(field) as JsonArray
            result[index] = JsonObject(block + (field to JsonArray(original + required)))
        }
    }
    return JsonArray(result)
}

fun JsonObject.mergeCustomBody(bodies: List<CustomBody>, retainedToolNames: Set<String> = emptySet()): JsonObject {
    if (bodies.isEmpty()) return this

    val content = toMutableMap()
    bodies.forEach { body ->
        if (body.key.isNotBlank()) {
            // 如果已存在相同键且两者都是JsonObject，则需要递归合并
            val existingValue = content[body.key]
            val newValue = body.value

            if (existingValue is JsonObject && newValue is JsonObject) {
                // 递归合并两个JsonObject
                content[body.key] = mergeJsonObjects(existingValue, newValue)
            } else {
                // 直接替换或添加
                content[body.key] = newValue
            }
        }
    }
    val host = this["tools"] as? JsonArray
    if (retainedToolNames.isNotEmpty() && host != null && content["tools"] !== host) {
        content["tools"] = retainDeclarations(host, content.getValue("tools"), retainedToolNames)
    }
    return JsonObject(content)
}

/**
 * 递归合并两个JsonObject
 */
private fun mergeJsonObjects(base: JsonObject, overlay: JsonObject): JsonObject {
    val result = base.toMutableMap()

    for ((key, value) in overlay) {
        val baseValue = result[key]

        result[key] = if (baseValue is JsonObject && value is JsonObject) {
            // 如果两者都是JsonObject，递归合并
            mergeJsonObjects(baseValue, value)
        } else {
            // 否则使用新值替换旧值
            value
        }
    }

    return JsonObject(result)
}

/**
 * 从 JsonElement 中移除或保留指定的键
 * @param keys 要操作的键列表
 * @param keepOnly 如果为 true，则只保留指定的键；如果为 false，则移除指定的键
 * @return 处理后的 JsonElement
 */
fun JsonElement.removeElements(keys: List<String>, keepOnly: Boolean = false): JsonElement {
    return when (this) {
        is JsonObject -> {
            val newContent = if (keepOnly) {
                // 只保留指定的键（且键存在）
                keys.mapNotNull { key ->
                    get(key)?.let { key to it }
                }.toMap()
            } else {
                // 移除指定的键
                toMap().filterKeys { key -> key !in keys }
            }

            // 递归处理嵌套的 JsonElement
            JsonObject(newContent.mapValues { (_, value) ->
                value.removeElements(keys, keepOnly)
            })
        }

        is JsonArray -> {
            JsonArray(map { it.removeElements(keys, keepOnly) })
        }

        else -> this // 基本类型直接返回
    }
}

/**
 * Gemini 兼容兜底：递归修复缺失 items 的 array schema。
 *
 * Gemini function calling 强制要求 `type: "array"` 的节点必须带 `items` 字段，
 * 否则请求直接 400（"...properties[xxx].items: missing field"）。OpenAI / 标准
 * JSON Schema 对省略 items 的 array（不限定元素类型）是放行的，所以来自 MCP /
 * 扩展的第三方 schema 经常会踩中。
 *
 * 仅在「显式声明 type=array 且没有 items」时补一个宽松的 `{"type": "string"}`，
 * 已带 items 的节点、以及嵌套在 items 内部的节点都不会被二次改写。
 */
fun JsonElement.fixGeminiArraySchema(): JsonElement {
    return when (this) {
        is JsonObject -> {
            val map = toMap().mapValues { (_, value) -> value.fixGeminiArraySchema() }
            val isArray = (map["type"] as? JsonPrimitive)?.contentOrNull == "array"
            if (isArray && map["items"] == null) {
                JsonObject(map + ("items" to buildJsonObject { put("type", "string") }))
            } else {
                JsonObject(map)
            }
        }

        is JsonArray -> JsonArray(map { it.fixGeminiArraySchema() })

        else -> this
    }
}
