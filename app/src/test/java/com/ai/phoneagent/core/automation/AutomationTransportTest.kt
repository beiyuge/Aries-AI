package com.ai.phoneagent.core.automation

import com.ai.phoneagent.net.AriesApiClient
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.AutomationToolClient
import com.ai.phoneagent.net.ChatModelResolver
import com.ai.phoneagent.net.ModelScopeModelDownloader
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationTransportTest {
    private val input = AutomationRequest(
        messages = Json.parseToJsonElement(
            """[
                {"role":"system","content":"Choose one tool."},
                {"role":"user","content":[{"type":"text","text":"clock"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AA=="}}]},
                {"role":"assistant","tool_calls":[{"id":"past","type":"function","function":{"name":"read_screen","arguments":"{}"}}]},
                {"role":"tool","tool_call_id":"past","content":"{\"selected\":\"10\"}"}
            ]""",
        ).jsonArray,
        tools = Json.parseToJsonElement(
            """[{"type":"function","function":{"name":"read_screen","parameters":{"type":"object","properties":{}}}}]""",
        ).jsonArray,
    )

    private val call = """{"id":"next","type":"function","function":{"name":"read_screen","arguments":"{}"}}"""
    private val native = Reply(
        200,
        """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"reasoning_content":"private","tool_calls":[$call]}}]}""",
    )
    private val text = Reply(
        200,
        """{"choices":[{"message":{"role":"assistant","content":"{\"name\":\"read_screen\",\"arguments\":{}}"}}]}""",
    )

    private class Reply(val status: Int, val body: String, val retryAfter: String? = null)

    private suspend fun withServer(vararg replies: Reply, test: suspend (String, List<JsonObject>) -> Unit) {
        val requests = CopyOnWriteArrayList<JsonObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            val body = exchange.requestBody.use { it.readBytes().decodeToString() }
            val authorized = exchange.requestHeaders.getFirst("Authorization") == "Bearer fake"
            val reply = if (authorized) replies.getOrNull(requests.size) ?: Reply(500, "") else Reply(401, "")
            requests += Json.parseToJsonElement(body).jsonObject
            reply.retryAfter?.let { exchange.responseHeaders.add("Retry-After", it) }
            val bytes = reply.body.toByteArray()
            exchange.sendResponseHeaders(reply.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            test("http://127.0.0.1:" + server.address.port + "/v1/", requests)
        } finally {
            server.stop(0)
        }
    }

    private fun client(url: String, effort: ReasoningEffort = ReasoningEffort.DEFAULT, model: String = "test") =
        AutomationToolClient("Bearer fake", url, model, effort)

    @Test fun aCompatibleProviderMayReturnObjectArgumentsButNotConflictingDecisions() = runBlocking {
        val review = AutomationRequest(
            messages = Json.parseToJsonElement("""[{"role":"system","content":"Review."},{"role":"user","content":"one"}]""").jsonArray,
            tools = Json.parseToJsonElement("""[{"type":"function","function":{"name":"review_action"}}]""").jsonArray,
        )
        val args = """{"request_id":"review_9","decision":"approve"}"""
        val body = native.body.replace("read_screen", "review_action").replace("\"{}\"", args)
        val conflict = body.replace(args, """{"decision":"ask","decision":"approve","request_id":"review_9"}""")
        withServer(Reply(200, body), Reply(200, conflict)) { url, requests ->
            val reviewer = AutomationToolClient("fake", url, "test", ReasoningEffort.ULTRA, review = true)
            val message = reviewer.request(review).toString()
            assertTrue(NativeAgent.reviewApproved("review_9", message))
            assertFalse(NativeAgent.reviewApproved("review_8", message))
            assertTrue(runCatching { reviewer.request(review) }.exceptionOrNull() is IOException)
            assertEquals(2, requests.size)
        }
    }

    @Test fun smartReviewsUseAShortProfileAcrossRequestsWithoutLeakingPlannerState() = runBlocking {
        val review = AutomationRequest(
            messages = Json.parseToJsonElement("""[{"role":"system","content":"Review."},{"role":"user","content":"one"}]""").jsonArray,
            tools = Json.parseToJsonElement("""[{"type":"function","function":{"name":"review_action"}}]""").jsonArray,
        )
        val reply = Reply(200, native.body.replace("read_screen", "review_action"))
        withServer(Reply(400, """{"error":{"param":"tool_choice","code":"unsupported_parameter"}}"""),
            reply, reply, native) { url, requests ->
            val client = AutomationToolClient("Bearer fake", url, "test", ReasoningEffort.ULTRA, review = true)
            repeat(2) {
                val response = client.request(review)
                assertFalse("private" in response.toString())
            }
            assertEquals(3, requests.size)
            assertTrue(requests.all { it["messages"] == review.messages && it["tools"] == review.tools &&
                it["max_tokens"] == JsonPrimitive(1024) && "parallel_tool_calls" !in it && "reasoning_effort" !in it })
            assertTrue(requests.drop(1).none { "tool_choice" in it })
            client(url, ReasoningEffort.ULTRA).request(input)
            assertEquals(JsonPrimitive("ultra"), requests.last()["reasoning_effort"])
            assertEquals(JsonPrimitive("required"), requests.last()["tool_choice"])
        }
    }

    @Test fun nativeToolsPreserveReceiptsAndImagesWithoutExposingReasoning() = runBlocking {
        withServer(native) { url, requests ->
            val client = client(url, ReasoningEffort.HIGH, "gpt-5")
            val response = client.request(input)
            val body = requests.single()
            assertEquals(input.tools, body["tools"])
            assertEquals(input.messages, body["messages"])
            assertEquals(JsonPrimitive("required"), body["tool_choice"])
            assertEquals(JsonPrimitive(true), body["parallel_tool_calls"])
            assertEquals(JsonPrimitive("high"), body["reasoning_effort"])
            assertEquals(JsonPrimitive(4096), body["max_completion_tokens"])
            assertFalse("max_tokens" in body || "temperature" in body)
            assertEquals(Json.parseToJsonElement("""{"role":"assistant","tool_calls":[$call]}"""), response)
            assertFalse(client.usingTextFallback || client.reasoningUnsupported)
        }
    }

    @Test fun optionalFieldsAreNegotiatedOnceAndKeepNativeTools() = runBlocking {
        withServer(
            Reply(422, """{"detail":[{"type":"extra_forbidden","loc":["body","parallel_tool_calls"]}]}"""),
            Reply(400, """{"error":{"param":"tool_choice","code":"unsupported_parameter"}}"""),
            native,
            native,
        ) { url, requests ->
            val client = client(url)
            repeat(2) { client.request(input) }
            assertEquals(4, requests.size)
            assertTrue("parallel_tool_calls" in requests.first())
            assertTrue("tool_choice" in requests[1])
            assertTrue(requests.drop(1).none { "parallel_tool_calls" in it })
            assertTrue(requests.drop(2).none { "tool_choice" in it })
            assertTrue(requests.all { it["tools"] == input.tools && "reasoning_effort" !in it })
            assertFalse(client.usingTextFallback)
        }
    }

    @Test fun mentioningToolsAlongsideAnotherUnsupportedFieldDoesNotTriggerTextMode() = runBlocking {
        withServer(
            Reply(400, """{"error":{"message":"tool_choice is unsupported when tools are supplied"}}"""),
            native,
        ) { url, requests ->
            val client = client(url)
            client.request(input)
            assertEquals(2, requests.size)
            assertTrue("tools" in requests.last())
            assertFalse("tool_choice" in requests.last() || client.usingTextFallback)
        }
    }

    @Test fun onlyExplicitToolsRejectionDowngradesAndOnlyForThisSession() = runBlocking {
        withServer(
            Reply(400, """{"error":{"message":"This model does not support tools."}}"""),
            text,
            text,
            native,
        ) { url, requests ->
            val client = client(url, ReasoningEffort.LOW)
            repeat(2) {
                assertEquals(JsonPrimitive("""{"name":"read_screen","arguments":{}}"""), client.request(input)["content"])
            }
            assertTrue(client.usingTextFallback)
            assertTrue("tools" in requests.first())
            assertEquals(3, requests.size)
            for (body in requests.drop(1)) {
                assertEquals(Json.encodeToJsonElement(input.asTextMessages()), body["messages"])
                assertEquals(JsonPrimitive("low"), body["reasoning_effort"])
                assertFalse("tools" in body || "tool_choice" in body || "parallel_tool_calls" in body)
            }
            client(url).request(input)
            assertTrue("tools" in requests.last())
        }
    }

    @Test fun reasoningRejectionIsVisibleAndIndependentOfToolSupport() = runBlocking {
        withServer(
            Reply(422, """{"error":{"message":"Unsupported value","param":"reasoning_effort"}}"""),
            native,
            native,
        ) { url, requests ->
            val client = client(url, ReasoningEffort.NONE)
            repeat(2) { client.request(input) }
            assertEquals(3, requests.size)
            assertEquals(JsonPrimitive("none"), requests.first()["reasoning_effort"])
            assertTrue(requests.drop(1).none { "reasoning_effort" in it })
            assertTrue(requests.all { it["tools"] == input.tools })
            assertTrue(client.reasoningUnsupported)
            assertFalse(client.usingTextFallback)
        }
    }

    @Test fun repeatedReasoningRejectionStopsAfterOneDowngrade() = runBlocking {
        val rejected = Reply(400, """{"error":{"param":"reasoning_effort","code":"invalid_value"}}""")
        withServer(rejected, rejected, native) { url, requests ->
            val client = client(url, ReasoningEffort.HIGH)
            val failure = runCatching { client.request(input) }.exceptionOrNull() as AutomationRequestFailure
            assertFalse(failure.retryable || client.usingTextFallback)
            assertTrue(client.reasoningUnsupported)
            assertEquals(2, requests.size)
        }
    }

    @Test fun defaultAutomationUsesNativeToolsAndThinkingWithoutOverridingExplicitProviders() {
        val model = ChatModelResolver.automation(false, false, false, "ignored")
        assertEquals(AutoGlmClient.DEFAULT_MODEL, model)
        val endpoint = client(AutoGlmClient.DEFAULT_BASE_URL, ReasoningEffort.HIGH, model)
        val payload = endpoint.payload(input)
        assertEquals(input.tools, payload["tools"])
        assertEquals(JsonPrimitive("enabled"), payload.getValue("thinking").jsonObject["type"])
        assertFalse(endpoint.usingTextFallback || endpoint.reasoningUnsupported)
        assertTrue(endpoint.reasoningToggleOnly)
        val defaults = client(AutoGlmClient.DEFAULT_BASE_URL, model = model).payload(input)
        assertEquals(setOf("model", "messages", "tools", "stream", "max_tokens"), defaults.keys)
        assertEquals(AutoGlmClient.PHONE_MODEL, ChatModelResolver.automation(false, false, true, " autoglm-phone "))
        assertEquals("chosen", ChatModelResolver.automation(false, false, true, "chosen"))
        assertEquals(AriesApiClient.ARIES_AUTOMATION_MODEL, ChatModelResolver.automation(false, true, true, "custom"))
        assertEquals(ModelScopeModelDownloader.QWEN35_MODEL_NAME, ChatModelResolver.automation(true, true, true, "custom"))
    }

    @Test fun knownTextOnlyModelStartsInJsonMode() = runBlocking {
        withServer(text) { url, requests ->
            val client = client(url, ReasoningEffort.HIGH, "autoglm-phone")
            client.request(input)
            assertTrue(client.usingTextFallback && client.reasoningUnsupported)
            assertFalse("tools" in requests.single() || "reasoning_effort" in requests.single())
        }
    }

    @Test fun nonToolAndParallelMessagesRemainNativeForRustToRejectWithoutReplay() = runBlocking {
        val parallel = Reply(200, """{"choices":[{"message":{"tool_calls":[$call,$call]}}]}""")
        val missingId = Reply(200, """{"choices":[{"message":{"tool_calls":[{}]}}]}""")
        withServer(text, parallel, missingId) { url, requests ->
            val client = client(url)
            val ordinary = client.request(input)
            assertEquals(JsonArray(emptyList()), ordinary["tool_calls"])
            assertFalse("content" in ordinary)
            assertEquals(2, client.request(input).getValue("tool_calls").jsonArray.size)
            assertEquals(Json.parseToJsonElement("[{}]"), client.request(input)["tool_calls"])
            assertEquals(3, requests.size)
            assertFalse(client.usingTextFallback)
        }
    }

    @Test fun invalidEnvelopeOrUnrelatedErrorNeverReplaysOrExposesBody() = runBlocking {
        val badReplies = listOf(
            Reply(200, "private"),
            Reply(200, """{"choices":[]}"""),
            Reply(200, """{"choices":[{"index":1,"message":{"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"finish_reason":false,"message":{"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"finish_reason":"stop","message":{"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"message":{"refusal":{"reason":"private"},"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"message":{"function_call":{"name":"legacy"},"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"delta":{"role":"user"},"message":{"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"finish_reason":"length","message":{"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"message":{"role":"user","tool_calls":[$call]}}]}"""),
            Reply(200, """{"error":{"message":"private"},"choices":[{"message":{"tool_calls":[$call]}}]}"""),
            Reply(200, """{"choices":[{"finish_reason":"sensitive","message":{"tool_calls":[$call]}}]}"""),
            Reply(400, """{"error":{"message":"Unsupported schema in tools[0].function: private"}}"""),
            Reply(400, """{"error":{"param":"tools","message":"Unsupported schema for tools"}}"""),
            Reply(400, """{"input":{"content":"tool_choice is unsupported"""),
            Reply(400, """{"error":{"message":"Invalid tools format"}}"""),
            Reply(422, """{"detail":[{"type":"extra_forbidden","loc":["body","tools",0,"function"]}]}"""),
            Reply(403, """{"error":{"message":"Unsupported tools"}}"""),
        )
        withServer(*badReplies.toTypedArray()) { url, requests ->
            val client = client(url)
            repeat(badReplies.size) { index ->
                val failure = runCatching { client.request(input) }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertFalse((failure as? AutomationRequestFailure)?.retryable == true)
                assertFalse(failure?.message.orEmpty().contains("private"))
                assertEquals(index + 1, requests.size)
                assertFalse(client.usingTextFallback)
            }
        }
    }

    @Test fun providerSwitchesDoNotClaimEffortLevels() {
        for (url in listOf("https://api.deepseek.com", "https://open.bigmodel.cn", "https://api.z.ai")) {
            val client = client(url, ReasoningEffort.MEDIUM)
            val enabled = client.payload(input)
            assertEquals(JsonPrimitive("enabled"), enabled.getValue("thinking").jsonObject["type"])
            if (url == "https://api.deepseek.com") {
                assertFalse(client.reasoningToggleOnly)
                assertEquals(JsonPrimitive("medium"), enabled["reasoning_effort"])
                assertEquals(JsonPrimitive("ultra"), client(url, ReasoningEffort.ULTRA).payload(input)["reasoning_effort"])
            } else {
                assertTrue(client.reasoningToggleOnly)
                assertFalse("reasoning_effort" in enabled)
            }
            val disabled = client(url, ReasoningEffort.NONE).payload(input)
            assertEquals(JsonPrimitive("disabled"), disabled.getValue("thinking").jsonObject["type"])
            assertFalse("thinking" in client(url).payload(input))
        }
        assertFalse("tool_choice" in client("https://open.bigmodel.cn").payload(input))
        val qwen = "https://dashscope.aliyuncs.com/compatible-mode/v1"
        assertEquals(JsonPrimitive(true), client(qwen, ReasoningEffort.LOW).payload(input)["enable_thinking"])
        assertEquals(JsonPrimitive(false), client(qwen, ReasoningEffort.NONE).payload(input)["enable_thinking"])
        assertFalse("enable_thinking" in client(qwen).payload(input))
    }

    @Test fun nativeTextAndMissingCallsRequestAReplanWithoutRunningText() {
        val client = client("https://api.deepseek.com")
        for (finish in listOf("stop", "tool_calls")) {
            val result = client.readMessage(
                """{"choices":[{"finish_reason":"$finish","message":{"content":"$finish","reasoning_content":"private"}}]}""")
            assertEquals(Json.parseToJsonElement("""{"role":"assistant","tool_calls":[]}"""), result)
        }
    }

    @Test fun reasoningContinuationIsPrivateToMatchingDeepSeekTurn() {
        val url = "https://api.deepseek.com"
        val client = client(url)
        val response = native.body.replace("next", "past")
        assertFalse("reasoning_content" in client.readMessage(response))
        val messages = client.payload(input).getValue("messages").jsonArray
        assertEquals(JsonPrimitive("private"), messages[2].jsonObject["reasoning_content"])
        assertEquals(input.messages, client(url).payload(input)["messages"])
        val unrelated = client("https://other.provider")
        unrelated.readMessage(response)
        assertEquals(input.messages, unrelated.payload(input)["messages"])
        client.payload(input.copy(messages = JsonArray(emptyList())))
        assertEquals(input.messages, client.payload(input)["messages"])
    }

    @Test fun groupedDeepSeekContinuationRequiresTheExactOrderedIdsAndCannotBeOverwritten() {
        val client = client("https://api.deepseek.com", ReasoningEffort.ULTRA)
        val first = call.replace("next", "one")
        val second = call.replace("next", "two")
        val raw = native.body.replace(call, "$first,$second").replace("private", "  abc\\n完整 ")
        val group = client.readMessage(raw)
        assertFalse("reasoning_content" in group)
        client.readMessage(raw.replace("abc", "wrong"))
        val same = input.copy(messages = JsonArray(listOf(group)))
        val expected = JsonPrimitive("  abc\n完整 ")
        assertEquals(expected, client.payload(same).getValue("messages").jsonArray[0].jsonObject["reasoning_content"])
        val backwards = JsonObject(group + ("tool_calls" to JsonArray(group.getValue("tool_calls").jsonArray.reversed())))
        val other = input.copy(messages = JsonArray(listOf(backwards)))
        assertEquals(other.messages, client.payload(other)["messages"])
        assertEquals(same.messages, client.payload(same)["messages"])
    }

    @Test fun authenticationFailuresCarryOnlyTheStatusAndNeverRetryOrDisableTools() = runBlocking {
        for (status in listOf(401, 403)) {
            withServer(Reply(status, "private-response"), native) { url, requests ->
                val client = client(url)
                val failure = runCatching { client.request(input) }.exceptionOrNull() as AutomationRequestFailure
                assertEquals(status, failure.httpStatus)
                assertFalse(failure.retryable)
                assertFalse(failure.toString().contains("private-response"))
                assertFalse(client.usingTextFallback)
                assertEquals(1, requests.size)
            }
        }
    }

    @Test fun http503RetryIsControlledByTheDecisionBudget() = runBlocking {
        withServer(Reply(503, "busy", "0"), native) { url, requests ->
            val client = client(url)
            val failure = runCatching { client.request(input) }.exceptionOrNull() as AutomationRequestFailure
            assertTrue(failure.retryable)
            assertEquals(0L, failure.retryAfterMs)
            assertEquals(1, requests.size)
            client.request(input)
            assertEquals(2, requests.size)
        }
    }

    @Test fun http429PreservesRetryAfterAndConnectionReuse() = runBlocking {
        withServer(Reply(429, "rate limited", "2"), native) { url, _ ->
            val reuse = CopyOnWriteArrayList<Boolean>()
            val client = AutomationToolClient("fake", url, "test", ReasoningEffort.DEFAULT) { pooled, bytes ->
                check(bytes > 0)
                reuse += requireNotNull(pooled)
            }
            val failure = runCatching { client.request(input) }.exceptionOrNull() as AutomationRequestFailure
            assertEquals(2_000L, failure.retryAfterMs)
            assertTrue(failure.retryable)
            client.request(input)
            assertEquals(listOf(false, true), reuse.toList())
        }
    }

    @Test fun `cancelling in flight closes the transport`() = runBlocking {
        val receivedBody = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Int>()
        ServerSocket().use { server ->
            server.bind(InetSocketAddress("127.0.0.1", 0))
            server.soTimeout = 5_000
            val accept = launch(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    var contentLength = 0
                    while (true) {
                        val line = input.readLine() ?: error("Missing HTTP headers")
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toInt()
                        }
                    }
                    repeat(contentLength) { check(input.read() >= 0) }
                    receivedBody.complete(Unit)
                    closed.complete(input.read())
                }
            }
            val request = launch {
                client("http://127.0.0.1:${server.localPort}").request(input)
            }
            withTimeout(5_000) { receivedBody.await() }
            request.cancelAndJoin()
            assertEquals(-1, withTimeout(5_000) { closed.await() })
            accept.join()
        }
    }
}
