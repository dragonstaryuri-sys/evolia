package me.rerere.rikkahub.data.extensions

import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.components.ui.rememberAppToasterState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.extension.DevelopmentReviewDialog
import me.rerere.rikkahub.ui.pages.extension.ExtensionDataUpgradeDialog
import me.rerere.rikkahub.ui.pages.extension.PendingDataUpgrade
import me.rerere.rikkahub.ui.pages.miniapp.MiniAppPage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

internal fun AccessibilityNodeInfo.reviewNodes(): List<AccessibilityNodeInfo> {
    val nodes = mutableListOf(this)
    var index = 0
    while (index < nodes.size && nodes.size < 200) {
        val parent = nodes[index++]
        for (i in 0 until parent.childCount) parent.getChild(i)?.let { nodes.add(it) }
    }
    return nodes
}

internal suspend fun clickReviewAction(text: String, requiredLabel: String? = null) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val host = instrumentation.targetContext
    val automation = instrumentation.uiAutomation
    var screen = ""
    withTimeoutOrNull(12_000) {
        while (isActive) {
            val root = automation.rootInActiveWindow
            if (root != null && root.packageName == host.packageName) {
                val nodes = root.reviewNodes()
                screen = "${root.className} (${nodes.size})"
                if (requiredLabel != null && nodes.none { it.text?.toString()?.trim() == requiredLabel }) {
                    delay(100)
                    continue
                }
                for (node in nodes) {
                    if (!node.text?.toString()?.trim().equals(text, true)) continue
                    var current: AccessibilityNodeInfo? = node
                    while (current != null) {
                        if (current.isClickable && current.isEnabled) {
                            if (text == host.getString(R.string.extension_dev_end_preview)) {
                                // A semantic click also works underneath the status bar. Reproduce
                                // a finger tap so an obscured button cannot pass this regression.
                                val rect = Rect().also(current::getBoundsInScreen)
                                if (rect.isEmpty) break
                                val start = SystemClock.uptimeMillis()
                                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                                    val tap = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                                        rect.exactCenterX(), rect.exactCenterY(), 0).apply {
                                        source = InputDevice.SOURCE_TOUCHSCREEN
                                    }
                                    try { check(automation.injectInputEvent(tap, true)) }
                                    finally { tap.recycle() }
                                }
                                return@withTimeoutOrNull true
                            }
                            if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@withTimeoutOrNull true
                        }
                        current = current.parent
                    }
                }
            } else screen = root?.packageName.toString()
            delay(200)
        }
        false
    } ?: error("Missing action $text on $screen")
}

internal fun findAppWebView(view: View): WebView? {
    if (view is WebView) return view
    if (view is ViewGroup) for (i in 0 until view.childCount) {
        findAppWebView(view.getChildAt(i))?.let { return it }
    }
    return null
}

