package me.rerere.rikkahub.data.extensions

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MigrationReadbackTest {
    @get:Rule val temp = TemporaryFolder()
    private val script = "function verifyMigrated(collection, id, data) { return true; }"

    @Test fun onlyAnExecutableImportInTheTargetPageCounts() {
        val dir = temp.newFolder()
        val page = File(dir, "web/index.html")
        page.parentFile!!.mkdirs()
        File(page.parentFile, "readback.js").writeText(script)
        val manifest = ExtensionManifest(frontend = ManifestFrontend("web/index.html"),
            permissions = listOf(ExtensionPermissions.STORAGE_READ))
        fun reader(markup: String): MigrationReadback? {
            page.writeText(markup)
            return MigrationReadback.from(dir, manifest, packageTree(dir))
        }
        val ref = """<script src="./readback.js"></script>"""
        assertNotNull(reader(ref))
        assertNull(MigrationReadback.from(dir, manifest.copy(permissions = emptyList()), packageTree(dir)))
        for (html in listOf(
            "<!--$ref-->", "<template>$ref</template>", "<noscript>$ref</noscript>",
            ref.replace("src", "data-src"), ref.replace("readback", "ReadBack"),
            ref.replace("src", "type='application/json' src"), ref.replace("src", "nomodule src"),
        )) assertNull(html, reader(html))
    }

    @Test fun toolReaderRequiresOneUnambiguousPermissionedEntry() {
        val dir = temp.newFolder()
        val a = ManifestTool(entry = "a.js", permissions = listOf(ExtensionPermissions.STORAGE_READ))
        val b = a.copy(entry = "b.js")
        for (tool in listOf(a, b)) File(dir, tool.entry).writeText(script)
        fun reader(vararg tools: ManifestTool) = MigrationReadback.from(dir,
            ExtensionManifest(tools = tools.toList()), packageTree(dir))
        assertNotNull(reader(a))
        assertNull(reader(a.copy(permissions = emptyList())))
        assertNull(reader(a, b))
    }
}
