package com.ai.phoneagent.home

import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ChatRequestMessage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ai.phoneagent.automation.LiveReply
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the Rust-filtered body is visible while the transport is live.
 * Markdown layout belongs to Flutter and never modifies the source text. */
internal class LiveTurn(val conversationId: Long, id: String, author: String) {
    var reply by mutableStateOf(LiveReply(id, author, ""))
        private set

    fun update(body: String, thinking: String?) {
        reply = reply.copy(body = body, thinking = thinking)
    }
}

/** One child coroutine samples display frames. The complete buffers never drop tokens. */
internal class ChatStream(
    private val connection: ChatConnection,
    val display: LiveTurn,
) {
    private val answer = StringBuilder()
    private val thinking = StringBuilder()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var stopped = false

    fun stop() {
        stopped = true
        connection.stop()
    }

    @Synchronized private fun append(target: StringBuilder, delta: String) {
        if (stopped || delta.isEmpty()) return
        target.append(delta)
        changes.trySend(Unit)
    }

    @Synchronized private fun snapshot() = answer.toString() to thinking.toString()

    suspend fun collect(history: List<ChatRequestMessage>, retry: Boolean): ChatReply? = coroutineScope {
        val frames = launch(Dispatchers.Default) {
            for (ignored in changes) {
                val size = synchronized(this@ChatStream) { maxOf(answer.length, thinking.length) }
                delay(when {
                    size >= 8000 -> 220L
                    size >= 4000 -> 160L
                    size >= 2000 -> 120L
                    else -> 80L
                })
                changes.tryReceive()
                val (text, reasoning) = snapshot()
                val visible = ChatProtocol.preview(text)
                withContext(Dispatchers.Main.immediate) {
                    if (!stopped) display.update(visible.text, reasoning.ifBlank { visible.thinking })
                }
            }
        }
        try {
            for (attempt in 1..2) {
                if (stopped) return@coroutineScope null
                val result = connection.stream(history, retry, { append(thinking, it) }, { append(answer, it) }) { stopped }
                currentCoroutineContext().ensureActive()
                if (stopped) return@coroutineScope null
                val error = result.exceptionOrNull() ?: break
                // Never resend a generation after the first visible or reasoning token.
                val empty = synchronized(this@ChatStream) { answer.isEmpty() && thinking.isEmpty() }
                if (attempt != 1 || !empty || error !is IOException || error is AutoGlmClient.ApiException) throw error
                delay(500)
            }
        } finally {
            frames.cancelAndJoin()
            changes.close()
        }
        if (stopped) return@coroutineScope null
        val (text, reasoning) = snapshot()
        val reply = withContext(Dispatchers.Default) {
            val parsed = ChatProtocol.answer(text)
            if (reasoning.isBlank()) parsed else parsed.copy(thinking = reasoning.trim())
        }
        reply.takeUnless { stopped }
    }
}
