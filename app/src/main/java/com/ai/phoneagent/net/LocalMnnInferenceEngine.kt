package com.ai.phoneagent.net

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.util.Base64InputStream
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.model.ContentPart
import com.alibaba.mnnllm.android.llm.GenerateProgressListener
import com.alibaba.mnnllm.android.llm.LlmSession
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The native session is loaded, used and released under the same lock. */
class LocalMnnInferenceEngine(private val modelScopeModelDownloader: ModelScopeModelDownloader) {
    private val requests = Mutex()
    private var session: LlmSession? = null
    private var config: String? = null

    suspend fun sendChatStreamResult(
        context: Context,
        messages: List<ChatRequestMessage>,
        onReasoningDelta: (String) -> Unit,
        onContentDelta: (String) -> Unit,
        shouldStop: (() -> Boolean)? = null,
    ): Result<Unit> = generate(context, messages, shouldStop, onReasoningDelta, onContentDelta)

    suspend fun sendChatResult(
        context: Context,
        messages: List<ChatRequestMessage>,
        shouldStop: (() -> Boolean)? = null,
    ): Result<String> {
        val content = StringBuilder()
        return generate(context, messages, shouldStop, {}, { content.append(it) }).map {
            // A reasoning-only response is an empty proposal, never an action.
            content.toString().trim()
        }
    }

    suspend fun releaseSession() = withContext(Dispatchers.IO) {
        requests.withLock {
            session?.release()
            session = null
            config = null
        }
    }

    private fun load(context: Context): LlmSession {
        val path = modelScopeModelDownloader.getQwen35ConfigPath(context) ?: throw IOException("Local model unavailable")
        session?.takeIf { config == path }?.let { return it }
        session?.release()
        session = null
        val model = LlmSession(configPath = path, keepHistory = false)
        try {
            model.load()
            model.updateMaxNewTokens(640)
        } catch (failure: Exception) {
            model.release()
            throw failure
        }
        config = path
        session = model
        return model
    }

    private suspend fun generate(
        context: Context, messages: List<ChatRequestMessage>, stop: (() -> Boolean)?,
        reasoning: (String) -> Unit, content: (String) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        try {
            requests.withLock {
                caller.ensureActive()
                if (stop?.invoke() == true) return@withLock
                val app = context.applicationContext
                LocalImages(app).use { files ->
                    val history = messages.mapNotNull { message ->
                        val text = localPrompt(message.content, files::path)
                        if (text.isBlank()) null else message.role to text
                    }
                    if (history.isEmpty()) throw IOException("Empty local prompt")
                    val model = load(app)
                    val started = SystemClock.elapsedRealtime()
                    var state = ""
                    var limited = false
                    var emitted = false
                    fun accept(chunk: String, finish: Boolean) {
                        val raw = NativeAgent.localDelta(state, chunk, SystemClock.elapsedRealtime() - started, finish)
                            ?: throw IOException("Invalid local stream")
                        val delta = Json.decodeFromString<LocalDelta>(raw)
                        state = delta.state
                        limited = delta.limited
                        if (delta.reasoning.isNotEmpty()) { emitted = true; reasoning(delta.reasoning) }
                        if (delta.content.isNotEmpty()) { emitted = true; content(delta.content) }
                    }
                    model.submitFullHistory(history, object : GenerateProgressListener {
                        override fun onProgress(progress: String?): Boolean {
                            if (!caller.isActive || stop?.invoke() == true || limited) return true
                            accept(progress.orEmpty(), false)
                            return limited
                        }
                    })
                    caller.ensureActive()
                    if (stop?.invoke() == true) return@withLock
                    if (!limited) accept("", true)
                    if (!emitted) throw IOException("Empty local model response")
                    if (limited) content("\n\n" + app.getString(R.string.home_local_limited))
                }
            }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
}

@Serializable
private data class LocalDelta(val state: String,
    val reasoning: String, val content: String, val limited: Boolean)

internal fun localPrompt(content: ChatContent, image: (String) -> String): String {
    // Only an actual attachment may emit an MNN file reference.
    fun String.plain() = replace("<img>", "＜img＞", ignoreCase = true).replace("</img>", "＜/img＞", ignoreCase = true)
    return when (content) {
        is ChatContent.Text -> content.text.plain()
        is ChatContent.Multimodal -> content.parts.joinToString("") {
            when (it) {
                is ContentPart.TextPart -> it.text.plain()
                is ContentPart.ImageUrlPart -> "<img>${image(it.imageUrl.url)}</img>"
            }
        }
    }
}

/** Copies are private to one request and removed on success, cancellation and error. */
private class LocalImages(private val app: Context) : java.io.Closeable {
    private val temporary = mutableListOf<File>()
    private val directory by lazy {
        File(app.cacheDir, "local_mnn_images").apply {
            if (!isDirectory && !mkdirs()) throw IOException("Cannot create image cache")
            val cutoff = System.currentTimeMillis() - 86_400_000L
            listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        }
    }

    fun path(address: String): String {
        val source = address.trim()
        if (source.startsWith("data:image/", ignoreCase = true)) {
            val split = source.indexOf(',')
            require(split in 12..100 && source.substring(0, split).endsWith(";base64", true))
            require(source.length - split <= LIMIT * 3 / 2)
            val input = source.substring(split + 1).byteInputStream(Charsets.US_ASCII)
            return copy(Base64InputStream(input, Base64.DEFAULT), source.substring(5, split).substringBefore(';'))
        }
        val uri = Uri.parse(source)
        if (uri.scheme == "content") {
            val mime = app.contentResolver.getType(uri)
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Image unavailable")
            return copy(input, mime)
        }
        require(uri.scheme == null || uri.scheme == "file")
        val file = File(if (uri.scheme == null) source else requireNotNull(uri.path))
        require(file.isFile && file.length() in 1..LIMIT && '<' !in file.path && '>' !in file.path)
        return file.absolutePath
    }

    private fun copy(input: InputStream, mime: String?): String = input.use { stream ->
        val extension = when (mime) {
            "image/png" -> ".png"
            "image/webp" -> ".webp"
            else -> ".jpg"
        }
        val file = File.createTempFile("image", extension, directory)
        temporary.add(file)
        file.outputStream().use { output ->
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                if (total > LIMIT) throw IOException("Image too large")
                output.write(buffer, 0, n)
            }
            if (total == 0L) throw IOException("Empty image")
        }
        file.absolutePath
    }

    override fun close() { temporary.forEach { it.delete() } }

    companion object { private const val LIMIT = 8L * 1024L * 1024L }
}
