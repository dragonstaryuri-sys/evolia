package me.rerere.rikkahub.data.extensions

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceCandidateTest {
    @get:Rule val temp = TemporaryFolder()
    private val drafts get() = File(temp.root, "drafts")
    private val local get() = File(temp.root, "local")
    private var installed: WorkspaceBase? = null
    private var allowed = true
    private val compiled = mutableListOf<String>()
    private val checker = ExtensionDraftValidator.JsSyntaxChecker { text, file ->
        compiled.add(file)
        if ("broken(" in text) "invalid" else null
    }
    private fun service(syntax: ExtensionDraftValidator.JsSyntaxChecker? = checker) =
        WorkspaceService(drafts, local, { appId -> installed.takeIf { appId == "budget" } }, syntax = syntax)
    private fun actor(call: String = "read", chat: String = "one") =
        WorkspaceRequest(WorkspaceOwner("main", chat), "turn", call, 3) { allowed }
    private suspend fun fails(code: WorkspaceError, block: suspend () -> Any?) {
        try { block(); fail("expected $code") } catch (e: WorkspaceException) { assertEquals(code, e.code) }
    }
    private suspend fun mixed(ws: WorkspaceService) = ws.create("Book", ExtensionType.MINI_APP,
        ExtensionTemplates.TEMPLATE_MIXED, actor("open")).id
    private fun directory(report: CandidateResult) = File(local, "candidates/${report.index.draft}/${report.index.id}")

    @Test fun checkRejectsDuplicateCollectionsAndInvalidVersionBeforeTesting() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        val raw = Json.parseToJsonElement(ws.read(id, "manifest.json").text).jsonObject
        val storage = Json.parseToJsonElement("""{"schema_version":0,"collections":[{"name":"a"},{"name":"a"}]}""")
        ws.write(id, "manifest.json", JsonObject(raw + ("storage" to storage)).toString(), 1, actor("storage"))
        val report = ws.checkCandidate(id, 2, actor())
        assertEquals(CheckLevel.FAIL, report.level)
        assertTrue(report.issues.any { it.detail?.contains("schema_version") == true })
        assertTrue(report.issues.any { it.detail?.contains("DUPLICATE_COLLECTION") == true })
    }

    @Test fun commentsAreInertAndInlineStylesResolveAgainstTheirPage() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        val page = """<!-- <img src=old.png><script src="unused.js"></script> -->
            <div data-src="lazy.png" style="background:url('missing.png')"></div>
            <style>/* url(ignored.png) */ @import 'theme.css';</style>"""
        ws.write(id, "web/index.html", page, 1, actor("page"))
        val issues = ws.checkCandidate(id, 2, actor()).issues.filter { it.code == "MISSING_ASSET" }
        assertEquals(setOf("missing.png", "theme.css"), issues.map { it.detail }.toSet())
        ws.write(id, "web/index.html", "<!-- <img src=\"old.png\"> -->ready", 2, actor("new"))
        assertEquals(CheckLevel.PASS, ws.checkCandidate(id, 3, actor()).level)
    }

    @Test fun linkedStylesheetCannotPassWithMissingRelativeImage() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        ws.write(id, "web/index.html", """<link href="css/style.css?rev=2">""", 1, actor("html"))
        ws.write(id, "web/css/style.css", """body {background:url('../logo.svg')}""", 2, actor("css"))
        val missing = ws.checkCandidate(id, 3, actor())
        assertEquals(CheckLevel.FAIL, missing.level)
        assertTrue(missing.issues.any { it.code == "MISSING_ASSET" && it.path == "web/css/style.css" })
        ws.write(id, "web/logo.svg", "<svg/>", 3, actor("image"))
        assertEquals(CheckLevel.PASS, ws.checkCandidate(id, 4, actor()).level)
    }

    @Test fun mixedCandidateUsesSortedVerifiedFilesAndDoesNotReuseMutableSource() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        val excluded = listOf("test/fixture.json", "logs/run.txt", "backup/main.js", ".env", "credentials.json",
            "data/items.json", "temp/output.txt", "secrets/key.txt", "foo.test.js")
        excluded.forEachIndexed { i, path -> ws.write(id, path, "fixture marker", i + 1L, actor("w$i")) }
        val rev = excluded.size + 1L
        val report = ws.checkCandidate(id, rev, actor())
        assertEquals(CheckLevel.WARN, report.level)
        assertEquals(listOf("frontend", "tool:my_tool"), report.requiredTests)
        assertEquals(CheckLevel.PASS, report.checks["tool:my_tool"])
        assertEquals(CheckLevel.PASS, report.checks["frontend"])
        assertEquals(listOf("README.md", "manifest.json", "tools/my_tool.js", "web/index.html"),
            report.index.files.keys.toList())
        val dir = directory(report)
        assertFalse(File(dir, "files.json").readText().contains("fixture marker"))
        assertFalse(File(dir, "package/workspace.json").exists())
        for ((path, info) in report.index.files) assertEquals(info, File(dir, "package/$path").fileInfo())
        val orig = File(dir, "package/README.md").readText()
        File(drafts, "$id/README.md").writeText("outside")
        assertEquals(orig, File(dir, "package/README.md").readText())
        fails(WorkspaceError.DENIED) { ws.status(id, actor()) }
    }

    @Test fun repeatedCheckReusesVerifiedBytesAndRepairsTamperedCacheOnlyFromCurrentRevision() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        val first = ws.checkCandidate(id, 1, actor())
        assertEquals(CheckLevel.PASS, first.level)
        assertEquals(first, ws.status(id, actor()).checked)
        val source = File(directory(first), "package/tools/my_tool.js")
        assertTrue(source.setWritable(true))
        source.writeText("changed")
        fails(WorkspaceError.CONTENT_CHANGED) { ws.status(id, actor()) }
        val second = ws.checkCandidate(id, 1, actor())
        assertEquals(first.index, second.index)
        assertEquals(first.index.files["tools/my_tool.js"], source.fileInfo())
        ws.write(id, "README.md", "changed", 1, actor("edit"))
        assertNull(ws.status(id, actor()).checked)
        assertFalse(directory(first).exists())
        assertNotEquals(first.index.id, ws.checkCandidate(id, 2, actor()).index.id)
        fails(WorkspaceError.REV_CONFLICT) { ws.checkCandidate(id, 1, actor()) }
    }

    @Test fun missingCompilerIsNotSuccessAndBothHalvesMustPass() = runBlocking {
        val ws = service(null)
        val id = mixed(ws)
        val unavailable = ws.checkCandidate(id, 1, actor())
        assertEquals(CheckLevel.NOT_RUN, unavailable.level)
        assertEquals(CheckLevel.NOT_RUN, unavailable.checks["frontend"])
        assertEquals(CheckLevel.NOT_RUN, unavailable.checks["tool:my_tool"])
        val real = service()
        real.write(id, "tools/my_tool.js", "broken(", 1, actor("tool"))
        real.write(id, "web/index.html", """<img src="lost.png"><script>broken(</script>""", 2, actor("page"))
        val report = real.checkCandidate(id, 3, actor())
        assertEquals(CheckLevel.FAIL, report.checks["frontend"])
        assertEquals(CheckLevel.FAIL, report.checks["tool:my_tool"])
        assertTrue(report.issues.any { it.code == "MISSING_ASSET" && it.detail == "lost.png" })
        real.write(id, "tools/my_tool.js", "({ok:true})", 3, actor("fix"))
        real.write(id, "web/index.html", """<script src="./page.js?v=2"></script>""", 4, actor("fix-page"))
        real.write(id, "web/page.js", "Evolia.storage.list('items')", 5, actor("script"))
        assertEquals(CheckLevel.PASS, real.checkCandidate(id, 6, actor()).level)
    }

    @Test fun mixedToolRulesCoverSharedEntriesAndSchemaEvenWithoutJsSuffix() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        val original = Json.parseToJsonElement(ws.read(id, "manifest.json").text).jsonObject
        val tools = Json.parseToJsonElement("""[
            {"tool_id":"one","entry":"tools/code","name":"One","schema":{"type":"object","properties":{}}},
            {"tool_id":"two","entry":"tools/code","name":"Two"}
        ]""")
        ws.write(id, "manifest.json", JsonObject(original + ("tools" to tools)).toString(), 1, actor("manifest"))
        ws.write(id, "tools/code", "broken(", 2, actor("tool"))
        val report = ws.checkCandidate(id, 3, actor())
        assertEquals(1, compiled.count { it == "tools/code" })
        assertEquals(CheckLevel.FAIL, report.checks["tool:one"])
        assertEquals(CheckLevel.FAIL, report.checks["tool:two"])
        assertTrue(report.issues.any { it.code == "OBJECT_SCHEMA_REQUIRED" && it.detail == "two" })
    }

    @Test fun scannerUsesTheSdkAndPermissionsOfEachEnvironment() = runBlocking {
        val ws = service()
        val id = mixed(ws)
        ws.write(id, "web/index.html", "<script>Evolia.network.get('x');Evolia.ui.toast('x')</script>", 1, actor("html"))
        ws.write(id, "tools/my_tool.js", "evolia.ui.dialog({});evolia.network.get('x')", 2, actor("tool"))
        val result = ws.checkCandidate(id, 3, actor())
        assertEquals(CheckLevel.WARN, result.level)
        assertTrue(result.issues.any { it.code == "UNKNOWN_SDK" && it.detail == "network.get" })
        assertTrue(result.issues.any { it.code == "MISSING_PERMISSION" && it.detail == "network.request" })
        assertTrue(result.issues.any { it.code == "UNKNOWN_SDK" && it.detail == "ui.dialog" })
        assertTrue(result.issues.any { it.code == "MISSING_PERMISSION" && it.detail == "ui.toast" })
    }

    @Test fun inFlightValidationDoesNotBlockAnEditOrPublishAStaleResult() = runBlocking {
        val start = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val ws = service { _, _ -> start.countDown(); check(resume.await(10, TimeUnit.SECONDS)); null }
        val id = mixed(ws)
        val checking = async(Dispatchers.IO) {
            fails(WorkspaceError.REV_CONFLICT) { ws.checkCandidate(id, 1, actor()) }
        }
        assertTrue(start.await(10, TimeUnit.SECONDS))
        try {
            ws.write(id, "README.md", "newer", 1, actor("other"))
            assertTrue(File(local, "candidates/$id").walkTopDown().any { it.name == "files.json" })
        } finally { resume.countDown() }
        checking.await()
        assertNull(ws.status(id, actor()).checked)
        assertFalse(File(local, "candidates/$id").walkTopDown().any { it.name == "files.json" })
    }

    @Test fun revocationDuringCompilationPreventsRecordingTheResult() = runBlocking {
        val ws = service { _, _ -> allowed = false; null }
        val id = mixed(ws)
        fails(WorkspaceError.DENIED) { ws.checkCandidate(id, 1, actor()) }
        allowed = true
        assertNull(ws.status(id, actor()).checked)
    }

    @Test fun changedStorageRequiresHigherVersionInBothEditors() = runBlocking {
        val base = temp.newFolder("installed")
        val template = ExtensionTemplates.scaffold("Ledger", "budget", ExtensionType.MINI_APP,
            ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP)
        template.forEach { (path, body) -> File(base, path).apply { parentFile!!.mkdirs(); writeText(body) } }
        installed = WorkspaceBase(base, "1.0.0", ExtensionType.MINI_APP, "base")
        val ws = service()
        val id = ws.fromInstalled("budget", actor("copy")).id
        val raw = Json.parseToJsonElement(ws.read(id, "manifest.json").text).jsonObject
        fun manifest(version: Int): String {
            val storage = Json.parseToJsonElement("""{"schema_version":$version,"collections":[{"name":"entries"}]}""")
            return JsonObject(raw + ("storage" to storage)).toString()
        }
        ws.write(id, "manifest.json", manifest(1), 1, actor("change"))
        val result = ws.checkCandidate(id, 2, actor())
        assertTrue(result.issues.any { it.code == "SCHEMA_VERSION_INCREMENT_REQUIRED" })
        val manual = ws.validate(id, 2) { _, _ ->
            ExtensionDraftValidator.Result(ExtensionDraftValidator.Level.PASS, emptyList(), emptyList(), "mock")
        }
        assertEquals(ExtensionDraftValidator.Level.FAIL, manual.level)
        assertTrue(manual.errors.any { "SCHEMA_VERSION_INCREMENT_REQUIRED" in it.message })
        ws.write(id, "manifest.json", manifest(2), 2, actor("advance"))
        assertEquals(CheckLevel.PASS, ws.checkCandidate(id, 3, actor()).level)
        assertEquals("SCHEMA_VERSION_DOWNGRADE", ExtensionDataPlan.versionIssue(2 to "same", 1, "same"))
    }

    @Test fun copyingInstalledPackageHonorsModificationFlagAndExistingOwner() = runBlocking {
        val dir = temp.newFolder("installed")
        val files = ExtensionTemplates.scaffold("Base", "budget", "tool", "empty_tool")
        files.forEach { (path, body) ->
            File(dir, path).apply { parentFile!!.mkdirs(); writeText(body) }
        }
        installed = WorkspaceBase(dir, "1.0.0", "tool", "stamp")
        val ws = service()
        val manifest = File(dir, "manifest.json")
        val raw = Json.parseToJsonElement(manifest.readText()).jsonObject
        val development = JsonObject(mapOf("allow_modification" to JsonPrimitive(false)))
        manifest.writeText(JsonObject(raw + ("development" to development)).toString())
        fails(WorkspaceError.BASE_CHANGED) { ws.fromInstalled("budget", actor("no")) }
        assertTrue(ws.list().isEmpty())
        manifest.writeText(files.getValue("manifest.json").lineSequence().filterNot { "schema" in it }.joinToString("\n"))
        val first = ws.fromInstalled("budget", actor("copy"))
        assertEquals(first.id, ws.fromInstalled("budget", actor("copy")).id)
        assertEquals("1.0.1", first.meta.version)
        assertEquals(CheckLevel.PASS, ws.checkCandidate(first.id, 1, actor()).level)
        assertEquals(first.id, ws.fromInstalled("budget", actor("copy", "other")).id)
        fails(WorkspaceError.TAKEOVER_REQUIRED) {
            ws.fromInstalled("budget", WorkspaceRequest(WorkspaceOwner("other", "one"), "turn", "copy2", 3) { allowed })
        }
        ws.write(first.id, "README.md", "new", 1, actor("write"))
        assertEquals(files["README.md"], File(dir, "README.md").readText())
        File(dir, "README.md").writeText("changed")
        fails(WorkspaceError.BASE_CHANGED) { ws.checkCandidate(first.id, 2, actor()) }
    }
}
