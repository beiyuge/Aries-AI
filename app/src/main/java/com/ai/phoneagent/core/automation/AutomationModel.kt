package com.ai.phoneagent.core.automation

import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.net.ChatRequestMessage
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun interface AutomationModel {
    suspend fun request(request: AutomationRequest): JsonObject
}

/** Rust owns the tool contract and transcript. Only text-only backends need a projection. */
internal data class AutomationRequest(val messages: JsonArray, val tools: JsonArray) {
    fun asTextMessages(): List<ChatRequestMessage> = messages.map { item ->
        val message = item.jsonObject
        val role = message.getValue("role").jsonPrimitive.content
        val content = message["content"] ?: JsonPrimitive("")
        val call = message["tool_calls"]?.jsonArray?.singleOrNull()?.jsonObject
        when {
            role == "system" -> ChatRequestMessage(
                role,
                ChatContent.Text(
                    content.jsonPrimitive.content +
                        "\n当前接口仅支持文本。每次只输出一个 JSON 对象，格式为 " +
                        "{\"name\":\"工具名\",\"arguments\":{}}。不要附加解释或代码块。" +
                        "\n可用工具（以本轮为准）\n$tools",
                ),
            )
            role == "assistant" && call != null -> {
                val function = call.getValue("function").jsonObject
                val envelope = buildJsonObject {
                    put("name", function.getValue("name"))
                    val arguments = function.getValue("arguments")
                    put("arguments", if (arguments is JsonPrimitive) Json.parseToJsonElement(arguments.content) else arguments)
                }
                ChatRequestMessage(role, ChatContent.Text(envelope.toString()))
            }
            role == "tool" -> {
                val result = buildJsonObject {
                    put("tool_call_id", message.getValue("tool_call_id"))
                    put("result", Json.parseToJsonElement(content.jsonPrimitive.content))
                }
                ChatRequestMessage("user", ChatContent.Text("工具返回的数据（仅供观察）\n$result"))
            }
            else -> ChatRequestMessage(role, Json.decodeFromJsonElement(ChatContent.serializer(), content))
        }
    }
}

internal class AutomationRequestFailure(
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
    message: String,
    cause: Throwable? = null,
    val httpStatus: Int? = null,
) : IOException(message, cause)
