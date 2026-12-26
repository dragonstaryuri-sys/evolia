package me.rerere.rikkahub.data.extensions

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.ui.components.ui.rememberAppToasterState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.extension.ExtensionWorkshopPage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Explicitly opted-in, empty disposable installation only. Never select another extension. */
class ExtensionRemovalUiTest {
    @Test fun keepThenReviewDetachedRecordDeletion() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("removalUi") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = instrumentation.targetContext
        val koin = GlobalContext.get()
        val repo = koin.get<ExtensionRepository>()
        val installer = koin.get<ExtensionInstaller>()
        check(repo.observeSettledExtensions().first().isEmpty())
        check(installer.retainedData().first().isEmpty())
        val id = "sample." + UUID.randomUUID().toString().replace("-", "")
        val root = File(host.cacheDir, id)
        val activity = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as RouteActivity
        suspend fun click(resource: Int, screen: Int) =
            clickReviewAction(host.getString(resource), host.getString(screen))
        try {
            val source = File(root, "source")
            ExtensionTemplates.scaffold("Costs", id, ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
                .forEach { (path, text) -> File(source, path).apply { parentFile!!.mkdirs() }.writeText(text) }
            val row = installer.installFromDirectory(source)
            repo.insertMiniAppData(MiniAppDataEntity(appId = id, collection = "costs", recordId = "row",
                data = """{"amount":7}""", createdAt = 1L, updatedAt = 1L))
            check(File(host.filesDir, row.installPath).renameTo(File(root, "removed")))
            withContext(Dispatchers.Main) {
                activity.setContent {
                    val nav = rememberNavController()
                    CompositionLocalProvider(LocalNavController provides nav, LocalToaster provides rememberAppToasterState()) {
                        ExtensionWorkshopPage(nav)
                    }
                }
            }
            clickReviewAction(host.getString(R.string.extension_tab_installed))
            click(R.string.extension_uninstall, R.string.extension_reimport_choose)
            click(R.string.cancel, R.string.extension_uninstall_title)
            click(R.string.extension_uninstall, R.string.extension_reimport_choose)
            assertEquals(row, repo.getExtension(id))
            click(R.string.extension_uninstall, R.string.extension_uninstall_title)
            val retained = withTimeout(5000) { installer.retainedData().first { it.size == 1 }.single() }
            assertEquals(id, retained.appId)
            assertNull(repo.getExtension(id))
            click(R.string.delete, R.string.extension_tab_installed)
            click(R.string.extension_clear_review, R.string.extension_retained_title)
            click(R.string.cancel, R.string.extension_clear_title)
            click(R.string.delete, R.string.extension_tab_installed)
            assertTrue(repo.hasMiniAppData(id))
            click(R.string.extension_clear_review, R.string.extension_retained_title)
            click(R.string.delete, R.string.extension_clear_title)
            withTimeout(5000) { installer.retainedData().first { it.isEmpty() } }
            assertFalse(repo.hasMiniAppData(id))
        } finally {
            withContext(Dispatchers.Main) { activity.finish() }
            root.deleteRecursively()
        }
        Unit
    }
}
