package me.rerere.rikkahub.data.extensions

import android.content.Intent
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.ChatService
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Only on an empty, disposable fixture. Never uses a model or a saved conversation. */
class ChatMiniAppsUiTest {
    @Test fun launchFromChatAndReturnWithoutEnablingTools() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shortcutUi") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = instrumentation.targetContext
        val koin = GlobalContext.get()
        val store = koin.get<SettingsStore>()
        val chat = koin.get<ChatService>()
        val repo = koin.get<ExtensionRepository>()
        val installer = koin.get<ExtensionInstaller>()
        withTimeout(10000) { store.settingsFlow.first { !it.init } }
        val grant = withTimeout(5000) { store.extensionDevAccess.grant.first { it.mainId != null } }
        val assistant = checkNotNull(grant.mainId)
        check(repo.observeSettledExtensions().first().isEmpty())
        val conversation = Uuid.random()
        val id = "sample." + UUID.randomUUID().toString().replace("-", "")
        val source = File(host.cacheDir, id)
        val title = host.getString(R.string.extension_kind_mini_apps)
        val name = "Travel Notes"
        val automation = instrumentation.uiAutomation
        suspend fun expect(text: String, visible: Boolean) {
            withTimeoutOrNull(10000) {
                while (isActive) {
                    if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
                    val root = automation.rootInActiveWindow
                    if (root != null && root.packageName == host.packageName && root.reviewNodes()
                            .any { it.text?.toString()?.trim() == text && it.isVisibleToUser } == visible) {
                        return@withTimeoutOrNull true
                    }
                    delay(100)
                }
                false
            } ?: error("Expected $text visible=$visible")
        }
        var activity: RouteActivity? = null
        chat.addConversationReference(conversation)
        try {
            chat.initializeConversation(conversation, assistant, skipAutoArchive = true, skipMemoryReload = true)
            ExtensionTemplates.scaffold(name, id, ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
                .forEach { (path, text) -> File(source, path).apply { parentFile!!.mkdirs() }.writeText(text) }
            installer.installFromDirectory(source)
            val before = store.settingsFlow.value.assistants
            val route = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("conversationId", conversation.toString())) as RouteActivity
            activity = route
            expect(title, true)
            expect(name, false)
            clickReviewAction(title)
            expect(name, true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            expect(name, false)
            clickReviewAction(title)
            clickReviewAction(name)
            withTimeout(10000) {
                while (true) {
                    val value = CompletableDeferred<String>()
                    withContext(Dispatchers.Main) {
                        findAppWebView(route.window.decorView)?.evaluateJavascript("document.querySelector('h1')?.textContent") {
                            value.complete(it)
                        } ?: value.complete("")
                    }
                    if (value.await() == "\"$name\"") break
                    delay(100)
                }
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            expect(title, true)
            expect(name, false)
            assertEquals(before, store.settingsFlow.value.assistants)
            assertEquals(grant, store.extensionDevAccess.grant.value)
            clickReviewAction(title)
            expect(name, true)
            repo.setExtensionEnabled(id, false, System.currentTimeMillis())
            expect(title, false)
            expect(name, false)
            repo.setExtensionEnabled(id, true, System.currentTimeMillis())
            expect(title, true)
            expect(name, false)
            installer.uninstall(id)
            expect(title, false)
        } finally {
            withContext(Dispatchers.Main) { activity?.finish() }
            chat.removeConversationReference(conversation)
            source.deleteRecursively()
        }
    }
}
