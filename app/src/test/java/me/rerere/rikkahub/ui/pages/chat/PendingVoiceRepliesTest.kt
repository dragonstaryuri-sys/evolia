package me.rerere.rikkahub.ui.pages.chat

import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PendingVoiceRepliesTest {
    private val replies = PendingVoiceReplies()
    private val chat = Uuid.random()

    @Test fun textAndSilentSendChooseTheirOwnPolicy() {
        assertTrue(replies.answerNow(chat, requested = true))
        assertFalse(replies.answerNow(chat, requested = false))
        assertFalse(replies.transcribing.value)
    }

    @Test fun onlyLastVoiceCompletionAnswersMergedTextAndDoesNotBlockAnotherChat() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            replies.transcribe(chat, Uuid.random()) { gate.await() }
        }
        val other = Uuid.random()
        assertTrue(replies.transcribing.value)
        assertFalse(replies.answerNow(chat, true))
        assertTrue(replies.answerNow(other, true))
        assertFalse(replies.transcribe(chat, Uuid.random()) { })
        assertTrue(replies.transcribe(other, Uuid.random()) { })
        assertFalse(replies.answerNow(chat, true))
        assertFalse(replies.answerNow(chat, false))
        gate.complete(Unit)
        assertTrue(first.await())
        assertFalse(replies.transcribing.value)
        assertTrue(replies.answerNow(chat, true))
    }

    @Test fun failureAndCancellationReleaseTheChatWithoutTriggeringAReply() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            replies.transcribe(chat, Uuid.random()) { awaitCancellation() }
            fail("cancelled transcription triggered a reply")
        }
        job.cancelAndJoin()
        assertTrue(replies.answerNow(chat, true))
        val failed = runCatching { replies.transcribe(chat, Uuid.random()) { error("save failed") } }
        assertTrue(failed.isFailure)
        assertFalse(replies.transcribing.value)
        assertTrue(replies.answerNow(chat, true))
    }
}
