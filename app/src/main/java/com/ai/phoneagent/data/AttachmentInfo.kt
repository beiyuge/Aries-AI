package com.ai.phoneagent.data

import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Only the Android attachment store knows where the bytes live. Previously
 * cached files and legacy inline content keep the same storage format. */
@Serializable
data class AttachmentInfo(
    val filePath: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val content: String = ""
) {
    // A short-lived reference for one draft. Even two identical filenames have different tokens.
    @Transient internal val previewToken = next.incrementAndGet()

    companion object {
        private val next = AtomicLong()
    }
}
