package com.ai.phoneagent.net

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the actual OkHttp -> Rust -> Kotlin path rather than a test-only JSON parser. */
class SseParsingTest {
    private data class Stream(val reasoning: List<String>, val text: List<String>, val failure: Throwable?)

    private fun fixture(name: String) = checkNotNull(javaClass.classLoader?.getResourceAsStream("sse/$name"))
        .bufferedReader().use { it.readText() }

    private fun receive(sse: String, stop: () -> Boolean = { false }): Stream = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            val bytes = sse.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val reasoning = mutableListOf<String>()
            val text = mutableListOf<String>()
            val response = AutoGlmClient.sendChatStreamResult(
                apiKey = "test-key",
                messages = listOf(ChatRequestMessage("user", "hello")),
                baseUrl = "http://127.0.0.1:${server.address.port}/v1/",
                onReasoningDelta = { reasoning += it },
                onContentDelta = { text += it },
                shouldStop = stop,
            )
            Stream(reasoning, text, response.exceptionOrNull())
        } finally {
            server.stop(0)
        }
    }

    @Test fun `stream stops at done and preserves leading whitespace`() {
        assertEquals(Stream(emptyList(), listOf("Hello", " world"), null), receive(fixture("normal-stream.txt")))
    }

    @Test fun `ignores malformed and empty events without losing valid content`() {
        assertEquals(Stream(emptyList(), listOf("ok"), null), receive(fixture("error-stream.txt")))
    }

    @Test fun `chat SSE never synthesizes executable XML from tool fragments`() {
        assertEquals(Stream(emptyList(), listOf("result ready"), null), receive(fixture("tool-call-stream.txt")))
    }

    @Test fun `separates both reasoning fields from content and accepts message fallback`() {
        val stream = receive(
            """
            event: message
            data:{"choices":[{"delta":{"reasoning":"one"}}]}
            data: {"choices":[{"delta":{"reasoning_content":"two","content":"答案🍏"}}]}
            data: {"choices":[{"message":{"content":"fallback"}}]}
            data: [DONE]
            """.trimIndent(),
        )
        assertEquals(Stream(listOf("one", "two"), listOf("答案🍏", "fallback"), null), stream)
    }

    @Test fun `with no usable message the transport reports empty response`() {
        val stream = receive("event: message\n\ndata: {\"choices\":[]}\ndata: [DONE]")
        assertTrue(stream.text.isEmpty() && stream.reasoning.isEmpty())
        assertTrue(stream.failure is IOException)
    }

    @Test fun `cancellation delivers no chunks after stop`() {
        var checks = 0
        val stream = receive(fixture("normal-stream.txt")) { ++checks > 1 }
        assertEquals(listOf("Hello"), stream.text)
    }
}
