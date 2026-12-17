package com.ai.phoneagent.net

import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.automation.ToolRequest
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Separate transport for public documents. No provider headers, proxy,
 * cookies, cleartext, nonstandard ports or private address fallback. */
internal object PublicWeb {
    fun allowed(url: HttpUrl): Boolean {
        val host = url.host.trimEnd('.')
        return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            '.' in host && ':' !in host && host.any(Char::isLetter) &&
            !host.endsWith(".localhost") && !host.endsWith(".local")
    }

    fun publicAddress(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLinkLocalAddress || ip.isLoopbackAddress ||
            ip.isSiteLocalAddress || ip.isMulticastAddress) return false
        val bytes = ip.address.map { it.toInt() and 255 }
        val (a, b, c) = bytes
        if (bytes.size == 16) {
            // Global unicast, excluding special-purpose, documentation and 6to4
            // ranges. Ordinary providers with a 2001:... address remain reachable.
            return a in 0x20..0x3f &&
                !(a == 0x20 && b == 1 && (c < 2 || c == 0x0d && bytes[3] == 0xb8)) &&
                !(a == 0x20 && b == 2) && !(a == 0x3f && b == 0xff && c < 0x10)
        }
        return a in 1..223 && !(a == 100 && b in 64..127) &&
            !(a == 192 && (b == 0 && c in setOf(0, 2) || b == 88 && c == 99)) &&
            !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
            !(a == 203 && b == 0 && c == 113)
    }

    private val direct = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).takeIf { it.isNotEmpty() && it.all(::publicAddress) }
                    ?: throw UnknownHostException()
        })
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()

    fun get(address: String, register: (Call) -> Unit): JsonObject {
        var url = address.toHttpUrl().newBuilder().fragment(null).build()
        repeat(4) {
            require(allowed(url))
            val call = direct.newCall(Request.Builder().url(url)
                .header("Accept", "text/html, text/plain, application/xhtml+xml").build())
            register(call)
            call.execute().use { response ->
                if (response.isRedirect) {
                    val redirect = requireNotNull(response.header("Location"))
                    url = requireNotNull(url.resolve(redirect)).newBuilder().fragment(null).build()
                    return@repeat
                }
                if (!response.isSuccessful) throw IOException()
                val format = response.body?.contentType()?.let { "${it.type}/${it.subtype}" }
                require(format in setOf("text/html", "text/plain", "application/xhtml+xml"))
                val content = response.peekBody(512 * 1024L + 1)
                val raw = NativeAgent.webData(content.string(), false, format != "text/plain") ?: throw IOException()
                return buildJsonObject {
                    Json.parseToJsonElement(raw).jsonObject.forEach { (k, v) -> put(k, v) }
                    put("source", url.toString())
                    if (content.contentLength() > 512 * 1024) put("truncated", true)
                }
            }
        }
        throw IOException()
    }
}

/** One read at a time on the cancellable connection. Inputs are validated by the
 * same Rust catalog that supplied the schemas. No tool can specify shell text. */
internal class ConversationTools(private val endpoint: String, private val key: String) {
    var webEnabled: () -> Boolean = { true }
    var systemEnabled: () -> Boolean = { false }

    fun systemReady() = systemEnabled() && ShizukuBridge.isShizukuAvailable()

    suspend fun read(call: ToolRequest, register: (Call) -> Unit): JsonObject = withContext(Dispatchers.IO) {
        fun argument(name: String) = call.arguments.getValue(name).jsonPrimitive.content
        try {
            currentCoroutineContext().ensureActive()
            val data = when (call.name) {
                "get_time" -> {
                    val zone = call.arguments["timezone"]?.jsonPrimitive?.content?.let(ZoneId::of) ?: ZoneId.systemDefault()
                    val time = ZonedDateTime.now(zone)
                    buildJsonObject {
                        put("datetime", time.toOffsetDateTime().toString())
                        put("timezone", zone.id)
                        put("weekday", time.dayOfWeek.name)
                        put("unix", time.toEpochSecond())
                    }
                }
                "fetch_webpage" -> {
                    check(webEnabled())
                    PublicWeb.get(argument("url"), register)
                }
                "web_search" -> {
                    check(webEnabled())
                    search(checkNotNull(call.io), register)
                }
                "shizuku_query" -> {
                    check(systemReady())
                    val args = checkNotNull(call.io).getValue("args").jsonArray.map { it.jsonPrimitive.content }
                    val result = ShizukuBridge.execResultArgs(args)
                    check(result.exitCode == 0 && systemReady())
                    val item = argument("item")
                    val value = result.stdoutText().trim().lineSequence().filter { line ->
                        item != "battery" || line.substringBefore(':').trim() in batteryFields
                    }.joinToString("\n").take(512)
                    check(value.isNotBlank())
                    buildJsonObject { put("item", item); put("value", value) }
                }
                else -> error("Tool unavailable")
            }
            buildJsonObject { put("ok", true); put("data", data) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Never include exception messages, HTTP error bodies, URLs or stderr.
            buildJsonObject {
                put("ok", false)
                put("error", when (call.name) {
                    "get_time" -> "invalid_timezone"
                    "web_search" -> "search_unavailable_or_no_sources"
                    "fetch_webpage" -> "public_page_unavailable"
                    else -> "system_tool_unavailable"
                })
            }
        }
    }

    private fun search(io: JsonObject, register: (Call) -> Unit): JsonObject {
        val origin = endpoint.toHttpUrl()
        check(origin.isHttps && origin.port == 443 && origin.host in searchHosts)
        val url = origin.newBuilder().encodedPath(io.getValue("path").jsonPrimitive.content)
            .query(null).fragment(null).build()
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${AutoGlmClient.normalizeApiKey(key)}")
            .post(io.getValue("body").toString().toRequestBody("application/json".toMediaType())).build()
        val call = searchClient.newCall(request)
        register(call)
        call.execute().use {
            if (!it.isSuccessful) throw IOException()
            val raw = NativeAgent.webData(it.peekBody(1024 * 1024L).string(), true, false) ?: throw IOException()
            return Json.parseToJsonElement(raw).jsonObject
        }
    }

    companion object {
        private val searchClient by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(40, TimeUnit.SECONDS).build()
        }
        private val searchHosts = setOf("api.openai.com", "open.bigmodel.cn", "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com")
        private val batteryFields = setOf("level", "scale", "temperature", "status", "health", "USB powered", "AC powered", "Wireless powered")
    }
}
