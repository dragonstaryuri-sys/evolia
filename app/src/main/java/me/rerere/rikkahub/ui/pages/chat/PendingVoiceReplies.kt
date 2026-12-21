package me.rerere.rikkahub.ui.pages.chat

import kotlin.uuid.Uuid
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** New voice messages already require a reply. Merge text sent while their transcription
 * is pending into that reply. Manual transcription of a historical message is unrelated. */
internal class PendingVoiceReplies {
    private val pending = mutableMapOf<Uuid, MutableSet<Uuid>>()
    private val busy = MutableStateFlow(false)
    val transcribing = busy.asStateFlow()

    @Synchronized
    fun answerNow(conversation: Uuid, requested: Boolean): Boolean =
        requested && conversation !in pending

    /** Return true only to the last completed voice send in this conversation.
     * Do not hold a lock during transcription, persistence or generation. */
    suspend fun transcribe(conversation: Uuid, node: Uuid, update: suspend () -> Unit): Boolean {
        synchronized(this) {
            check(pending.getOrPut(conversation) { mutableSetOf() }.add(node))
            busy.value = true
        }
        val last: Boolean
        try {
            update()
            currentCoroutineContext().ensureActive()
        } finally {
            last = synchronized(this) {
                val nodes = pending.getValue(conversation)
                nodes.remove(node)
                if (nodes.isEmpty()) pending.remove(conversation)
                busy.value = pending.isNotEmpty()
                nodes.isEmpty()
            }
        }
        return last
    }
}
