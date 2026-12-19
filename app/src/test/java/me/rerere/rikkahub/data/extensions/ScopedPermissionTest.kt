package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.ExtensionPermissionEntity
import org.junit.Assert.*
import org.junit.Test

class ScopedPermissionTest {
    private val net = ExtensionPermissions.NETWORK_REQUEST
    private val tool = ManifestTool(toolId = "original", permissions = listOf(net))
    private val old = ExtensionManifest(appId = "note.test", extensionType = ExtensionType.MINI_APP, tools = listOf(tool))
    private val legacy = ExtensionPermissionEntity(id = 5, appId = old.appId, permission = net,
        granted = true, createdAt = 1, updatedAt = 1)

    @Test fun legacyApprovalStaysWithTheOriginalToolAcrossAnExpansion() {
        val expanded = old.copy(permissions = listOf(net), tools = old.tools + tool.copy(toolId = "other"))
        val grants = ExtensionRules.mergeScopedPermissions(old, expanded, listOf(legacy), 2, false)
        assertEquals(setOf(net, "$net@original", "$net@other"), grants.map { it.permission }.toSet())
        assertEquals("$net@original", grants.single { it.granted }.permission)
        assertTrue(grants.all { it.id == 0L })
        assertEquals(grants.map { it.granted },
            ExtensionRules.mergeScopedPermissions(expanded, expanded, grants, 3, true).map { it.granted })
        val approved = ExtensionRules.mergeScopedPermissions(old, expanded, listOf(legacy.copy(granted = false)), 2, true)
        assertEquals("$net@original", approved.single { !it.granted }.permission)
        val removed = ExtensionRules.mergeScopedPermissions(expanded, old, approved, 3, true)
        assertFalse(removed.single().granted)
        assertTrue(ExtensionRules.mergeScopedPermissions(null, expanded, grants, 4, false).none { it.granted })
    }

    @Test fun oldSharedGrantExpandsOnlyIntoExistingConsumersAndMissingScopedRowsDeny() {
        val shared = old.copy(permissions = listOf(net), tools = old.tools + tool.copy(toolId = "other"))
        val rows = ExtensionRules.scopedRows(shared, listOf(legacy))
        assertEquals(3, rows.size)
        assertEquals(5L, rows.single { it.permission == net }.id)
        assertTrue(rows.filter { it.permission != net }.all { it.id == 0L })
        val partial = rows.filterNot { it.permission == "$net@other" }
        assertFalse(ExtensionRules.mergeScopedPermissions(shared, shared, partial, 2, true)
            .single { it.permission == "$net@other" }.granted)
    }

    @Test fun compatibilityOnlyDeduplicatesAtSchemaPositions() {
        val schema = Json.parseToJsonElement("""{"type":"object","required":["city","city"],"properties":{
            "city":{"type":"string","enum":["Paris","Paris"]},
            "rows":{"type":"array","items":{"required":["x","x"]}}
        },"default":{"required":["a","a"]}}""").jsonObject
        val data = buildJsonObject { put("city", "Paris") }
        assertTrue(JsonSchemaValidator.validate(data, schema).isNotEmpty())
        val installed = JsonSchemaValidator.installedSchema(schema)
        assertEquals(schema["default"], installed["default"])
        assertTrue(JsonSchemaValidator.validate(data, installed).isEmpty())
        assertTrue(JsonSchemaValidator.validate(buildJsonObject {}, installed).isNotEmpty())
        assertTrue(JsonSchemaValidator.validate(buildJsonObject { put("city","London") }, installed).isNotEmpty())
        for (bad in listOf("""{"unknown":true}""", """{"required":[1,1]}""", """{"enum":[]}""",
            """{"required":["x","x"],"additionalProperties":false}""")) {
            val invalid = JsonSchemaValidator.installedSchema(Json.parseToJsonElement(bad).jsonObject)
            assertTrue(JsonSchemaValidator.validateSchemaStructure(invalid).isNotEmpty())
        }
    }
}
