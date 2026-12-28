package com.ai.phoneagent.data.local

import com.ai.phoneagent.data.AttachmentInfo
import kotlinx.serialization.Serializable

/** Card state comes from the host, never from rendered assistant prose. */
@Serializable
data class StoredTaskCard(
    val instruction: String,
    val rejected: Boolean = false,
    val outcome: String? = null,
    val logs: List<String> = emptyList(),
    val inspectApp: String? = null,
)

@Serializable
data class StoredMessageRecord(
    val author: String,
    val content: String,
    val isUser: Boolean,
    val runId: String? = null,
    val thinkingDurationMs: Long? = null,
    val attachments: List<AttachmentInfo> = emptyList(),
    val automationBackground: Boolean? = null,
    val thinking: String? = null,
    val card: StoredTaskCard? = null,
    // Missing in pre-migration rows that used inline control markers.
    val structured: Boolean = false,
    val notice: Boolean = false,
)

@Serializable
data class ConversationRecord(
    val id: Long,
    val title: String,
    val messages: List<StoredMessageRecord>,
    val updatedAt: Long,
)
