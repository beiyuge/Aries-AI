package com.ai.phoneagent.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import androidx.core.net.toUri
import android.util.Base64
import android.util.Base64OutputStream
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.model.ContentPart
import com.ai.phoneagent.data.model.ImageUrl
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.math.roundToInt

internal class AttachmentUnavailable : Exception()

/** Some Android file pickers report photos as application/octet-stream. */
internal val AttachmentInfo.imageMime: String?
    get() {
        if (mimeType.startsWith("image/", ignoreCase = true)) return mimeType.lowercase()
        val extension = fileName.substringAfterLast('.', "").ifBlank { filePath.substringAfterLast('.', "") }
        return when (extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png", "gif", "webp", "bmp", "heic", "heif" -> "image/${extension.lowercase()}"
            else -> null
        }
    }

/** Used on an I/O worker with the attachments frozen at submit time. */
internal class AttachmentEncoder(private val context: Context) {
    private companion object {
        private const val MAX_BASE64_IMAGE_BYTES = 2L * 1024L * 1024L
        private const val MAX_RAW_FALLBACK_IMAGE_BYTES = 512L * 1024L
        private const val MAX_IMAGE_EDGE_PX = 1568
        private const val JPEG_QUALITY_START = 85
        private const val JPEG_QUALITY_MIN = 55
        private const val JPEG_QUALITY_STEP = 10
    }

    private data class EncodedImagePayload(
        val base64: String,
        val mimeType: String,
    )

    private fun buildAttachmentAwareText(
        userMessage: String,
        nonImageAttachments: List<AttachmentInfo>
    ): String {
        val messageBuilder = StringBuilder(userMessage.trim())
        nonImageAttachments.forEachIndexed { index, attachment ->
            if (messageBuilder.isNotEmpty()) {
                messageBuilder.append("\n\n")
            }
            messageBuilder.append("附件").append(index + 1).append("：")
            messageBuilder.append(attachment.fileName.ifBlank { "未命名文件" })
            messageBuilder.append("（").append(attachment.mimeType).append("，")
            messageBuilder.append(attachment.fileSize).append("字节）")
            if (attachment.content.isNotBlank()) {
                messageBuilder.append("\n附件内容：\n")
                messageBuilder.append(attachment.content.trim())
            }
        }
        return messageBuilder.toString().trim()
    }

    /** A missing image must not turn a new submission into a text-only or empty request. */
    fun buildMessageWithAttachments(
        userMessage: String,
        attachments: List<AttachmentInfo>,
        current: Boolean,
    ): ChatContent {
        val (images, documents) = attachments.partition { it.imageMime != null }
        val text = buildAttachmentAwareText(userMessage, documents)
        if (images.isEmpty()) return ChatContent.Text(text)
        return ChatContent.Multimodal(buildList {
            if (text.isNotBlank()) add(ContentPart.TextPart(text))
            for (image in images) {
                val payload = try {
                    encodeImagePayload(image)
                } catch (_: java.io.IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
                if (payload == null) {
                    if (current) throw AttachmentUnavailable()
                    add(ContentPart.TextPart("[历史图片已失效]"))
                    continue
                }
                val url = "data:${payload.mimeType};base64,${payload.base64}"
                add(ContentPart.ImageUrlPart(ImageUrl(url)))
            }
        })
    }

    private fun encodeImagePayload(attachment: AttachmentInfo): EncodedImagePayload? {
        readCompressedImageAsBase64(attachment.filePath)?.let {
            return EncodedImagePayload(base64 = it, mimeType = "image/jpeg")
        }

        val rawBase64 = readImageAsBase64(attachment.filePath, MAX_RAW_FALLBACK_IMAGE_BYTES) ?: return null
        return EncodedImagePayload(base64 = rawBase64, mimeType = checkNotNull(attachment.imageMime))
    }

    private fun readCompressedImageAsBase64(filePath: String): String? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }

        openAttachmentInputStream(filePath)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val decodedBitmap =
            openAttachmentInputStream(filePath)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOptions)
            } ?: return null

        val scaledBitmap = scaleBitmapIfNeeded(decodedBitmap)
        if (scaledBitmap !== decodedBitmap) {
            decodedBitmap.recycle()
        }

        return try {
            compressBitmapAsBase64(scaledBitmap)
        } finally {
            scaledBitmap.recycle()
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int): Int {
        var sampleSize = 1
        var currentWidth = width
        var currentHeight = height
        while (currentWidth > MAX_IMAGE_EDGE_PX || currentHeight > MAX_IMAGE_EDGE_PX) {
            sampleSize *= 2
            currentWidth /= 2
            currentHeight /= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap): Bitmap {
        val maxEdge = maxOf(bitmap.width, bitmap.height)
        if (maxEdge <= MAX_IMAGE_EDGE_PX) {
            return bitmap
        }

        val scale = MAX_IMAGE_EDGE_PX.toFloat() / maxEdge.toFloat()
        val scaledWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val scaledHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return bitmap.scale(scaledWidth, scaledHeight)
    }

    private fun compressBitmapAsBase64(bitmap: Bitmap): String? {
        var quality = JPEG_QUALITY_START
        while (quality >= JPEG_QUALITY_MIN) {
            val output = ByteArrayOutputStream()
            val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            val bytes = output.toByteArray()
            if (compressed && bytes.isNotEmpty() && bytes.size.toLong() <= MAX_BASE64_IMAGE_BYTES) {
                return Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            quality -= JPEG_QUALITY_STEP
        }
        return null
    }

    private fun readImageAsBase64(filePath: String, maxBytes: Long): String? =
        openAttachmentInputStream(filePath)?.use { encodeStreamAsBase64(it, maxBytes) }

    private fun openAttachmentInputStream(filePath: String): InputStream? {
        return when {
            filePath.startsWith("content://") -> {
                context.contentResolver.openInputStream(filePath.toUri())
            }
            filePath.startsWith("file://") -> {
                filePath.toUri().path
                    ?.let(::File)
                    ?.takeIf { it.exists() && it.isFile }
                    ?.inputStream()
            }
            else -> {
                val file = File(filePath)
                if (file.exists() && file.isFile) {
                    file.inputStream()
                } else {
                    null
                }
            }
        }
    }

    private fun encodeStreamAsBase64(input: InputStream, maxBytes: Long): String? {
        val rawOutput = ByteArrayOutputStream()
        Base64OutputStream(rawOutput, Base64.NO_WRAP).use { base64Output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var totalBytes = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                totalBytes += read.toLong()
                if (totalBytes > maxBytes) {
                    return null
                }
                base64Output.write(buffer, 0, read)
            }
            if (totalBytes <= 0L) {
                return null
            }
        }
        return rawOutput.toString(Charsets.UTF_8.name())
    }
}
