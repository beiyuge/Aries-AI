package com.ai.phoneagent.core.automation

import com.ai.phoneagent.net.ChatRequestMessage
import java.io.IOException

internal fun interface AutomationModel {
    suspend fun request(messages: List<ChatRequestMessage>): String
}

internal class AutomationRequestFailure(
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)
