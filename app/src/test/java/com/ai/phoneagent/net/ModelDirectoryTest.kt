package com.ai.phoneagent.net

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ModelDirectoryTest {
    @Test fun onlyAnAuthenticatedGetIsSentAndTheDirectoryIsDeduplicated() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = CopyOnWriteArrayList<List<String>>()
        server.createContext("/") { exchange ->
            seen.add(listOf(exchange.requestMethod, exchange.requestURI.path,
                exchange.requestHeaders.getFirst("Authorization"), exchange.requestBody.readBytes().size.toString()))
            val bytes = """{"data":[{"id":"z"},{"id":"a"},{"id":"a"},{"id":"gone","enabled":false}]}""".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/api/v1/chat/completions"
            assertEquals(ModelListing(listOf("z", "a")), ModelDirectory.list(url, "dummy-bound", true))
            assertEquals(listOf(listOf("GET","/api/v1/models","Bearer dummy-bound","0")), seen.toList())
        } finally { server.stop(0) }
    }

    @Test fun redirectsAndDiagnosticsCannotLeakKeysOrInventModels() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = CopyOnWriteArrayList<String>()
        server.createContext("/") { e ->
            val path = e.requestURI.path
            seen.add(path)
            val code = path.split('/')[1].toIntOrNull() ?: 200
            if (code == 302) e.responseHeaders.set("Location", "/other/models")
            val bytes = if (path.startsWith("/large")) ByteArray(2_097_153)
                else """{"data":[{"id":"dummy-token"}]}""".toByteArray()
            e.sendResponseHeaders(code, bytes.size.toLong())
            runCatching { e.responseBody.use { it.write(bytes) } }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            for ((path, error) in mapOf(
                "401" to ListingFailure.AUTH, "403" to ListingFailure.AUTH, "404" to ListingFailure.UNSUPPORTED,
                "429" to ListingFailure.LIMITED, "302" to ListingFailure.NETWORK,
                "200" to ListingFailure.INVALID, "large" to ListingFailure.INVALID,
            )) {
                val result = ModelDirectory.list("$base/$path/", "dummy-token", true)
                assertEquals(error, result.failure)
                assertTrue(result.ids.isEmpty())
            }
            assertEquals(7, seen.size)
            assertFalse(seen.contains("/other/models"))
            assertEquals(ListingFailure.INSECURE, ModelDirectory.list("http://example.invalid/v1", "dummy-token", true).failure)
        } finally { server.stop(0) }
    }
}
