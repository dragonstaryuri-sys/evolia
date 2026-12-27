package me.rerere.rikkahub.data.extensions.runtime

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.graphics.Bitmap
import android.os.*
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.webkit.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.*
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.extensions.ManifestValidator
import me.rerere.rikkahub.data.extensions.MiniAppBridgeSession
import me.rerere.rikkahub.data.extensions.mediaType

/** One activity per process. No application graph, native file bridge, external navigation or persistent grants. */
class DraftPageActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val ended = AtomicBoolean()
    private val replies = mutableMapOf<Int, JavaScriptReplyProxy>()
    private var sequence = 0
    private var browser: WebView? = null
    private lateinit var host: Messenger
    private lateinit var token: String
    private var started = false
    private var preview = false
    private var returningToChat = false
    private var reloadEntry: (() -> Unit)? = null
    private var reloadPending = false
    private var previewDialog: AlertDialog? = null
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.sendingUid != applicationInfo.uid || ended.get()) return@Handler true
        try {
            val text = msg.data.getString("text").orEmpty()
            when (msg.what) {
                PageWire.STOP -> end()
                PageWire.START -> {
                    check(!started)
                    started = true
                    val config = Json.parseToJsonElement(text).jsonObject
                    preview = config.getValue("preview").jsonPrimitive.boolean
                    open(File(config.getValue("root").jsonPrimitive.content), config.getValue("entry").jsonPrimitive.content)
                }
                PageWire.ACTION -> {
                    val id = msg.arg1
                    val step = Json.parseToJsonElement(text).jsonObject
                    checkNotNull(browser).evaluateJavascript(DraftPageTests.driver(step)) { raw ->
                        if (raw == null || raw.length > 4096) end("ACTION_FAILED")
                        else send(PageWire.VALUE, raw, id)
                    }
                }
                PageWire.REPLY -> {
                    replies.remove(msg.arg1)?.postMessage(text)
                    if (reloadPending && replies.isEmpty()) checkNotNull(reloadEntry).invoke()
                }
                PageWire.SHOW_DIALOG -> showPreviewDialog(msg.arg1, Json.parseToJsonElement(text).jsonObject)
                PageWire.RELOAD -> {
                    check(!reloadPending)
                    checkNotNull(reloadEntry).invoke()
                }
            }
        } catch (_: Exception) { end("WORKER_PROTOCOL") }
        true
    })

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Application.getProcessName() != "$packageName:draft_web") { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        try {
            host = checkNotNull(intent.getParcelableExtra<Messenger>("host"))
            token = UUID.fromString(intent.getStringExtra("run")).toString()
            host.binder.linkToDeath({ main.post { end() } }, 0)
            PageWire.send(host, PageWire.READY, id = taskId, reply = inbox)
            main.postDelayed({ if (!started) end("WORKER_STALE") }, 5000)
            main.postDelayed({ if (!preview) end("EXECUTION_TIMEOUT") }, 40_000)
            main.postDelayed({ end("EXECUTION_TIMEOUT") }, 185_000)
        } catch (_: Exception) { end() }
    }

    private fun send(type: Int, text: String = "", id: Int = 0) {
        if (ended.get()) return
        try { PageWire.send(host, type, text, id) } catch (_: Exception) { end("WORKER_LIMIT") }
    }

    /** The page supplies plain text only. The host supplies the heading, choice labels and
     * response destination. No choice can authorize a workspace or installation operation. */
    private fun showPreviewDialog(id: Int, params: JsonObject) {
        check(preview && previewDialog == null && id in replies)
        val title = params.getValue("title").jsonPrimitive.content
        val message = params.getValue("message").jsonPrimitive.content
        var accepted = false
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.extension_draft_dialog_title)
            .setMessage(listOf(title, message).filter { it.isNotBlank() }.joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok) { _, _ -> accepted = true }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        previewDialog = dialog
        dialog.setOnDismissListener {
            if (previewDialog === dialog && !ended.get()) {
                previewDialog = null
                send(PageWire.DIALOG_RESULT, accepted.toString(), id)
            }
        }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        // Finish before the SDK's 30-second Promise timeout. A dismissal is always a rejection.
        main.postDelayed({ if (previewDialog === dialog) dialog.dismiss() }, 25_000)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(root: File, entry: String) {
        require(root.canonicalPath.startsWith(noBackupFilesDir.canonicalPath + "/"))
        require(ManifestValidator.isSafeRelativePath(entry))
        WebView.setDataDirectorySuffix("draft_$token")
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            return end("WORKER_WEBVIEW_UNSUPPORTED")
        }
        val origin = "https://$token.invalid"
        val url = origin + "/" + android.net.Uri.encode(entry, "/")
        val sdk = assets.open("evolia/evolia-sdk.js").bufferedReader().use { it.readText() }
        val page = WebView(this)
        browser = page
        page.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        page.isLongClickable = false
        page.setOnLongClickListener { true }
        if (!preview) {
            // Physical input belongs to the offline preview. Only the host stop button and
            // scripted actions are active during a recorded, potentially networked test.
            page.setOnTouchListener { _, _ -> true }
            page.isFocusable = false
            page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        page.setDownloadListener { _, _, _, _, _ -> end("DOWNLOAD_BLOCKED") }
        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            blockNetworkLoads = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().setAcceptCookie(false)
        val stop = Button(this).apply {
            setText(if (preview) R.string.extension_dev_end_preview else R.string.extension_dev_stop_page_test)
            // The host accepts VIEWED only after LOADED. Back can still cancel while loading.
            isEnabled = !preview
            setOnClickListener {
                if (!preview) end("CANCELLED")
                else {
                    isEnabled = false
                    send(PageWire.VIEWED)
                }
            }
        }
        val chat = if (preview) Button(this).apply {
            setText(R.string.extension_preview_chat)
            isEnabled = false
            setOnClickListener {
                if (!ended.get() && isTaskRoot && previewDialog == null) {
                    returningToChat = true
                    if (!moveTaskToBack(true)) returningToChat = false
                }
            }
        } else null
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (!preview) {
                val pad = (12 * resources.displayMetrics.density).toInt()
                addView(TextView(this@DraftPageActivity).apply {
                    setText(R.string.extension_dev_test_running)
                    setPadding(pad, pad / 2, pad, pad / 2)
                    gravity = android.view.Gravity.CENTER
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            if (chat == null) addView(stop) else {
                addView(LinearLayout(this@DraftPageActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for (button in listOf(chat, stop)) {
                        addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    }
                })
            }
            addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        // Android 15+ draws this plain Activity edge to edge. Keep the host controls and
        // WebView outside system gestures and display cutouts, including after rotation.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(layout) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(layout)
        page.webViewClient = object : WebViewClient() {
            private var navigated = false
            private var loaded = false

            init {
                if (!preview) reloadEntry = {
                    check(loaded)
                    // A host count can pass while the page is reading back the mutation.
                    // The host continues servicing SDK calls while waiting for LOADED.
                    reloadPending = replies.isNotEmpty()
                    if (!reloadPending) {
                        // Allow exactly one navigation to the frozen entry. No caller-supplied URL.
                        loaded = false
                        navigated = false
                        page.reload()
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                end("NAVIGATION_BLOCKED")
                return true
            }

            override fun onPageStarted(view: WebView, target: String?, favicon: Bitmap?) {
                if (navigated || target != url) end("NAVIGATION_BLOCKED")
                navigated = true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                val path = uri.path.orEmpty().removePrefix("/")
                if (!ended.get() && "${uri.scheme}://${uri.encodedAuthority}" == origin &&
                    request.method == "GET" && ManifestValidator.isSafeRelativePath(path)) {
                    val response = runCatching {
                        val file = File(root, path)
                        require(file.isFile && file.canonicalFile == file.absoluteFile)
                        WebResourceResponse(mediaType(path), null, 200, "OK", mapOf(
                            "X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store",
                            "Referrer-Policy" to "no-referrer", "X-DNS-Prefetch-Control" to "off",
                            "Content-Security-Policy" to "default-src 'none'; script-src 'self' 'unsafe-inline'; " +
                                "style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; media-src 'self'; " +
                                "base-uri 'none'; form-action 'none'; worker-src 'none'; frame-src 'none'; connect-src 'none'"
                        ), file.inputStream())
                    }.getOrNull()
                    if (response != null) return response
                }
                if (path != "favicon.ico") main.post { end("RESOURCE_FAILED") }
                return WebResourceResponse("text/plain", "UTF-8", 404, "Blocked", emptyMap(), null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.url.path != "/favicon.ico") end("RESOURCE_FAILED")
            }

            override fun onPageFinished(view: WebView, target: String?) {
                if (navigated && !loaded && url == target) {
                    loaded = true
                    send(PageWire.LOADED)
                    if (preview && !ended.get()) {
                        stop.isEnabled = true
                        chat?.isEnabled = true
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                end("WORKER_RENDERER_EXIT")
                return true
            }
        }
        page.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR &&
                    !message.sourceId().endsWith("/favicon.ico")) end("PAGE_SCRIPT_ERROR")
                return true
            }
        }
        WebViewCompat.addWebMessageListener(page, MiniAppBridgeSession.BRIDGE_NAME, setOf(origin)) {
            _, message, source, mainFrame, proxy ->
            if (ended.get()) return@addWebMessageListener
            val raw = runCatching { message.data }.getOrNull()
            if (!mainFrame || source.toString() != origin || raw == null ||
                raw.length > PageWire.LIMIT || replies.size >= 16) return@addWebMessageListener end("BRIDGE_DENIED")
            val id = ++sequence
            replies[id] = proxy
            send(PageWire.CALL, raw, id)
        }
        WebViewCompat.addDocumentStartJavaScript(page, sdk, setOf(origin))
        if (!preview) WebViewCompat.addDocumentStartJavaScript(page, DraftPageTests.trackDriverWrites, setOf(origin))
        page.loadUrl(url)
    }

    override fun onPause() {
        super.onPause()
        // Only the native button can park a loaded manual preview. Leaving a recorded
        // test, switching apps or backing out still cancels the worker.
        if (preview && returningToChat) browser?.onPause() else end("CANCELLED")
    }

    override fun onResume() {
        super.onResume()
        if (returningToChat) {
            returningToChat = false
            browser?.onResume()
        }
    }

    private fun end(error: String? = null) {
        if (!ended.compareAndSet(false, true)) return
        if (error != null && ::host.isInitialized) runCatching { PageWire.send(host, PageWire.ERROR, error) }
        replies.clear()
        reloadEntry = null
        reloadPending = false
        main.post {
            previewDialog?.dismiss()
            previewDialog = null
            runCatching {
                browser?.let { web ->
                    (web.parent as? ViewGroup)?.removeView(web)
                    web.destroy()
                }
            }
            if (preview && isTaskRoot) finishAndRemoveTask() else finish()
            if (Application.getProcessName() == "$packageName:draft_web") {
                main.postDelayed({ Process.killProcess(Process.myPid()) }, 120)
            }
        }
    }
}
