package me.rerere.rikkahub.data.extensions.development

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.extensions.clickReviewAction
import me.rerere.rikkahub.service.ChatService
import org.koin.core.context.GlobalContext

/** Only for the opt-in, disposable, offline chat fixture. No use of real account settings. */
internal class DeliveryChatUi {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = instrumentation.targetContext
    private val koin = GlobalContext.get()
    private val original = koin.get<ChatService>()
    private var activity: RouteActivity? = null

    fun open(conversation: Uuid, chat: ChatService) {
        // The real ChatVM must resolve the same ChatService that owns the offline interceptor.
        koin.declare(chat, allowOverride = true)
        check(koin.get<ChatService>() === chat)
        val intent = Intent(host, RouteActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("conversationId", conversation.toString())
        activity = instrumentation.startActivitySync(intent) as RouteActivity
    }

    suspend fun close() {
        try {
            withContext(Dispatchers.Main) { activity?.finish() }
            instrumentation.waitForIdleSync()
        } finally {
            koin.declare(original, allowOverride = true)
        }
    }

    private suspend fun perform(label: String, action: (List<AccessibilityNodeInfo>) -> Boolean) {
        val automation = instrumentation.uiAutomation
        var count = 0
        var fields = 0
        var focused = 0
        var checkboxes = 0
        withTimeoutOrNull(15_000) {
            while (true) {
                // Compose can reuse the editor node across turns. A cached node may still
                // hold the previous user request after the dialog or keyboard disappears.
                if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
                val root = automation.rootInActiveWindow
                if (root != null && root.packageName == host.packageName) {
                    val nodes = mutableListOf(root)
                    var i = 0
                    while (i < nodes.size && nodes.size < 600) {
                        val node = nodes[i++]
                        for (child in 0 until node.childCount) node.getChild(child)?.let(nodes::add)
                    }
                    count = nodes.size
                    fields = nodes.count { it.isEditable }
                    focused = nodes.count { it.isEditable && it.isFocused }
                    checkboxes = nodes.count { it.isCheckable }
                    if (action(nodes)) return@withTimeoutOrNull true
                }
                delay(150)
            }
        } ?: error("Chat UI could not perform $label (nodes=$count, fields=$fields, focused=$focused, choices=$checkboxes)")
    }

    suspend fun send(prompt: String) {
        perform("send") { nodes ->
            val field = nodes.singleOrNull { it.isEditable && it.isEnabled } ?: return@perform false
            if (!field.isFocused) {
                field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return@perform false
            }
            // Dialog dismissal and IME setup can invalidate the node that accepted setText.
            // Wait for the next tree to contain the exact synthetic request before sending.
            if (field.text?.toString() != prompt) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prompt)
                }
                field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                return@perform false
            }
            // Floating input labels Send. Minimal input overlays a single action in the
            // bottom-right 48 dp of the editor with no content description.
            val editor = Rect().also(field::getBoundsInScreen)
            val edge = (48 * host.resources.displayMetrics.density).toInt()
            var send = nodes.singleOrNull { it.contentDescription?.toString() == host.getString(R.string.send) }
                ?: nodes.singleOrNull {
                    val r = Rect().also(it::getBoundsInScreen)
                    it.isClickable && it.isEnabled && !it.isEditable && r.width() <= edge + 2 &&
                        editor.contains(r.centerX(), r.centerY()) &&
                        r.centerX() >= editor.right - edge && r.centerY() >= editor.bottom - edge
                }
            while (send != null && !send.isClickable) send = send.parent
            send?.isEnabled == true && send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    @Suppress("DEPRECATION") // isChecked is shared by all supported emulator API levels.
    suspend fun enableAndInstall(owner: String) {
        val label = host.getString(R.string.extension_dev_review_enable, owner)
        perform("enable for fixture assistant") { nodes ->
            if (nodes.none { it.text?.toString() == label }) return@perform false
            val boxes = nodes.filter { it.isCheckable && it.isEnabled }
            if (boxes.size != 2 || boxes.any { it.isChecked }) return@perform false
            boxes.first().performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        perform("opt into a single receipt") { nodes ->
            val labelAuto = host.getString(R.string.extension_decision_auto)
            if (nodes.none { it.text?.toString() == labelAuto }) return@perform false
            val boxes = nodes.filter { it.isCheckable && it.isEnabled }
            boxes.size == 2 && boxes.first().isChecked && !boxes.last().isChecked &&
                boxes.last().performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        perform("verify assistant and receipt selection") { nodes -> nodes.count { it.isCheckable && it.isChecked } == 2 }
        clickReviewAction(host.getString(R.string.extension_action_install))
    }

    suspend fun parkPreview() {
        clickReviewAction(host.getString(R.string.extension_cd_preview))
        clickReviewAction(host.getString(R.string.extension_preview_chat))
        perform("return to an editable chat with the same preview") { nodes ->
            nodes.any { it.isEditable && it.isEnabled } &&
                nodes.any { it.text?.toString() == host.getString(R.string.extension_preview_resume) }
        }
    }

    suspend fun finishPreview() {
        clickReviewAction(host.getString(R.string.extension_preview_resume))
        clickReviewAction(host.getString(R.string.extension_dev_end_preview))
        perform("show the preview receipt in its requesting chat") { nodes ->
            val summary = host.getString(R.string.extension_decision_viewed)
            val send = host.getString(R.string.extension_decision_send)
            nodes.any { it.text?.toString()?.contains(summary) == true } && nodes.any { it.text?.toString() == send }
        }
    }

    suspend fun declineExport() = clickReviewAction(host.getString(R.string.cancel))
}
