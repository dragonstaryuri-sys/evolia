package me.rerere.rikkahub.phase0

import android.annotation.SuppressLint
import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.webkit.*
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import me.rerere.rikkahub.data.extensions.MiniAppBridgeSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private val runner get() = InstrumentationRegistry.getInstrumentation()
private val args get() = InstrumentationRegistry.getArguments()
private val partition get() = args.getString("partition") ?: "default"
private val pending get() = runner.targetContext.getSharedPreferences("phase0_profiles_$partition", Context.MODE_PRIVATE)

// Separate test runs may use a fresh WebView directory. Reuse the same value across restarts.
private fun selectDirectory() {
    check(partition.matches(Regex("[a-zA-Z0-9_]{1,40}")))
    if (partition != "default") ui { WebView.setDataDirectorySuffix("phase0_$partition") }
    evidence("partition=$partition pid=${Process.myPid()}")
}

private fun <T> ui(block: () -> T): T {
    var result: Result<T>? = null
    runner.runOnMainSync { result = runCatching(block) }
    return checkNotNull(result).getOrThrow()
}

class WebRuntimeTest {
    private val perRunOrigin = args.getString("perRunOrigin") == "true"
    private val origin = if (perRunOrigin) {
        "https://phase0-${UUID.randomUUID()}.invalid"
    } else MiniAppBridgeSession.RESOURCE_ORIGIN
    private val sdk by lazy {
        runner.targetContext.assets.open("evolia/evolia-sdk.js").bufferedReader().use { it.readText() }
    }

    @Test fun profilesAndBridge() {
        selectDirectory()
        val start = SystemClock.elapsedRealtime()
        val memory = Debug.getPss()
        val version = ui { WebView.getCurrentWebViewPackage()?.versionName }
        val profiles = ui { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }
        val inject = ui { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }
        val listen = ui { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) }
        evidence("perRunOrigin=$perRunOrigin webview=$version multiProfile=$profiles docStart=$inject listener=$listen")
        val bridge = inject && listen
        val a = "phase0_${UUID.randomUUID()}"
        val b = "phase0_${UUID.randomUUID()}"
        if (profiles) {
            evidence("knownBefore=${ui { ProfileStore.getInstance().allProfileNames.size }}")
            check(pending.edit().putBoolean(a, true).putBoolean(b, true).commit())
        }
        try {
            if (profiles) {
                val reads = listOf(page(a, bridge), page(b, bridge), page(a, bridge))
                evidence("sameOrigin A/B/A=$reads")
                assertEquals(listOf("empty", "empty", "self"), reads)
            } else {
                assertEquals("skipped", page(null, bridge))
                evidence("basicPage=verified storage=skipped")
            }
            if (bridge) {
                assertEquals("absent", page(if (profiles) a else null, true, trusted = false))
                evidence("sdkReply=verified otherOrigin=absent")
            }
        } finally {
            if (profiles) {
                evidence("knownAfter=${ui { ProfileStore.getInstance().allProfileNames.size }}")
                for (name in listOf(a, b)) {
                    val deleted = ui { runCatching { ProfileStore.getInstance().deleteProfile(name) } }
                    if (deleted.getOrDefault(false)) check(pending.edit().remove(name).commit())
                    evidence("deleteProfile=$deleted")
                }
            }
            evidence("webElapsedMs=${SystemClock.elapsedRealtime() - start} pssKiB=$memory->${Debug.getPss()}")
            // Compare abrupt process exit with a longer-lived process. This is not a production fix.
            if (args.getString("linger") == "true") {
                evidence("lingerMs=12000")
                SystemClock.sleep(12_000)
            }
        }
        assertTrue("Automatic page tests require profiles and both bridge features", profiles && bridge)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun page(profile: String?, bridge: Boolean, trusted: Boolean = true): String {
        val url = if (trusted) "$origin/app/phase0/index.html" else "https://other.invalid/index.html"
        val storage = if (profile != null && trusted) {
            """var prior = localStorage.getItem('marker');
                var state = prior === null ? 'empty' : (prior === '$profile' ? 'self' : 'foreign');
                localStorage.setItem('marker','$profile');"""
        } else "var state = 'skipped';"
        val run = when {
            !trusted -> """done(typeof evoliaNativeBridge === 'undefined' && typeof Evolia === 'undefined' ? 'absent' : 'exposed');"""
            !bridge -> "done(state);"
            else -> """
                Evolia.storage.get('fixture', '1').then(function(v) {
                    done(v === 'synthetic' ? state : 'wrong reply');
                }, function(e) {done(String(e));});
            """
        }
        val html = """<!doctype html><html><head><script>
            function done(v) { document.title = 'phase0-result|' + v; }
            try { $storage $run } catch(e) { done(String(e)); }
            </script></head><body>fixture</body></html>"""
        val titles = LinkedBlockingQueue<String>()
        val view = ui {
            WebView(runner.targetContext).apply {
                if (profile != null) {
                    WebViewCompat.setProfile(this, profile)
                    check(WebViewCompat.getProfile(this).name == profile)
                }
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = profile != null
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, title: String?) {
                        if (title?.startsWith("phase0-result|") == true) titles.offer(title.removePrefix("phase0-result|"))
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val body = if (request.url.toString() == url) html else ""
                        return WebResourceResponse("text/html", "UTF-8", body.byteInputStream())
                    }
                }
                if (bridge) {
                    WebViewCompat.addDocumentStartJavaScript(this, sdk, setOf(origin))
                    WebViewCompat.addWebMessageListener(this, MiniAppBridgeSession.BRIDGE_NAME, setOf(origin)) {
                            _, message, source, main, reply ->
                        val input = JSONObject(message.data.orEmpty())
                        if (main && trusted && source.toString().trimEnd('/') == origin &&
                            input.optString("method") == "storage.get" && input.optString("type") == "evolia_request") {
                            reply.postMessage("""{"type":"evolia_response","id":${input.getInt("id")},"ok":true,"value":"synthetic"}""")
                        } else titles.offer("unexpected bridge message")
                    }
                }
                loadUrl(url)
            }
        }
        try {
            return checkNotNull(titles.poll(12, TimeUnit.SECONDS)) { "No page completion for $url" }
        } finally {
            ui { view.destroy() }
        }
    }
}

/** Launch in a separate instrumentation invocation before creating any WebViews. */
class WebCleanupTest {
    @Test fun cleanAfterRestart() {
        selectDirectory()
        assumeTrue(ui { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) })
        val names = pending.all.keys
        var removed = 0
        for (name in names) {
            check(name.matches(Regex("phase0_[0-9a-f-]{36}")))
            ui {
                val store = ProfileStore.getInstance()
                if (name in store.allProfileNames) {
                    check(store.deleteProfile(name))
                    removed++
                }
                check(name !in store.allProfileNames)
            }
        }
        evidence("afterRestart pending=${names.size} deleted=$removed missing=${names.size - removed}")
        assertEquals("Untracked profile data needs independent verification", names.size, removed)
        check(pending.edit().clear().commit())
    }
}
