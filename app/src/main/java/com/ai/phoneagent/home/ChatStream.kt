package com.ai.phoneagent.home

import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ChatRequestMessage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ai.phoneagent.automation.ChatStep
import com.ai.phoneagent.automation.LiveReply
import com.ai.phoneagent.automation.StreamEnd
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
internal class LiveTurn(val conversationId: Long, val id: String, author: String) {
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

    suspend fun collect(
        history: List<ChatRequestMessage>, retry: Boolean, receipt: JsonArray? = null,
    ): ChatReply? {
        var step = ChatStep(allowTools = receipt == null)
        var transcript = receipt
        while (!stopped) {
            val messages = step.hint?.let { listOf(ChatRequestMessage("system", it)) + history } ?: history
            val reply = exchange(messages, retry, transcript, step) ?: return null
            // Rust admits the whole group before any IO. A correction has
            // zero calls and preserves only earlier successful receipts.
            if (reply.calls.isNotEmpty()) {
                val reads = mutableMapOf<String, JsonObject>()
                for (call in reply.calls) {
                    if (call.name == "run_automation") continue
                    if (stopped) return null
                    reads[call.id] = connection.read(call) { stopped }
                    currentCoroutineContext().ensureActive()
                    if (stopped) return null
                }
                val turn = reply.copy(reads = reads, previous = transcript)
                if (turn.next == null) return turn
                transcript = withContext(Dispatchers.Default) { ChatProtocol.receipt(turn) }
            }
            step = reply.next ?: return reply
            clearBuffers()
        }
        return null
    }

    @Synchronized private fun clearBuffers() {
        answer.clear()
        thinking.clear()
        changes.tryReceive()
    }

    private suspend fun exchange(
        history: List<ChatRequestMessage>, retry: Boolean, receipt: JsonArray?, step: ChatStep,
    ): ChatReply? = coroutineScope {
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
        var end: StreamEnd? = null
        try {
            for (attempt in 1..2) {
                if (stopped) return@coroutineScope null
                val result = connection.stream(history, retry, { append(thinking, it) }, { append(answer, it) }, receipt, step) { stopped }
                currentCoroutineContext().ensureActive()
                if (stopped) return@coroutineScope null
                end = result.getOrNull()
                val error = result.exceptionOrNull() ?: break
                // Never resend a generation after the first visible or reasoning token.
                val empty = synchronized(this@ChatStream) { answer.isEmpty() && thinking.isEmpty() }
                if (attempt != 1 || !empty || error !is IOException || error is AutoGlmClient.ApiException) throw error
                delay(500)
            }
        } finally {
            frames.cancelAndJoin()
        }
        if (stopped) return@coroutineScope null
        val (text, reasoning) = snapshot()
        val reply = withContext(Dispatchers.Default) {
            val parsed = ChatProtocol.answer(text)
            val completed = checkNotNull(end)
            parsed.copy(
                thinking = reasoning.trim().ifBlank { parsed.thinking },
                calls = if (parsed.invalidHandoff || !step.allowTools) emptyList() else completed.calls,
                invalidHandoff = parsed.invalidHandoff || completed.invalidHandoff,
                next = completed.next.takeUnless { parsed.invalidHandoff },
                autoEligible = completed.autoEligible && !parsed.invalidHandoff,
                reasoningContinuation = reasoning.takeIf {
                    completed.calls.isNotEmpty() && completed.preserveReasoning && it.isNotEmpty()
                },
            )
        }
        reply.takeUnless { stopped }
    }
}
