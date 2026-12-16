package com.ai.phoneagent.net

import com.ai.phoneagent.automation.NativeAgent
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Use the same canonical URL for discovery, connection tests and all inference. */
internal fun providerEndpoint(input: String): String? {
    val raw = input.trim()
    if (raw.length > 2048 || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' || it == '@' } ||
        !(raw.startsWith("https://", true) || raw.startsWith("http://", true))) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    val base = url.toString().trimEnd('/').removeSuffix("/chat/completions").removeSuffix("/models")
    return "$base/".takeIf { it.length <= 2048 }
}

internal enum class ListingFailure { AUTH, UNSUPPORTED, LIMITED, NETWORK, INVALID, INSECURE, LOCKED }
internal data class ModelListing(val ids: List<String> = emptyList(), val failure: ListingFailure? = null)

internal object ModelDirectory {
    private const val MAX = 2L * 1024 * 1024
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS).build()

    /** Discovery is a single authenticated GET. No messages, tool calls, retries
     * with alternate credentials or paid inference requests. */
    suspend fun list(base: String, credential: String, automatic: Boolean): ModelListing {
        val url = providerEndpoint(base)?.toHttpUrlOrNull() ?: return ModelListing(failure = ListingFailure.INVALID)
        if (automatic && !url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1")) {
            return ModelListing(failure = ListingFailure.INSECURE)
        }
        val key = AutoGlmClient.normalizeApiKey(credential)
        if (key.isEmpty() || key.any { it.code !in 33..126 }) return ModelListing(failure = ListingFailure.AUTH)
        val request = Request.Builder().url(url.newBuilder().addPathSegment("models").build())
            .header("Accept", "application/json").header("Authorization", "Bearer $key").build()
        return suspendCancellableCoroutine { result ->
            val call = client.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) =
                    result.resume(ModelListing(failure = ListingFailure.NETWORK))

                override fun onResponse(call: Call, response: Response) {
                    val listing = try {
                        response.use { parse(it, key) }
                    } catch (_: IOException) {
                        ModelListing(failure = ListingFailure.NETWORK)
                    } catch (_: IllegalArgumentException) {
                        ModelListing(failure = ListingFailure.INVALID)
                    }
                    result.resume(listing)
                }
            })
        }
    }

    private fun parse(response: Response, key: String): ModelListing {
        if (!response.isSuccessful) return ModelListing(failure = when (response.code) {
            401, 403 -> ListingFailure.AUTH
            404, 405, 501 -> ListingFailure.UNSUPPORTED
            429 -> ListingFailure.LIMITED
            else -> ListingFailure.NETWORK
        })
        val source = response.body?.source() ?: return ModelListing(failure = ListingFailure.INVALID)
        if (source.request(MAX + 1)) return ModelListing(failure = ListingFailure.INVALID)
        val raw = source.readUtf8()
        if (key.length >= 6 && raw.contains(key)) return ModelListing(failure = ListingFailure.INVALID)
        val parsed = NativeAgent.discoverModels(raw) ?: return ModelListing(failure = ListingFailure.INVALID)
        return ModelListing(Json.decodeFromString<List<String>>(parsed).filterNot { it == key || key.length >= 6 && it.contains(key) })
    }
}
