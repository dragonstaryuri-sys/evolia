package me.rerere.rikkahub.data.extensions

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ExtensionAssetExportTest {
    @Test fun brokenFilteredPageNeverReachesDestinationAndSafeDependencySurvivesReinstall() = runBlocking(Dispatchers.IO) {
        for (folder in listOf("data", "assets")) withExtensionFixture {
            val source = File(root, "sample")
            val app = "daily.notes"
            ExtensionTemplates.scaffold("Daily", app, ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP)
                .forEach { (path, text) -> File(source,path).apply { parentFile!!.mkdirs() }.writeText(text) }
            File(source, "web/index.html").writeText("""<script src="$folder/chart.js"></script>""")
            val code = "document.title='Chart'"
            File(source, "web/$folder/chart.js").apply { parentFile!!.mkdirs() }.writeText(code)
            installer.installFromDirectory(source)
            val installed = withTimeout(5000) {
                registry.installedExtensions.first { items -> items.any { it.appId == app } }
            }.single { it.appId == app }
            val preflight = runCatching { installer.exportInventory(installed) }
            val archive = File(root, "chart.evolia")
            val export = runCatching {
                installer.export(installed, false, emptySet(), preflight.getOrNull()) { it.copyTo(archive) }
            }
            if (folder == "data") {
                assertTrue(preflight.exceptionOrNull() is ExtensionPackageExport.MissingAsset)
                assertTrue(export.exceptionOrNull() is ExtensionPackageExport.MissingAsset)
                assertFalse(archive.exists())
            } else {
                preflight.getOrThrow()
                export.getOrThrow()
                withExtensionFixture {
                    val restored = installer.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT,
                        review = installer.reviewZip(archive, null, emptyList()))
                    val dir = File(context.filesDir, restored.installPath)
                    assertTrue(File(dir, "web/index.html").readText().contains("assets/chart.js"))
                    assertEquals(code, File(dir, "web/assets/chart.js").readText())
                }
            }
        }
    }
}
