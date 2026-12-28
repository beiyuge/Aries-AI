/*
 * Aries AI - Android UI Automation Framework
 * Copyright (C) 2025-2026 ZG0704666
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.ai.phoneagent.net

import com.ai.phoneagent.automation.ChatStep
import com.ai.phoneagent.automation.ChatPort
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.automation.StreamEnd
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.common.AppJson
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

/** Android handles the socket, credentials and cancellation. Rust owns the
 * provider options, stream decoder, delegation and result format. */
object AutoGlmClient {
    const val DEFAULT_BASE_URL = "https://open.bigmodel.cn/api/paas/v4/"
    const val DEFAULT_MODEL = "glm-4.6v-flash"
    const val PHONE_MODEL = "autoglm-phone"

    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(60, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS).callTimeout(360, TimeUnit.SECONDS).build()
    }

    private val probeClient by lazy {
        client.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    }

    class ApiException(val code: Int, internal val errorBody: String?) : IOException("HTTP $code")
    data class ApiCheckResult(val ok: Boolean, val statusCode: Int? = null)

    internal fun normalizeBaseUrl(baseUrl: String): String {
        val value = baseUrl.trim().ifBlank { DEFAULT_BASE_URL }
        val url = if (value.startsWith("https://", true) || value.startsWith("http://", true)) value else "https://$value"
        return requireNotNull(providerEndpoint(url)) { "Invalid service endpoint" }
    }

    internal fun resolveModel(model: String?) = model?.trim().orEmpty().ifBlank { DEFAULT_MODEL }
    internal fun normalizeApiKey(apiKey: String) = apiKey.trim().let {
        if (it.startsWith("Bearer ", true)) it.drop(7).trim() else it
    }

    private fun endpoint(baseUrl: String) = (normalizeBaseUrl(baseUrl) + "chat/completions").toHttpUrl()

    private fun request(url: HttpUrl, apiKey: String, payload: String) = Request.Builder().url(url)
        .apply { normalizeApiKey(apiKey).takeIf(String::isNotEmpty)?.let { header("Authorization", "Bearer $it") } }
        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build()

    internal suspend fun sendChatStreamResult(
        apiKey: String,
        messages: List<ChatRequestMessage>,
        baseUrl: String = DEFAULT_BASE_URL,
        model: String = DEFAULT_MODEL,
        temperature: Float? = null,
        onReasoningDelta: (String) -> Unit,
        onContentDelta: (String) -> Unit,
        shouldStop: () -> Boolean = { false },
        onActiveCall: (Call?) -> Unit = {},
        effort: ReasoningEffort = ReasoningEffort.DEFAULT,
        receipt: JsonArray? = null,
        step: ChatStep = ChatStep(allowTools = receipt == null),
        web: Boolean = false,
        shizuku: Boolean = false,
    ): Result<StreamEnd> = withContext(Dispatchers.IO) {
        try {
            val url = endpoint(baseUrl)
            val profile = CompletionProfile(url.host, model, effort, stream = true,
                temperature = temperature, delegate = step.allowTools, web = web, shizuku = shizuku)
            val history = AppJson.encodeToJsonElement(messages).jsonArray
            val transcript = if (receipt == null) history else JsonArray(history + receipt)
            var result: StreamEnd? = null
            while (result == null) {
                currentCoroutineContext().ensureActive()
                val plan = profile.plan
                val payload = buildJsonObject {
                    plan.fields.forEach { (name, field) -> put(name, field) }
                    put("messages", transcript)
                }
                val call = client.newCall(request(url, apiKey, payload.toString()))
                onActiveCall(call)
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            val body = response.peekBody(65_537).string()
                            if (!shouldStop() && profile.rejected(response.code, body)) return@use
                            throw ApiException(response.code, body)
                        }
                        val source = checkNotNull(response.body).source()
                        val port = object : ChatPort {
                            override fun line(): String? {
                                if (shouldStop()) { call.cancel(); return null }
                                return source.readUtf8Line()
                            }
                            override fun delta(reasoning: String, content: String) {
                                if (reasoning.isNotEmpty()) onReasoningDelta(reasoning)
                                if (content.isNotEmpty()) onContentDelta(content)
                            }
                        }
                        val end = NativeAgent.readStream(port, plan.mainTools.toString(), step.progress.toString())
                            ?: throw IOException("Invalid model stream")
                        result = Json.decodeFromString<StreamEnd>(end).copy(preserveReasoning = plan.preserveReasoning).also {
                            if (!it.received) throw IOException("Empty stream response")
                        }
                    }
                } finally {
                    onActiveCall(null)
                }
            }
            Result.success(checkNotNull(result))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal suspend fun checkApiDetailed(apiKey: String, baseUrl: String, model: String): ApiCheckResult =
        withContext(Dispatchers.IO) {
            try {
                val url = endpoint(baseUrl)
                val probe = ChatRequest(model, listOf(ChatRequestMessage("user", "Reply with OK.")), max_tokens = 32)
                probeClient.newCall(request(url, apiKey, AppJson.encodeToString(probe))).execute().use {
                    if (!it.isSuccessful) ApiCheckResult(false, it.code)
                    else ApiCheckResult(NativeAgent.probeOk(it.peekBody(256 * 1024L).string()))
                }
            } catch (e: IOException) {
                ApiCheckResult(false)
            }
        }

    internal suspend fun sendChatResult(
        apiKey: String, messages: List<ChatRequestMessage>, baseUrl: String, model: String, temperature: Float,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = AppJson.encodeToString(ChatRequest(model, messages, temperature = temperature, max_tokens = 4096))
            val body = client.newCall(request(endpoint(baseUrl), apiKey, payload)).awaitChatBody()
            val text = AppJson.decodeFromString<ChatResponse>(body).choices?.firstOrNull()?.message?.content
            if (text.isNullOrBlank()) throw IOException("Empty model response")
            Result.success(text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Keep cancellation attached through the body read. Voice input can time out
    // while waiting for headers or after the provider has sent a partial reply.
    private suspend fun Call.awaitChatBody(): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val body = try {
                    response.use {
                        if (!it.isSuccessful) throw ApiException(it.code, null)
                        it.peekBody(1024 * 1024L).string()
                    }
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                    return
                }
                continuation.resume(body)
            }
        })
    }

    private class AutomationRequestEvents(private val onTransfer: (Boolean?, Long) -> Unit) : EventListener() {
        @Volatile var sent = false
        private var openedConnection = false
        private var reusedConnection: Boolean? = null

        override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
            openedConnection = true
        }

        override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
            reusedConnection = !openedConnection
        }

        override fun requestHeadersStart(call: Call) { sent = true }

        override fun requestBodyEnd(call: Call, byteCount: Long) {
            onTransfer(reusedConnection, byteCount)
        }
    }

    private val automationClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .eventListenerFactory { call ->
                call.request().tag(AutomationRequestEvents::class.java) ?: EventListener.NONE
            }
            .build()
    }

    /** An opaque, short-lived response. Only the tool session interprets provider messages. */
    internal class AutomationResponse(val code: Int, val body: String)

    internal suspend fun postAutomationChat(
        apiKey: String,
        endpoint: HttpUrl,
        payload: JsonObject,
        onTransfer: (Boolean?, Long) -> Unit,
    ): AutomationResponse = suspendCancellableCoroutine { continuation ->
        val events = AutomationRequestEvents(onTransfer)
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val oneShotBody = object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        }
        val request = Request.Builder().url(endpoint)
            .tag(AutomationRequestEvents::class.java, events)
            .header("Content-Type", "application/json")
            .apply {
                val key = normalizeApiKey(apiKey)
                if (key.isNotBlank()) header("Authorization", "Bearer $key")
            }
            .post(oneShotBody)
            .build()
        val call = automationClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val transient = e is java.net.ConnectException || e is java.net.SocketTimeoutException ||
                    e is java.net.UnknownHostException || e is java.net.NoRouteToHostException
                continuation.resumeWithException(AutomationRequestFailure(
                    retryable = !events.sent && transient,
                    message = "模型连接失败", cause = e,
                ))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        if (it.code == 400 || it.code == 422) {
                            return@use AutomationResponse(it.code, it.peekBody(64 * 1024L).string())
                        }
                        if (!it.isSuccessful) throw AutomationRequestFailure(
                            retryable = it.code in setOf(429, 500, 502, 503, 504),
                            retryAfterMs = parseAutomationRetryAfter(it.header("Retry-After")),
                            message = "HTTP ${it.code}", httpStatus = it.code,
                        )
                        val source = it.body?.source() ?: throw IOException("模型无回复")
                        if (source.request(1024 * 1024L + 1)) throw IOException("模型回复过长")
                        AutomationResponse(it.code, source.readUtf8())
                    }
                    continuation.resume(reply)
                } catch (e: Exception) {
                    continuation.resumeWithException(if (e is IOException) e else IOException("模型响应格式无效", e))
                }
            }
        })
    }

    private fun parseAutomationRetryAfter(value: String?): Long? {
        if (value == null) return null
        value.trim().toLongOrNull()?.let { return it.coerceIn(0, Long.MAX_VALUE / 1000) * 1000 }
        return runCatching {
            val deadline = java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()
            (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
        }.getOrNull()
    }
}
