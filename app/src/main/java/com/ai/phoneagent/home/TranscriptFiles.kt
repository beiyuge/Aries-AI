package com.ai.phoneagent.home

import android.content.ContentResolver
import android.content.ContentValues
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only a user-initiated export can write a new file. Neither sender nor
 * model supplies a path, and a failed export never leaves a partial download. */
internal suspend fun saveExport(resolver: ContentResolver, extension: String, bytes: ByteArray): Boolean =
    withContext(Dispatchers.IO) {
        if (bytes.isEmpty() || bytes.size > 16 * 1024 * 1024) return@withContext false
        val type = when (extension) {
            "png" -> "image/png"
            "jpeg", "jpg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "txt", "kt", "java", "py", "js", "ts", "cpp", "c", "cs", "go", "rs", "swift", "sh",
            "dart", "rb", "php", "sql", "json", "yaml", "xml", "md", "html", "css", "svg" -> "text/plain"
            else -> return@withContext false
        }
        val meta = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Aries_${System.currentTimeMillis()}.$extension")
            put(MediaStore.Downloads.MIME_TYPE, type)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, meta) ?: return@withContext false
        var committed = false
        try {
            val stream = resolver.openOutputStream(uri) ?: return@withContext false
            stream.use { it.write(bytes) }
            meta.clear()
            meta.put(MediaStore.Downloads.IS_PENDING, 0)
            committed = resolver.update(uri, meta, null, null) == 1
            committed
        } finally {
            if (!committed) resolver.delete(uri, null, null)
        }
    }