/** This opt-in test drives the real composables on a disposable host, with a synthetic conversation. */
class DevelopmentReviewUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = instrumentation.targetContext

    @Test fun destructiveReinstallRequiresExpansionAndASeparateConfirmation() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("reviewUi") == "true")
        val activity = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as RouteActivity
        try {
            val identity = UpgradeIdentity("fixture", "Fixture", "2.0", "1.0", 5L, "old", "new", null, 2, 3L)
            val delivered = CompletableDeferred<DataUpgradeApproval>()
            val request = PendingDataUpgrade(DataUpgradeReview(identity, null, emptyList())) { delivered.complete(it) }
            val installer = GlobalContext.get().get<ExtensionInstaller>()
            withContext(Dispatchers.Main) {
                activity.setContent { ExtensionDataUpgradeDialog(request, installer) {} }
            }
            val advanced = host.getString(R.string.extension_show_advanced)
            val danger = host.getString(R.string.extension_reinstall_choose)
            val confirm = host.getString(R.string.extension_reinstall_confirm)
            suspend fun checkScreen(present: String, absent: String) {
                var labels = emptyList<String>()
                withTimeoutOrNull(8000) {
                    while (isActive) {
                        val automation = instrumentation.uiAutomation
                        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
                        labels = automation.rootInActiveWindow?.reviewNodes().orEmpty()
                            .filter { it.isVisibleToUser }.mapNotNull { it.text?.toString()?.trim() }
                        if (present in labels) {
                            assertFalse(absent in labels)
                            return@withTimeoutOrNull true
                        }
                        delay(100)
                    }
                    false
                } ?: error("Missing $present in $labels")
            }
            checkScreen(advanced, danger)
            clickReviewAction(advanced)
            checkScreen(danger, confirm)
            clickReviewAction(host.getString(R.string.extension_hide_advanced))
            checkScreen(advanced, danger)
            clickReviewAction(advanced)
            clickReviewAction(danger)
            checkScreen(host.getString(R.string.extension_reinstall_impact), danger)
            assertFalse(delivered.isCompleted)
            clickReviewAction(confirm)
            assertTrue(withTimeout(3000) { delivered.await() }.clearing)
        } finally {
            withContext(Dispatchers.Main) { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    @Test fun offlinePreviewInstallLaunchAndDeclineExport() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("reviewUi") == "true")
        assumeTrue(Build.VERSION.SDK_INT >= 36)
        val koin = GlobalContext.get()
        val store = koin.get<SettingsStore>()
        val access = store.extensionDevAccess
        val workspace = koin.get<ExtensionCreator>().workspace
        val installer = koin.get<ExtensionInstaller>()
        val grant = withTimeout(5000) { access.grant.first { it.mainId != null } }
        check(!grant.enabled)
        val main = checkNotNull(grant.mainId)
        val conversation = Uuid.random()
        val owner = WorkspaceOwner(main.toString(), conversation.toString())
        val activity = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as RouteActivity
        var cleanup: String? = null
        var draft: String? = null
        try {
            access.setEnabled(main, grant.epoch, true)
            val active = access.grant.value
            check(active.enabled)
            fun actor() = WorkspaceRequest(owner, "review", UUID.randomUUID().toString(), active.epoch) {
                access.grant.value == active
            }
            val feedback = CompletableDeferred<String>()
            suspend fun showChat() = withContext(Dispatchers.Main) {
                activity.setContent {
                    CompositionLocalProvider(LocalToaster provides rememberAppToasterState()) {
                        DevelopmentReviewDialog(conversation, onFeedback = { feedback.complete(it) }) { recipient, epoch ->
                            recipient == owner && epoch == active.epoch && access.grant.value == active
                        }
                    }
                }
            }
            showChat()
            val item = workspace.create("ReviewDemo", "mini_app", agent = actor())
            val id = item.id
            draft = id
            val appId = checkNotNull(item.meta.appId)
            cleanup = appId
            suspend fun waitFor(state: String) {
                withTimeout(12_000) {
                    while (workspace.lastReview(id, actor())?.state != state) delay(150)
                }
            }
            // Preview decisions belong to the disposable page only. The page must see false then true
            // before it asks the host to close. It never gets an installation approval or a test credit.
            val original = workspace.read(id, "manifest.json", actor()).text
            val promptManifest = JsonObject(Json.parseToJsonElement(original).jsonObject +
                ("permissions" to Json.parseToJsonElement("""["ui.dialog"]""")))
            val promptRev = workspace.write(id, "manifest.json", promptManifest.toString(), 1, actor()).rev
            val dialog = workspace.write(id, "web/index.html", """
                <!DOCTYPE html><html><body><script>
                  (async () => {
                    if (await Evolia.ui.dialog({title:'CancelDemo', message:'A', confirmText:'Spoof'})) return;
                    if (await Evolia.ui.dialog({title:'AcceptDemo', message:'B'})) await Evolia.navigation.close();
                  })();
                </script></body></html>
            """.trimIndent(), promptRev, actor())
            val trial = workspace.checkCandidate(id, dialog.rev, actor())
            assertTrue(trial.issues.toString(), trial.level in setOf(CheckLevel.PASS, CheckLevel.WARN))
            delay(1200)
            workspace.requestReview(id, dialog.rev, null, actor())
            clickReviewAction(host.getString(R.string.extension_cd_preview))
            suspend fun choose(marker: String, button: Int) {
                withTimeout(12_000) {
                    while (isActive) {
                        val root = instrumentation.uiAutomation.rootInActiveWindow
                        if (root != null && root.packageName == host.packageName &&
                            root.findAccessibilityNodeInfosByText(marker).isNotEmpty() &&
                            root.findAccessibilityNodeInfosByText(host.getString(R.string.extension_draft_dialog_title)).isNotEmpty()) {
                            assertTrue(root.findAccessibilityNodeInfosByText("Spoof").isEmpty())
                            break
                        }
                        delay(150)
                    }
                }
                clickReviewAction(host.getString(button))
            }
            choose("CancelDemo", android.R.string.cancel)
            choose("AcceptDemo", android.R.string.ok)
            waitFor("viewed")
            assertFalse(workspace.status(id, actor()).tests?.complete == true)
            val start = workspace.write(id, "manifest.json", original, dialog.rev, actor()).rev
            // A08. Preview the first revision, then replay exactly the same entries after adding a filter.
            val entries = Json.parseToJsonElement("""[
                {"action":"input","selector":"#amount","value":"12.50"},
                {"action":"click","selector":"#add"},
                {"action":"select","selector":"#category","value":"B"},
                {"action":"input","selector":"#amount","value":"7.50"},
                {"action":"click","selector":"#add"},
                {"action":"assert","selector":"#total","equals":"20.00"}
            ]""").jsonArray
            val filters = Json.parseToJsonElement("""[
                {"action":"select","selector":"#filter","value":"A"},
                {"action":"assert","selector":"#total","equals":"12.50"},
                {"action":"select","selector":"#filter","value":"all"},
                {"action":"assert","selector":"#total","equals":"20.00"}
            ]""").jsonArray
            val filter = """<select id="filter"><option>all</option><option>A</option></select>"""
            suspend fun revision(base: Long, filtered: Boolean): WorkspaceReview {
                val html = """
                    <!DOCTYPE html><html><body><h1>ReviewDemo</h1>
                    <input id="amount" type="number">
                    <select id="category"><option>A</option><option>B</option></select>
                    <button id="add">+</button><span id="total">0</span>
                    ${if (filtered) filter else ""}
                    <script>
                      const el = id => document.getElementById(id);
                      const rows = [];
                      function render() {
                        const choice = ${if (filtered) "el('filter').value" else "'all'"};
                        el('total').textContent = rows.filter(r => choice === 'all' || r.kind === choice)
                          .reduce((n, r) => n + r.amount, 0).toFixed(2);
                      }
                      el('add').onclick = () => {
                        rows.push({kind: el('category').value, amount: Number(el('amount').value)});
                        render();
                      };
                      ${if (filtered) "el('filter').onchange = render;" else ""}
                    </script></body></html>
                """.trimIndent()
                val rev = workspace.write(id, "web/index.html", html, base, actor()).rev
                val result = workspace.checkCandidate(id, rev, actor())
                assertEquals(CheckLevel.PASS, result.level)
                val steps = if (filtered) JsonArray(entries + filters) else entries
                val run = coroutineScope {
                    val testing = async { workspace.testTool(id, rev, null, null, actor(), steps) }
                    val automation = instrumentation.uiAutomation
                    val notice = host.getString(R.string.extension_dev_test_running)
                    val stop = host.getString(R.string.extension_dev_stop_page_test)
                    var seen = false
                    while (testing.isActive) {
                        val root = automation.rootInActiveWindow
                        if (root != null && root.findAccessibilityNodeInfosByText(notice).any { it.isVisibleToUser } &&
                            root.findAccessibilityNodeInfosByText(stop).any { it.isVisibleToUser }) {
                            seen = true
                            break
                        }
                        delay(50)
                    }
                    testing.await().also { assertTrue("Missing test warning or stop action", seen) }
                }
                assertEquals(run.toString(), "PASS", run.result)
                val totals = run.cases.filter { it.action == "assert" }.map { it.actual }
                assertEquals(if (filtered) listOf("20.00", "12.50", "20.00") else listOf("20.00"), totals)
                val preview = workspace.requestReview(id, rev, null, actor())
                clickReviewAction(host.getString(R.string.extension_cd_preview))
                clickReviewAction(host.getString(R.string.extension_preview_chat))
                clickReviewAction(host.getString(R.string.extension_preview_resume),
                    host.getString(R.string.extension_preview_running, rev))
                assertEquals("pending", workspace.lastReview(id, actor())?.state)
                clickReviewAction(host.getString(R.string.extension_dev_end_preview))
                waitFor("viewed")
                return preview
            }
            delay(1200)
            val initial = revision(start, false)
            assertTrue(workspace.canGiveFeedback(initial) { true })
            assertFalse(workspace.canGiveFeedback(initial) { false })
            assertFalse(feedback.isCompleted)
            clickReviewAction(host.getString(R.string.extension_feedback_action))
            assertEquals(host.getString(R.string.extension_feedback_prefix, initial.index.rev,
                initial.index.id.take(12)), withTimeout(5000) { feedback.await() })
            val revised = revision(initial.index.rev, true)
            assertFalse(workspace.canGiveFeedback(initial) { true })
            assertTrue(workspace.canGiveFeedback(revised) { true })
            assertNotEquals(initial.index.id, revised.index.id)
            assertEquals(WorkspaceError.DENIED,
                (runCatching { workspace.preview(initial) { true } }.exceptionOrNull() as? WorkspaceException)?.code)
            workspace.requestReview(id, revised.index.rev, revised.index.id, actor())
            clickReviewAction(host.getString(R.string.extension_action_install))
            waitFor("installed")
            assertEquals("NOT_SELECTED", workspace.lastReview(id, actor())?.availability)
            withContext(Dispatchers.Main) {
                activity.setContent {
                    val nav = rememberNavController()
                    CompositionLocalProvider(LocalNavController provides nav) { MiniAppPage(appId, nav) }
                }
            }
            withTimeout(10_000) {
                while (true) {
                    val value = CompletableDeferred<String>()
                    withContext(Dispatchers.Main) {
                        findAppWebView(activity.window.decorView)?.evaluateJavascript("document.querySelector('h1')?.textContent") {
                            value.complete(it)
                        } ?: value.complete("")
                    }
                    if (value.await() == "\"ReviewDemo\"") break
                    delay(150)
                }
            }
            showChat()
            val export = workspace.exportRequest(appId, item.meta.version, actor(), true).first
            clickReviewAction(host.getString(R.string.cancel))
            withTimeout(5000) { workspace.exports.first { owner !in it } }
            val answer = workspace.exportRequest(appId, item.meta.version, actor(), false)
            assertEquals(export.id, answer.first.id)
            assertEquals("declined", answer.second)
        } finally {
            access.setEnabled(main, access.grant.value.epoch, false)
            withContext(Dispatchers.Main) { activity.finish() }
            instrumentation.waitForIdleSync()
            cleanup?.let { id ->
                val registry = koin.get<ExtensionRegistry>()
                registry.getInstalled(id)?.let { installer.uninstall(it.appId) }
            }
            draft?.let { id -> workspace.list().firstOrNull { it.draftId == id }?.let { workspace.deleteDraft(id, it.rev) } }
        }
    }
}
