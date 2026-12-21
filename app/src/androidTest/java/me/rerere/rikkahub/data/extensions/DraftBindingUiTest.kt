package me.rerere.rikkahub.data.extensions

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.core.data.model.Conversation
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.components.ui.rememberAppToasterState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.extension.ExtensionCreatorPage
import me.rerere.rikkahub.ui.pages.extension.ExtensionWorkshopPage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** A disposable host. Exercise the editor while the development switch is off. */
class DraftBindingUiTest {
    @Test fun renameDeleteCancelThenReleaseWithoutEditingTheDraft() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bindingUi") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = instrumentation.targetContext
        val koin = GlobalContext.get()
        val store = koin.get<SettingsStore>()
        val chats = koin.get<ConversationRepository>()
        val creator = koin.get<ExtensionCreator>()
        val ws = creator.workspace
        val registry = koin.get<ExtensionRegistry>()
        val grant = withTimeout(5000) { store.extensionDevAccess.grant.first { it.mainId != null } }
        check(!grant.enabled)
        val main = checkNotNull(grant.mainId)
        val name = store.settingsFlow.value.assistants.single { it.id == main }.name.ifBlank {
            host.getString(R.string.workspace_owner_fallback, main.toString().take(8))
        }
        val chat = Conversation(assistantId = main, title = "Draft fixture", messageNodes = emptyList())
        val owner = WorkspaceOwner(main.toString(), chat.id.toString())
        val activity = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as RouteActivity
        val draft = ws.create("Ledger", "tool", agent = WorkspaceRequest(owner, "fixture", "open", 1) { true })
        suspend fun waitForLabel(label: String) {
            val found = withTimeoutOrNull(10_000) {
                while (instrumentation.uiAutomation.rootInActiveWindow?.reviewNodes()?.none {
                        it.text?.toString() == label
                    } != false) delay(100)
                true
            }
            assertEquals("Missing label: $label", true, found)
        }
        val validateInstall = host.getString(R.string.extension_btn_validate_install)
        val release = host.getString(R.string.workspace_release)
        val info = host.getString(R.string.workspace_release_info)
        try {
            chats.insertConversation(chat)
            withContext(Dispatchers.Main) {
                activity.setContent {
                    val nav = rememberNavController()
                    CompositionLocalProvider(LocalNavController provides nav, LocalToaster provides rememberAppToasterState()) {
                        NavHost(nav, startDestination = Screen.ExtensionCreator(draft.id)) {
                            composable<Screen.ExtensionCreator> { ExtensionCreatorPage(draft.id, nav) }
                            composable<Screen.ExtensionWorkshop> { ExtensionWorkshopPage(nav) }
                        }
                    }
                }
            }
            val original = host.getString(R.string.workspace_bound, name, chat.title)
            clickReviewAction(validateInstall, original)
            clickReviewAction(host.getString(R.string.extension_btn_got_it), host.getString(R.string.extension_dev_review_required))
            assertEquals(owner, ws.observeBinding(draft.id).first()?.owner)
            val renamed = chat.copy(title = "Renamed")
            chats.updateConversation(renamed)
            waitForLabel(host.getString(R.string.workspace_bound, name, renamed.title))
            chats.deleteConversation(renamed, deleteFiles = false)
            // The confirmation repeats both the deleted-chat label and the action. Require
            // an editor-only control before clicking, even during the previous dialog's dismissal.
            suspend fun openConfirmation() {
                waitForLabel(host.getString(R.string.workspace_chat_deleted, name))
                clickReviewAction(release, validateInstall)
                waitForLabel(info)
            }
            openConfirmation()
            clickReviewAction(host.getString(R.string.cancel), info)
            assertEquals(owner, ws.observeBinding(draft.id).first()?.owner)
            openConfirmation()
            // Restoring the conversation cancels even a visible release confirmation.
            chats.insertConversation(chat)
            waitForLabel(original)
            assertEquals(owner, ws.observeBinding(draft.id).first()?.owner)
            chats.deleteConversation(chat, deleteFiles = false)
            openConfirmation()
            clickReviewAction(release, info)
            waitForLabel(host.getString(R.string.workspace_unbound))
            assertNull(ws.observeBinding(draft.id).first())
            assertEquals(draft, ws.open(draft.id))
            val result = creator.validate(draft.id, draft.rev, forInstall = true)
            assertTrue(result.errors.isEmpty())
            clickReviewAction(validateInstall, host.getString(R.string.workspace_unbound))
            if (result.warnings.isNotEmpty()) {
                clickReviewAction(host.getString(R.string.extension_install_anyway))
            }
            clickReviewAction(host.getString(R.string.extension_action_install), host.getString(R.string.extension_info_permissions))
            withTimeout(10_000) {
                registry.installedExtensions.first { entries -> entries.any { it.appId == draft.meta.appId } }
            }
            waitForLabel(host.getString(R.string.extension_tab_installed))
            assertFalse(ws.list().any { it.draftId == draft.id })
        } finally {
            withContext(Dispatchers.Main) { activity.finish() }
            instrumentation.waitForIdleSync()
            registry.getInstalled(checkNotNull(draft.meta.appId))?.let { koin.get<ExtensionInstaller>().uninstall(it.appId) }
            chats.deleteConversation(chat, deleteFiles = false)
            if (ws.list().any { it.draftId == draft.id }) ws.deleteDraft(draft.id, draft.rev)
        }
        Unit
    }
}
