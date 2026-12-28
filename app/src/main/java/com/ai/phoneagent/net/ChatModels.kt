package com.ai.phoneagent.net

import com.ai.phoneagent.data.model.ChatContent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 对话补全请求体。 */
@Serializable
data class ChatRequest(
        val model: String,
        val messages: List<ChatRequestMessage>,
        val stream: Boolean = false,
        val temperature: Float? = null,
        @SerialName("max_tokens") val max_tokens: Int? = null,
        @SerialName("top_p") val top_p: Float? = null,
        @SerialName("frequency_penalty") val frequency_penalty: Float? = null,
)

/**
 * 对话请求中的单条消息。
 *
 * @property role 角色（user / assistant / system）。
 * @property content 结构化内容。
 */
@Serializable
data class ChatRequestMessage(
    val role: String,
    val content: ChatContent,
) {
    constructor(role: String, content: String) : this(role, ChatContent.Text(content))
}

/** 对话补全响应体。 */
@Serializable
data class ChatResponse(val choices: List<ChatChoice>?)

/** 响应中的单个候选结果。 */
@Serializable
data class ChatChoice(val index: Int, val message: ChatResponseMessage?)

/** 响应中的完整消息。 */
@Serializable
data class ChatResponseMessage(val role: String, val content: String)
