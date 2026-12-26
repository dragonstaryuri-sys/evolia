package me.rerere.rikkahub.data.extensions

import java.io.File
import java.util.Base64
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.search.SearchServiceOptions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionPackageExportTest {
    @get:Rule val temp = TemporaryFolder()
    private val marker = "SYNTHETIC-private-marker-c4c98"
    private fun source(): File {
        val root = temp.newFolder()
        ExtensionTemplates.scaffold("Test", "sample.ledger", "mini_app", "mixed_miniapp").forEach { (path, content) ->
            File(root, path).apply { parentFile!!.mkdirs() }.writeText(content)
        }
        return root
    }

    @Test fun filteredDependenciesBlockOutputUntilRelocatedWithoutExportingPrivateFiles() = runBlocking {
        val root = source()
        val manifest = ZipPackageReader().parseManifestFromDirectory(root)
        val filtered = File(root, "web/data/chart.js").apply { parentFile!!.mkdirs(); writeText("draw()") }
        val html = File(root, "web/index.html")
        val archive = temp.newFile()
        for (page in listOf("""<script src="data/chart.js"></script>""", """<style>@import 'data/chart.js';</style>""")) {
            html.writeText(page)
            val failure = runCatching { ExtensionPackageExport.write(root, archive, manifest, true, emptySet()) }
            assertTrue(failure.exceptionOrNull() is ExtensionPackageExport.MissingAsset)
            assertFalse(archive.exists())
        }
        filtered.copyTo(File(root, "web/chart.js"))
        html.writeText("""<script src="chart.js"></script>""")
        ExtensionPackageExport.write(root, archive, manifest, true, emptySet())
        val installed = temp.newFolder()
        ZipPackageReader().extractTo(archive, installed)
        assertFalse(File(installed, "web/data/chart.js").exists())
        assertEquals("draw()", File(installed, "web/chart.js").readText())
    }

    @Test fun flagsChangeOnlyInExportAndSensitiveTreesAreExcluded() = runBlocking {
        val dir = source()
        val original = File(dir, "manifest.json").readText()
        val manifest = ZipPackageReader().parseManifestFromDirectory(dir)
        val binary = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0, 1, 2)
        File(dir, "web/icon.png").writeBytes(binary)
        for (path in listOf("workspace.json", "tests/case.json", "data/items.json", "temp/test.js",
            "secrets/key.txt", "logs/trace.txt", "storage.json", "credentials.json", ".env", "user_data.json")) {
            File(dir, path).apply { parentFile!!.mkdirs() }.writeText(marker)
        }
        for (allow in listOf(false, true)) {
            val zip = temp.newFile()
            ExtensionPackageExport.write(dir, zip, manifest, allow, setOf(marker))
            ZipFile(zip).use { archive ->
                val entries = archive.entries().asSequence().toList()
                assertEquals(setOf("manifest.json", "web/index.html", "tools/my_tool.js", "web/icon.png", "README.md"),
                    entries.map { it.name }.toSet())
                entries.forEach { entry ->
                    val bytes = archive.getInputStream(entry).use { it.readBytes() }
                    assertFalse(bytes.decodeToString().contains(marker))
                    if (entry.name == "web/icon.png") assertArrayEquals(binary, bytes)
                }
            }
            val restored = ZipPackageReader().extractTo(zip, temp.newFolder())
            assertEquals(allow, restored.manifest.isModificationAllowed)
            assertEquals(original, File(dir, "manifest.json").readText())
        }
    }

    @Test fun knownSecretOrCredentialLiteralInCodeLeavesNoPackage() = runBlocking {
        val root = source()
        val original = ZipPackageReader().parseManifestFromDirectory(root)
        for (value in listOf(marker, "Bearer aabbccddeeff112233", "apiKey = 'abc123test'", "-----BEGIN PRIVATE KEY-----")) {
            File(root, "tools/my_tool.js").writeText("// $value")
            val file = temp.newFile()
            val failure = runCatching { ExtensionPackageExport.write(root, file, original, true, setOf(marker)) }
            assertTrue(failure.isFailure)
            assertFalse(file.exists())
            assertFalse(failure.exceptionOrNull().toString().contains(value))
        }
    }

    @Test fun searchMcpAndCustomCredentialsAreCollectedWithoutOrdinaryHeaders() {
        val settings = Settings(
            providers = listOf(ProviderSetting.OpenAI(
                apiKey = "provider-fixture",
                models = listOf(Model(customHeaders = listOf(CustomHeader("X-Site", "model-fixture")))),
            )),
            assistants = listOf(Assistant(
                customHeaders = listOf(CustomHeader("Authorization", "Bearer assistant-fixture")),
                customBodies = listOf(CustomBody("client_secret", JsonPrimitive("body-fixture"))),
            )),
            searchServices = listOf(
                SearchServiceOptions.TavilyOptions(apiKey = "search-fixture"),
                SearchServiceOptions.SearXNGOptions(password = "search-password"),
            ),
            mcpServers = listOf(McpServerConfig.StreamableHTTPServer(
                url = "https://local.invalid/path?api_key=url-fixture&lang=english",
                commonOptions = McpCommonOptions(headers = listOf(
                    "X-Custom" to "mcp-fixture",
                    "Cookie" to "sid=cookie-fixture",
                    "Content-Type" to "application/json",
                )),
            )),
        )
        val markers = ExtensionPackageExport.sensitiveValues(settings)
        assertTrue(markers.containsAll(listOf("provider-fixture", "model-fixture", "assistant-fixture",
            "body-fixture", "search-fixture", "search-password", "url-fixture", "mcp-fixture", "cookie-fixture")))
        assertFalse("application/json" in markers)
        assertFalse("english" in markers)
    }

    @Test fun rejectsMarkersInBinaryAssetsEmbeddedResourcesAndFilenamesButPreservesNormalAssets() = runBlocking {
        val dir = source()
        val manifest = ZipPackageReader().parseManifestFromDirectory(dir)
        val encoded = Base64.getEncoder().encodeToString("prefix-123$marker-suffix".encodeToByteArray())
        val asset = File(dir, "web/icon.png")
        val binary = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        for ((name, bytes) in listOf(
            "web/banner.png" to binary + marker.encodeToByteArray(),
            "web/embedded.css" to "url(data:image/png;base64,$encoded)".encodeToByteArray(),
            "web/style.css" to "/* https://local.invalid?access_token=secret-fixture */".encodeToByteArray(),
            "web/$marker.txt" to "ordinary text".encodeToByteArray(),
        )) {
            val file = File(dir, name).apply { writeBytes(bytes) }
            val output = temp.newFile()
            val failure = runCatching { ExtensionPackageExport.write(dir, output, manifest, true, setOf(marker)) }
            assertTrue(failure.isFailure)
            assertFalse(output.exists())
            assertFalse(failure.exceptionOrNull().toString().contains(marker))
            assertTrue(file.delete())
        }
        asset.writeBytes(binary)
        File(dir, "web/palette.json").writeText("""{"description":"Basic extension","media":"application/json"}""")
        val files = ExtensionPackageExport.publishable(packageTree(dir), manifest)
        assertEquals(listOf("web/icon.png", "web/palette.json"), ExtensionPackageExport.reviewAssets(files))
        val safe = temp.newFile()
        ExtensionPackageExport.write(dir, safe, manifest, true, setOf(marker, "x"))
        assertTrue(safe.length() > 0L)
    }
}
