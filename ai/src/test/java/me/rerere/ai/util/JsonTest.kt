package me.rerere.ai.util

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.provider.CustomBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class JsonTest {

    @Test
    fun `mergeCustomBody with empty list should return original object`() {
        val originalJson = buildJsonObject {
            put("key1", "value1")
            put("key2", 2)
        }

        val result = originalJson.mergeCustomBody(emptyList())

        assertEquals(originalJson, result)
    }

    @Test
    fun `mergeCustomBody with simple keys should merge correctly`() {
        val originalJson = buildJsonObject {
            put("existingKey", "existingValue")
        }

        val customBodies = listOf(
            CustomBody("newKey", JsonPrimitive("newValue")),
            CustomBody("numberKey", JsonPrimitive(42))
        )

        val result = originalJson.mergeCustomBody(customBodies)

        assertEquals("existingValue", result["existingKey"]?.toString()?.trim('"'))
        assertEquals("newValue", result["newKey"]?.toString()?.trim('"'))
        assertEquals("42", result["numberKey"]?.toString())
    }

    @Test
    fun `mergeCustomBody should override existing simple keys`() {
        val originalJson = buildJsonObject {
            put("key1", "oldValue")
        }

        val customBodies = listOf(
            CustomBody("key1", JsonPrimitive("newValue"))
        )

        val result = originalJson.mergeCustomBody(customBodies)

        assertEquals("newValue", result["key1"]?.toString()?.trim('"'))
    }

    @Test
    fun `mergeCustomBody should merge nested JsonObjects`() {
        val originalJson = buildJsonObject {
            put("config", buildJsonObject {
                put("setting1", "value1")
                put("setting2", "value2")
            })
            put("simpleKey", "simpleValue")
        }

        val nestedJsonValue = buildJsonObject {
            put("setting2", "updatedValue")
            put("setting3", "newValue")
        }

        val customBodies = listOf(
            CustomBody("config", nestedJsonValue)
        )

        val result = originalJson.mergeCustomBody(customBodies)

        val config = result["config"] as JsonObject
        assertEquals("value1", config["setting1"]?.toString()?.trim('"'))
        assertEquals("updatedValue", config["setting2"]?.toString()?.trim('"'))
        assertEquals("newValue", config["setting3"]?.toString()?.trim('"'))
        assertEquals("simpleValue", result["simpleKey"]?.toString()?.trim('"'))
    }

    @Test
    fun `mergeCustomBody should handle deeply nested JsonObjects`() {
        val originalJson = buildJsonObject {
            put("level1", buildJsonObject {
                put("level2", buildJsonObject {
                    put("setting1", "original")
                })
            })
        }

        val nestedValue = buildJsonObject {
            put("level2", buildJsonObject {
                put("setting1", "updated")
                put("setting2", "new")
            })
        }

        val customBodies = listOf(
            CustomBody("level1", nestedValue)
        )

        val result = originalJson.mergeCustomBody(customBodies)

        val level1 = result["level1"] as JsonObject
        val level2 = level1["level2"] as JsonObject

        assertEquals("updated", level2["setting1"]?.toString()?.trim('"'))
        assertEquals("new", level2["setting2"]?.toString()?.trim('"'))
    }

    @Test
    fun `mergeCustomBody should ignore empty keys`() {
        val originalJson = buildJsonObject {
            put("key1", "value1")
        }

        val customBodies = listOf(
            CustomBody("", JsonPrimitive("ignored")),
            CustomBody("key2", JsonPrimitive("value2"))
        )

        val result = originalJson.mergeCustomBody(customBodies)

        assertEquals(2, result.size)
        assertEquals("value1", result["key1"]?.toString()?.trim('"'))
        assertEquals("value2", result["key2"]?.toString()?.trim('"'))
    }

    @Test
    fun `fixGeminiArraySchema adds items to bare array property`() {
        // 复刻 schedule_planner.items 参数当时坏掉的 schema 形态
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("items", buildJsonObject {
                    put("type", "array")
                    put("description", "draft：排程条目数组")
                })
            })
        }

        val fixed = schema.fixGeminiArraySchema().jsonObject
        val itemsProp = fixed["properties"]?.jsonObject?.get("items")?.jsonObject
        assertNotNull(itemsProp)
        val items = itemsProp?.get("items")?.jsonObject
        assertNotNull("array 属性必须补上 items", items)
        assertEquals("string", items?.get("type")?.jsonPrimitive?.content)
        // 原有字段不丢
        assertEquals("array", itemsProp?.get("type")?.jsonPrimitive?.content)
        assertEquals("draft：排程条目数组", itemsProp?.get("description")?.jsonPrimitive?.content)
    }

    @Test
    fun `fixGeminiArraySchema keeps existing items untouched`() {
        val schema = buildJsonObject {
            put("type", "array")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("start", buildJsonObject { put("type", "string") })
                })
            })
        }

        val fixed = schema.fixGeminiArraySchema().jsonObject
        val items = fixed["items"]?.jsonObject
        assertEquals("object", items?.get("type")?.jsonPrimitive?.content)
        // 已经带 items 的不再二次注入
        assertFalse(items?.containsKey("items") == true)
    }

    @Test
    fun `fixGeminiArraySchema does not touch non-array nodes`() {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                })
            })
        }

        val fixed = schema.fixGeminiArraySchema().jsonObject
        val nameProp = fixed["properties"]?.jsonObject?.get("name")?.jsonObject
        assertNull(nameProp?.get("items"))
    }

    @Test
    fun `fixGeminiArraySchema fixes nested array inside object items`() {
        // 数组的元素是 object，object 的某个 property 又是缺 items 的 array
        val schema = buildJsonObject {
            put("type", "array")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("tags", buildJsonObject {
                        put("type", "array")
                    })
                })
            })
        }

        val fixed = schema.fixGeminiArraySchema().jsonObject
        val tagsProp = fixed["items"]?.jsonObject
            ?.get("properties")?.jsonObject
            ?.get("tags")?.jsonObject
        val items = tagsProp?.get("items")?.jsonObject
        assertNotNull("嵌套 array 也必须补上 items", items)
        assertEquals("string", items?.get("type")?.jsonPrimitive?.content)
    }

    @Test
    fun `fixGeminiArraySchema works through JsonArray containers`() {
        val container = JsonArray(listOf(
            buildJsonObject {
                put("type", "array")
            }
        ))

        val fixed = container.fixGeminiArraySchema() as JsonArray
        val first = fixed[0].jsonObject
        assertEquals("string", first["items"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
    }
}
