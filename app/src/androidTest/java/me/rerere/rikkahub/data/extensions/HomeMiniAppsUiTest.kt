package me.rerere.rikkahub.data.extensions

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.datastore.SettingsStore
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Only on an empty, disposable fixture. Never uses a model or a saved conversation. */
class HomeMiniAppsUiTest {
    @Test fun launchFromHomePullDownAndReturnWithoutEnablingTools() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shortcutUi") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = instrumentation.targetContext
        val koin = GlobalContext.get()
        val store = koin.get<SettingsStore>()
        val repo = koin.get<ExtensionRepository>()
        val installer = koin.get<ExtensionInstaller>()
        withTimeout(10000) { store.settingsFlow.first { !it.init } }
        val grant = withTimeout(5000) { store.extensionDevAccess.grant.first { it.mainId != null } }
        check(repo.observeSettledExtensions().first().isEmpty())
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
        // Home 列表顶部下滑：拉出小应用面板（与真实手指一致的触摸注入）
        suspend fun pullDownToReveal() {
            val metrics = host.resources.displayMetrics
            val x = metrics.widthPixels / 2f
            val startY = metrics.heightPixels / 4f
            val endY = metrics.heightPixels * 0.75f
            val downTime = SystemClock.uptimeMillis()
            fun motion(action: Int, y: Float, time: Long): MotionEvent =
                MotionEvent.obtain(downTime, time, action, x, y, 0)
            check(automation.injectInputEvent(motion(MotionEvent.ACTION_DOWN, startY, downTime), true))
            val steps = 12
            for (i in 1..steps) {
                val y = startY + (endY - startY) * i / steps
                check(automation.injectInputEvent(motion(MotionEvent.ACTION_MOVE, y, downTime + i * 24L), true))
                delay(16)
            }
            check(automation.injectInputEvent(motion(MotionEvent.ACTION_UP, endY, downTime + (steps + 1) * 24L), true))
        }
        var activity: RouteActivity? = null
        try {
            ExtensionTemplates.scaffold(name, id, ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
                .forEach { (path, text) -> File(source, path).apply { parentFile!!.mkdirs() }.writeText(text) }
            installer.installFromDirectory(source)
            val before = store.settingsFlow.value.assistants
            // 无 conversationId：RouteActivity 落在 Home 页；入口默认隐藏，需下拉唤出
            val route = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as RouteActivity
            activity = route
            expect(title, false)
            expect(name, false)
            pullDownToReveal()
            expect(title, true)
            expect(name, true)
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
            expect(title, false)
            expect(name, false)
            assertEquals(before, store.settingsFlow.value.assistants)
            assertEquals(grant, store.extensionDevAccess.grant.value)
            pullDownToReveal()
            expect(title, true)
            expect(name, true)
            repo.setExtensionEnabled(id, false, System.currentTimeMillis())
            expect(name, false)
            repo.setExtensionEnabled(id, true, System.currentTimeMillis())
            expect(name, true)
            installer.uninstall(id)
            expect(name, false)
        } finally {
            withContext(Dispatchers.Main) { activity?.finish() }
            source.deleteRecursively()
        }
    }
}
