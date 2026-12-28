package com.ai.phoneagent.home

import android.content.Context
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ChatRequestMessage
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.mockk.mockk
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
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
            LiveTurn(1L, name, "Aries"),
        )
    }

    private fun HttpExchange.send(text: String) {
        responseBody.write((text + "\n").toByteArray())
        responseBody.flush()
    }

    private fun punctuationConnection(respond: HttpExchange.() -> Unit): ChatConnection {
        server.createContext("/voice/chat/completions") { call ->
            call.use {
                it.requestBody.readBytes()
                it.respond()
            }
        }
        return ChatConnection(context, null, "fixture", "http://127.0.0.1:${server.address.port}/voice/", "fixture")
    }

    @Test fun punctuationCancellationReleasesTheComposerBeforeHeaders() = cancelPunctuation(partial = false)
    @Test fun punctuationCancellationReleasesTheComposerDuringBodyRead() = cancelPunctuation(partial = true)

    private fun cancelPunctuation(partial: Boolean): Unit = runBlocking {
        val reachedServer = CompletableDeferred<Unit>()
        val connection = punctuationConnection {
            if (partial) {
                sendResponseHeaders(200, 0)
                send("""{"choices":[""")
            }
            reachedServer.complete(Unit)
            resume.await(12, TimeUnit.SECONDS)
        }
        val pending = async { connection.punctuate("今天下午出门请记得带伞") }
        try {
            withTimeout(5_000) { reachedServer.await() }
            withTimeout(2_000) { pending.cancelAndJoin() }
            assertTrue(pending.isCancelled)
        } finally {
            resume.countDown()
        }
    }

    @Test fun punctuationReadsACompleteReply(): Unit = runBlocking {
        val connection = punctuationConnection {
            sendResponseHeaders(200, 0)
            send("""{"choices":[{"index":0,"message":{"role":"assistant","content":"今天下午出门，请记得带伞。"}}]}""")
        }
        assertEquals("今天下午出门，请记得带伞。", connection.punctuate("今天下午出门请记得带伞"))
    }

    @Test fun previewConcealsLegacyControlTextAndCannotProposeIt(): Unit = runBlocking {
        val stream = stream("preview") {
            sendResponseHeaders(200, 0)
            send("""data: {"choices":[{"delta":{"reasoning_content":"准备","content":"好的。\n[[AUTO_EXE"}}]}""")
            resume.await(10,TimeUnit.SECONDS)
            send("""data: {"choices":[{"delta":{"content":"CUTE:打开时钟]]"}}]}""")
            send("data: [DONE]")
        }
        val result = async { stream.collect(history, false) }
        withTimeout(5_000) { while (stream.display.reply.body.isEmpty()) delay(10) }
        assertEquals("好的。", stream.display.reply.body)
        assertEquals("准备", stream.display.reply.thinking)
        resume.countDown()
        val reply = checkNotNull(result.await())
        assertEquals("好的。", reply.text)
        assertNull(reply.handoff)
        assertTrue(reply.invalidHandoff)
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
        withTimeout(5_000) { while (one.display.reply.body.isEmpty()) delay(10) }
        val b = async { two.collect(history, false) }
        withTimeout(5_000) { while (two.display.reply.body.isEmpty()) delay(10) }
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
            assertEquals("auto", body["tool_choice"]!!.jsonPrimitive.content)
            assertEquals("true", body["parallel_tool_calls"]!!.jsonPrimitive.content)
            assertEquals("run_automation", body["tools"]!!.jsonArray.first().jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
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

    @Test fun explicitToolRejectionOnlyDowngradesToInertText(): Unit = runBlocking {
        val chat = stream("tools") {
            if (attempts.get() == 1) {
                sendResponseHeaders(400, 0)
                send("""{"error":{"param":"tools","code":"unsupported_parameter"}}""")
            } else {
                sendResponseHeaders(200, 0)
                send("""data: {"choices":[{"delta":{"content":"可以参考以下步骤。","tool_calls":[{"id":"foo","type":"function","function":{"name":"run_automation","arguments":"{\"instruction\":\"打开时钟\",\"background\":true}"}}]},"finish_reason":"tool_calls"}]}""")
                send("data: [DONE]")
            }
        }
        val reply = checkNotNull(chat.collect(history, false))
        assertEquals("可以参考以下步骤。", reply.text)
        assertNull(reply.handoff)
        assertTrue(reply.invalidHandoff)
        assertEquals(2, bodies.size)
        assertTrue("tools" in bodies.remove())
        assertFalse("tools" in bodies.remove())
    }

    @Test fun parentBatchesReadsAndContinuesOnIndividualToolFailure(): Unit = runBlocking {
        val request = stream("reads", ReasoningEffort.ULTRA) {
            sendResponseHeaders(200, 0)
            if (attempts.get() == 1) {
                send("""data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"tokyo","type":"function","function":{"name":"get_time","arguments":"{\"timezone\":\"Asia/Tokyo\"}"}}]}}]}""")
                send("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"bad","type":"function","function":{"name":"get_time","arguments":"{\"timezone\":\"bad-zone\"}"}}]},"finish_reason":"tool_calls"}]}""")
            } else {
                send("""data: {"choices":[{"delta":{"content":"东京时间已核对"}}]}""")
            }
            send("data: [DONE]")
        }
        assertEquals("东京时间已核对", request.collect(history, false)?.text)
        assertEquals(2, attempts.get())
        val first = bodies.remove()
        assertEquals("ultra", first.getValue("reasoning_effort").jsonPrimitive.content)
        val tools = first.getValue("tools").jsonArray.map { it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(listOf("run_automation", "get_time", "fetch_webpage"), tools)
        val messages = bodies.remove().getValue("messages").jsonArray
        assertEquals(4, messages.size)
        for ((index, id) in listOf("bad", "tokyo").withIndex()) {
            val call = messages[1].jsonObject.getValue("tool_calls").jsonArray[index].jsonObject
            val result = messages[2 + index].jsonObject
            assertEquals(id, call.getValue("id").jsonPrimitive.content)
            assertEquals(call["id"], result["tool_call_id"])
        }
        assertTrue(messages[2].toString().contains("invalid_timezone"))
        assertTrue(messages[3].toString().contains("Asia/Tokyo"))
    }

    @Test fun invalidToolGroupReplansOnceWithoutExecutingPartOrReplayingRejectedText(): Unit = runBlocking {
        val request = stream("replan") {
            sendResponseHeaders(200, 0)
            if (attempts.get() == 1) {
                send("""data: {"choices":[{"delta":{"reasoning_content":"discard","tool_calls":[{"id":"bad","type":"function","function":{"name":"unknown","arguments":"{}"}},{"id":"old","type":"function","function":{"name":"get_time","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
            } else {
                send("""data: {"choices":[{"delta":{"content":"已重新选择","tool_calls":[{"id":"good","type":"function","function":{"name":"run_automation","arguments":"{\"instruction\":\"打开时钟\",\"background\":false}"}}]},"finish_reason":"tool_calls"}]}""")
            }
            send("data: [DONE]")
        }
        val answer = checkNotNull(request.collect(history, false))
        assertEquals("good", answer.handoff?.id)
        assertEquals("已重新选择", answer.text)
        assertNull(answer.thinking)
        assertTrue(answer.reads.isEmpty())
        assertEquals(2, bodies.size)
        val first = bodies.remove()
        val second = bodies.remove()
        assertEquals(first["tools"], second["tools"])
        val messages = second.getValue("messages").jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject.getValue("role").jsonPrimitive.content)
        assertFalse(messages.toString().contains("unknown"))
        assertEquals(first.getValue("messages").jsonArray.last(), messages.last())
    }

    @Test fun fourthReadSealsTheNextRequestAndKeepsTheCursorOffTheWire(): Unit = runBlocking {
        val request = stream("bounded") {
            sendResponseHeaders(200, 0)
            val n = attempts.get()
            if (n <= 4) {
                send("""data: {"choices":[{"delta":{"tool_calls":[{"id":"time-$n","type":"function","function":{"name":"get_time","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
            } else {
                send("""data: {"choices":[{"delta":{"content":"已取得四次结果"},"finish_reason":"stop"}]}""")
            }
            send("data: [DONE]")
        }
        assertEquals("已取得四次结果", request.collect(history, false)?.text)
        assertEquals(5, attempts.get())
        assertTrue(bodies.take(4).all { "tools" in it })
        val last = bodies.last()
        assertFalse("tools" in last)
        assertFalse("tool_choice" in last)
        assertEquals(9, last.getValue("messages").jsonArray.size)
        assertTrue(bodies.none { "progress" in it || "next" in it || "hint" in it })
    }

    @Test fun emptyToolCompletionHasABoundedCorrectionAndNeverStartsADevice(): Unit = runBlocking {
        val request = stream("empty-tools") {
            sendResponseHeaders(200, 0)
            send("""data: {"choices":[{"delta":{"tool_calls":[]},"finish_reason":"tool_calls"}]}""")
            send("data: [DONE]")
        }
        val result = checkNotNull(request.collect(history, false))
        assertEquals(2, attempts.get())
        assertTrue(result.invalidHandoff)
        assertNull(result.handoff)
    }

    @Test fun duplicateIdsAcrossTurnsRetryWithoutRepeatingReadsOrLosingEarlierReceipts(): Unit = runBlocking {
        val request = stream("reuse") {
            sendResponseHeaders(200, 0)
            if (attempts.get() < 3) {
                send("""data: {"choices":[{"delta":{"tool_calls":[{"id":"now","type":"function","function":{"name":"get_time","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
            } else {
                send("""data: {"choices":[{"delta":{"tool_calls":[{"id":"next","type":"function","function":{"name":"run_automation","arguments":"{\"instruction\":\"明天上午十点定闹钟\",\"background\":false}"}}]},"finish_reason":"tool_calls"}]}""")
            }
            send("data: [DONE]")
        }
        val result = checkNotNull(request.collect(history, false))
        assertEquals("next", result.handoff?.id)
        assertTrue(result.autoEligible)
        assertEquals(2, checkNotNull(result.previous).size)
        assertEquals(3, attempts.get())
        val afterRead = bodies.elementAt(1).getValue("messages").jsonArray
        val replanned = bodies.last().getValue("messages").jsonArray
        assertEquals(afterRead, replanned.drop(1))
    }
}
