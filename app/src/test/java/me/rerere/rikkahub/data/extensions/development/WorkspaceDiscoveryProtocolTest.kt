package me.rerere.rikkahub.data.extensions.development

import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.activity.ActivityTracker
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.ExtensionTemplates
import me.rerere.rikkahub.data.extensions.WorkspaceBase
import me.rerere.rikkahub.data.extensions.WorkspaceOwner
import me.rerere.rikkahub.data.extensions.WorkspaceRequest
import me.rerere.rikkahub.data.extensions.WorkspaceSandboxAsset
import me.rerere.rikkahub.data.extensions.WorkspaceService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceDiscoveryProtocolTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun exportDiscoveryAndAssetLabelsDoNotExposePathsOrProtectedDrafts() = runBlocking {
        val dir = temp.newFolder("installed")
        val manifest = File(dir, "manifest.json")
        ExtensionTemplates.scaffold("Ledger", "demo.app", ExtensionType.MINI_APP,
            ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, text) ->
            File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        val base = WorkspaceBase(dir, "1.0.0", ExtensionType.MINI_APP, "stamp")
        val ws = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { base },
            installedCatalog = { mapOf("demo.app" to base) })
        val owner = WorkspaceOwner("main", "chat")
        suspend fun call(op: String, args: String) = Json.parseToJsonElement(
            """{"op":"$op","args":{$args}}"""
        ).jsonObject.let { request ->
            assertNull(DevOperationCatalog.validate(request, true, true))
            val actor = WorkspaceRequest(owner, "turn", Uuid.random().toString(), 1) { true }
            executeWorkspaceOp(ws, actor, op, request.getValue("args").jsonObject)
        }
        val opened = call("open", """"app_id":"demo.app","version":"1.0.0"""")
        val id = opened.getValue("draft").let { (it as JsonPrimitive).content }
        val pair = call("discover", "").getValue("targets").jsonArray.map { it.jsonObject }
        assertEquals("1.0.0", (pair.single { it["kind"] == JsonPrimitive("installed") }["version"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive("1.0.1"), pair.single { it["kind"] == JsonPrimitive("draft") }["version"])
        val target = ws.assetTarget(id, owner.assistant, 1)
        val sandbox = temp.newFolder("work")
        File(sandbox, "private-image.png").writeBytes(byteArrayOf(1, 2, 3))
        val ref = WorkspaceSandboxAsset.choices(sandbox, target, 1).single().share(ws, "Logo") { 1L }
        val assets = call("status", """"draft":"$id"""").getValue("assets").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("Logo " + ref.take(8)), assets["alias"])
        assertFalse(assets.toString().contains("private-image"))
        assertFalse(assets.toString().contains(sandbox.absolutePath))

        manifest.writeText(manifest.readText().replaceFirst("{", """{"development":{"allow_modification":false},"""))
        assertTrue(call("discover", "").getValue("targets").jsonArray.isEmpty())
        val export = call("discover", """"scope":"export"""").getValue("targets").jsonArray.single().jsonObject
        assertEquals(setOf("app_id", "version", "name", "kind", "editable"), export.keys)
        assertEquals(JsonPrimitive(false), export["editable"])
        assertEquals(JsonPrimitive("installed"), export["kind"])
    }

    @Test fun humanDraftSelectionRequiresAStableTargetAndApprovalByTheHost() = runBlocking {
        val ws = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { null })
        val first = ws.create("记账本", ExtensionType.MINI_APP)
        val second = ws.create("记账本", ExtensionType.TOOL)
        val assistant = Uuid.random()
        var grant = DevGrant(assistant, true, 1)
        fun session() = checkNotNull(ExtensionDevTools.beginWithWorkspace(
            ws, DevTurn(assistant, Uuid.random(), "host", DevRequest(DevOrigin.USER_CHAT, grant)), { grant },
        ) { DevEnvironment(assistant, assistant, false, false, true, true) })
        val a = session()
        val b = session()
        val tracker = ActivityTracker("host")
        suspend fun call(client: ExtensionDevTools, op: String, args: String) =
            handleDevCall(client, UIMessagePart.ToolCall(Uuid.random().toString(), "ext_dev",
                """{"op":"$op","args":{$args}}"""), false, tracker).content.jsonObject

        val collision = call(a, "open", """"name":"记账本","type":"mini_app"""")
        assertEquals(JsonPrimitive("AMBIGUOUS_TARGET"), collision["code"])
        assertEquals(JsonPrimitive("discover"), collision["next"])
        val targets = call(a, "discover", """"name":"记账"""").getValue("targets").jsonArray
        assertEquals(setOf(first.id, second.id).map { JsonPrimitive(it) }.toSet(),
            targets.map { it.jsonObject.getValue("draft") }.toSet())
        assertTrue(targets.all { it.jsonObject.keys == setOf("name", "type", "app_id", "version", "draft",
            "owned", "kind", "editable", "stale") })
        assertTrue(ws.requests.value.isEmpty())
        val ref = """"draft":"${first.id}""""
        val app = """"app_id":"${first.meta.appId}""""
        val pending = call(a, "open", app)
        assertEquals(JsonPrimitive("TAKEOVER_REQUIRED"), pending["code"])
        assertEquals(JsonPrimitive("pending"), pending["status"])
        assertEquals(JsonPrimitive("wait_for_user"), pending["next"])
        val request = ws.requests.value.getValue(first.id)
        assertEquals(JsonPrimitive(request.requestId), pending["request_id"])
        // 同一主助手的其他会话共享同一个待决接管请求（归属助手级，2026-12-26 仓库决定）。
        val shared = call(b, "open", ref)
        assertEquals(JsonPrimitive("TAKEOVER_REQUIRED"), shared["code"])
        assertEquals(JsonPrimitive(request.requestId), shared["request_id"])
        val poll = """"request_id":"${request.requestId}""""
        assertEquals(JsonPrimitive("pending"), call(a, "status", poll)["state"])
        assertEquals(JsonPrimitive("pending"), call(b, "status", poll)["state"])
        assertTrue(ws.decide(request, false) { 1L })
        assertEquals(JsonPrimitive("declined"), call(a, "status", poll)["state"])
        assertEquals(JsonPrimitive("DENIED"), call(a, "status", ref)["code"])
        assertEquals(JsonPrimitive("TAKEOVER_REQUIRED"), call(b, "open", ref)["code"])
        assertTrue(ws.decide(ws.requests.value.getValue(first.id), true) { 1L })
        assertEquals(JsonPrimitive(first.id), call(b, "open", app)["draft"])
        assertEquals(JsonPrimitive(1), call(a, "status", ref)["rev"])
        assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), call(a, "discover", """"assistant":"other"""")["code"])
        grant = DevGrant(assistant, false, 2)
        assertEquals(JsonPrimitive("DENIED"), call(b, "discover", "")["code"])
    }
}
