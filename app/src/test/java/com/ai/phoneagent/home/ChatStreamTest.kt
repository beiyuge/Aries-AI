package com.ai.phoneagent.home

import android.content.Context
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ChatRequestMessage
import com.ai.phoneagent.ui.messages.StreamingTranscriptMessageState
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.mockk.mockk
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Real loopback HTTP -> SSE -> Rust preview/final -> chat handoff. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatStreamTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val workers = Executors.newCachedThreadPool()
    private val context = mockk<Context>()
    private val history = listOf(ChatRequestMessage(role = "user", content = "打开时钟"))
    private val attempts = AtomicInteger()
    private val resume = CountDownLatch(1)

    @Before fun setup() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.executor = workers
        server.start()
    }

    @After fun teardown() {
        resume.countDown()
        server.stop(0)
        workers.shutdownNow()
        Dispatchers.resetMain()
    }

    private val bodies = ConcurrentLinkedQueue<JsonObject>()

    private fun stream(
        name: String,
        effort: ReasoningEffort = ReasoningEffort.DEFAULT,
        respond: HttpExchange.() -> Unit,
    ): ChatStream {
        server.createContext("/$name/chat/completions") { call ->
            attempts.incrementAndGet()
            call.use {
                bodies.add(Json.parseToJsonElement(it.requestBody.readBytes().decodeToString()).jsonObject)
                it.responseHeaders.set("Content-Type", "text/event-stream")
                it.respond()
            }
        }
        return ChatStream(
            ChatConnection(context, null, "fixture", "http://127.0.0.1:${server.address.port}/$name/", "fixture", effort = effort),
            StreamingTranscriptMessageState(1L, 0, name, "Aries", "打开时钟", "", null, ""),
        )
    }

    private fun HttpExchange.send(text: String) {
        responseBody.write((text + "\n").toByteArray())
        responseBody.flush()
    }

    @Test fun previewConcealsIncompleteHandoffAndOnlyFinalReplyCanProposeIt(): Unit = runBlocking {
        val stream = stream("preview") {
            sendResponseHeaders(200, 0)
            send("""data: {"choices":[{"delta":{"reasoning_content":"准备","content":"好的。\n[[AUTO_EXE"}}]}""")
            resume.await(10,TimeUnit.SECONDS)
            send("""data: {"choices":[{"delta":{"content":"CUTE:打开时钟]]"}}]}""")
            send("data: [DONE]")
        }
        val result = async { stream.collect(history, false) }
        withTimeout(5_000) { while (stream.display.copyText.isEmpty()) delay(10) }
        assertEquals("好的。", stream.display.copyText)
        assertEquals("准备", stream.display.thinking)
        resume.countDown()
        val reply = checkNotNull(result.await())
        assertEquals("好的。", reply.text)
        assertEquals("打开时钟", reply.handoff?.instruction)
        assertEquals("准备", reply.thinking)
        assertEquals(1, attempts.get())
    }

    @Test fun stopCancelsOnlyItsOwnCallEvenWithAnotherReaderBlocked(): Unit = runBlocking {
        fun blocked(path: String) = stream(path) {
            sendResponseHeaders(200, 0)
            send("""data: {"choices":[{"delta":{"content":"第一行"}}]}""")
            resume.await(12,TimeUnit.SECONDS)
            runCatching {
                send("""data: {"choices":[{"delta":{"content":" 第二行"}}]}""")
                send("data: [DONE]")
            }
        }
        val one = blocked("one")
        val two = blocked("two")
        val a = async { one.collect(history, false) }
        withTimeout(5_000) { while (one.display.copyText.isEmpty()) delay(10) }
        val b = async { two.collect(history, false) }
        withTimeout(5_000) { while (two.display.copyText.isEmpty()) delay(10) }
        one.stop()
        assertNull(withTimeout(3_000) { a.await() })
        assertFalse(b.isCompleted)
        resume.countDown()
        assertEquals("第一行 第二行", b.await()?.text)
        assertEquals(2, attempts.get())
    }

    @Test fun retriesTransportOnceBeforeAnyTokensAndNeverRetriesHttpErrors(): Unit = runBlocking {
        val empty = stream("empty") {
            sendResponseHeaders(200, 0)
            if (attempts.get() == 2) send("""data: {"choices":[{"delta":{"content":"恢复"}}]}""")
            send("data: [DONE]")
        }
        assertEquals("恢复", empty.collect(history, false)?.text)
        assertEquals(2, attempts.get())
        val bad = stream("error") { sendResponseHeaders(429, -1) }
        val failure = runCatching { bad.collect(history, false) }.exceptionOrNull()
        assertEquals(429, (failure as AutoGlmClient.ApiException).code)
        assertEquals(3, attempts.get())
    }

    @Test fun effortReachesRealStreamingRequestsAndOnlyExplicitRejectionsRemoveIt(): Unit = runBlocking {
        val chat = stream("effort", ReasoningEffort.HIGH) {
            if (attempts.get() == 1) {
                sendResponseHeaders(422, 0)
                send("""{"error":{"param":"reasoning_effort","code":"unsupported_parameter"}}""")
            } else {
                sendResponseHeaders(200, 0)
                send("""data: {"choices":[{"delta":{"content":"好"}}]}""")
                send("data: [DONE]")
            }
        }
        assertEquals("好", chat.collect(history, false)?.text)
        assertEquals(2, bodies.size)
        val first = bodies.remove()
        val second = bodies.remove()
        assertEquals("high", first["reasoning_effort"]!!.jsonPrimitive.content)
        assertFalse(second.containsKey("reasoning_effort"))
        assertEquals(first["messages"], second["messages"])
        for (body in listOf(first, second)) {
            assertEquals("true", body["stream"]!!.jsonPrimitive.content)
            assertEquals("打开时钟", body["messages"]!!.jsonArray.first().jsonObject["content"]!!.jsonPrimitive.content)
            for (field in listOf("tools", "tool_choice", "parallel_tool_calls")) assertFalse(body.containsKey(field))
        }
        val bad = stream("unrelated", ReasoningEffort.LOW) {
            sendResponseHeaders(400, 0)
            send("""{"error":{"param":"messages","code":"invalid_value"}}""")
        }
        val failure = runCatching { bad.collect(history, false) }.exceptionOrNull()
        assertEquals(400, (failure as AutoGlmClient.ApiException).code)
        assertEquals(1, bodies.size)
        assertEquals("low", bodies.remove()["reasoning_effort"]!!.jsonPrimitive.content)
    }

    @Test fun stopBeforePreparationCompletesNeverStartsATransport(): Unit = runBlocking {
        val request = stream("skip") { sendResponseHeaders(500,-1) }
        request.stop()
        assertNull(request.collect(history, false))
        assertEquals(0, attempts.get())
    }
}
