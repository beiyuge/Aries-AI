package com.ai.phoneagent.core.automation

import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.net.ChatRequestMessage
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal fun interface AutomationModel {
    suspend fun request(request: AutomationRequest): JsonObject
}

@Serializable
internal data class AutomationRequest(val messages: JsonArray, val tools: JsonArray) {
    fun asTextMessages(): List<ChatRequestMessage> =
        Json.decodeFromString(checkNotNull(NativeAgent.textMessages(Json.encodeToString(this))))
}

internal class AutomationRequestFailure(
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
    message: String,
    cause: Throwable? = null,
    val httpStatus: Int? = null,
) : IOException(message, cause)
