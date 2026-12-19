package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.ExtensionDataStateEntity
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.datastore.Settings
import org.junit.Assert.*
import org.junit.Test

class ExtensionRestoreTest {
    private val id = "fixture.restore"
    private val state = ExtensionDataStateEntity(id, 1, "schema", 2L, "installed")
    private val raw = Json.parseToJsonElement("""{"app_id":"fixture.restore","version":"1.0.0","extra":42}""").jsonObject
    private val files = mapOf(
        "manifest.json" to WorkspaceFile(24, "manifest"),
        "index.html" to WorkspaceFile(10, "content"),
        "tests/sample.json" to WorkspaceFile(2, "test"),
    )
    private val exported = files - "tests/sample.json"
    private val restricted = JsonObject(raw + ("development" to buildJsonObject { put("allow_modification", false) }))
    private val proof = ExtensionDataPlan.retained(state, 1 to "schema", raw, files)

    @Test fun restoreRequiresTheWholePackageAndSameRevision() {
        fun matches(
            stamp: ExtensionDataStateEntity = proof, body: JsonObject = raw, tree: WorkspaceTree = files,
        ) = ExtensionDataPlan.matchesRetained(stamp, 1, "schema", body, tree)
        assertTrue(matches())
        assertTrue(matches(body = restricted, tree = exported))
        assertFalse(matches(state))
        assertFalse(matches(proof.copy(dataRevision = 3L)))
        assertFalse(matches(proof.copy(schemaVersion = 2)))
        assertFalse(matches(proof.copy(lastCommitId = null)))
        assertFalse(matches(body = JsonObject(raw - "extra")))
        assertFalse(matches(tree = files + ("index.html" to WorkspaceFile(10, "different"))))
        assertFalse(matches(body = restricted, tree = exported + ("tests/new.json" to WorkspaceFile(3, "x"))))
        assertFalse(matches(ExtensionDataPlan.retained(state, 2 to "schema", raw, files)))
        assertFalse(matches(ExtensionDataPlan.retained(state, 1 to "schema", restricted, files)))
    }

    @Test fun allAssistantsLoseOnlyTheRemovedId() {
        val main = Assistant(isMain = true, enabledToolExtensionIds = setOf(id, "other"))
        val second = Assistant(enabledMiniAppIds = setOf("another", id), enabledToolExtensionIds = setOf(id))
        val settings = Settings(assistants = listOf(main, second))
        val next = settings.withoutExtensionSelection(id)
        assertEquals(main.copy(enabledToolExtensionIds = setOf("other")), next.assistants[0])
        assertEquals(second.copy(enabledToolExtensionIds = emptySet(), enabledMiniAppIds = setOf("another")),
            next.assistants[1])
        assertEquals(next, next.withoutExtensionSelection(id))
        assertTrue(runCatching { settings.copy(init = true).withoutExtensionSelection(id) }.isFailure)
    }
}
