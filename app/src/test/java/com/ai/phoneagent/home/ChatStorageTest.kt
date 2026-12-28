package com.ai.phoneagent.home

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.NativeRuntimeRunner
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.data.local.AriesDatabase
import com.ai.phoneagent.data.local.ConversationEntity
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.ConversationStorageRepository
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.model.ContentPart
import com.ai.phoneagent.helper.AttachmentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(NativeRuntimeRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatStorageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun roomWritesOnlyChangedRowsAndCanDeleteMoreThanOneSqliteBatch() = runBlocking(Dispatchers.IO) {
        val storage = ConversationStorageRepository(app)
        val dao = AriesDatabase.getInstance(app).conversationDao()
        val rows = (1L..1020L).map { ConversationRecord(it, "row $it", emptyList(), it) }
        storage.persistConversations(rows)
        val before = storage.loadConversations()
        assertEquals(rows.asReversed(), before)
        val kept = before.first()
        val changed = before.last().copy(messages = listOf(StoredMessageRecord("AI", "回答", false, structured = true)))
        // An unchanged row must remain byte-identical, including fields a future client added.
        dao.upsertAll(listOf(ConversationEntity(kept.id, kept.title, kept.updatedAt, "[ ]")))
        storage.persistConversations(listOf(kept, changed), before)
        assertEquals(listOf(kept, changed), storage.loadConversations())
        assertEquals("[ ]", dao.getAll().first().messagesJson)
        storage.persistConversations(emptyList())
        assertTrue(dao.getAll().isEmpty())
    }

    @Test fun cameraResultTransfersOnlyOnceToTheOriginalDraftAndCleansCancelledFiles(): Unit = runBlocking {
        val original = AttachmentManager(app)
        val other = AttachmentManager(app)
        coroutineScope {
            val picks = AttachmentIntake(this)
            assertTrue(picks.begin(HomeCommand.CAMERA, original))
            val file = checkNotNull(picks.preparePhoto(app.cacheDir))
            assertNull(picks.preparePhoto(app.cacheDir))
            file.writeBytes(byteArrayOf(1, 2, 3))
            assertFalse(picks.begin(HomeCommand.CAMERA, other))
            picks.complete(HomeCommand.CAMERA, saved = true)
            picks.complete(HomeCommand.CAMERA, saved = false)
        }
        val photo = original.attachments.value.single()
        try {
            assertTrue(other.attachments.value.isEmpty())
            assertTrue(java.io.File(photo.filePath).exists())
            assertEquals(3L, photo.fileSize)
            assertTrue(photo.displayFile().image)
            assertFalse(Json.encodeToString(photo).contains("previewToken"))
        } finally {
            java.io.File(photo.filePath).delete()
        }
        val cancelled = coroutineScope {
            val picks = AttachmentIntake(this)
            assertTrue(picks.begin(HomeCommand.CAMERA, other))
            val file = checkNotNull(picks.preparePhoto(app.cacheDir))
            picks.complete(HomeCommand.CAMERA)
            file
        }
        assertFalse(cancelled.exists())
        assertTrue(other.attachments.value.isEmpty())
    }

    @Test fun filePreviewNeverIncludesPathsOrContentsAndBoundsLongExtensions() {
        val label = "合同." + "文".repeat(155) + "📄".repeat(15)
        val info = AttachmentInfo("content://provider/private/1", "/private/$label", "text/plain", 34, "secret")
        val preview = info.displayFile()
        assertTrue(preview.name.startsWith("合同."))
        assertFalse(preview.name.last().isHighSurrogate())
        assertTrue(preview.name.length <= 160)
        assertFalse(preview.toString().contains("secret"))
        assertFalse(preview.name.contains("private"))
        assertEquals(preview.name, info.copy(fileName = "C:\\private\\$label").displayFile().name)
    }

    @Test fun aPickedPhotoBecomesATypedImagePartWithoutItsFilePath() {
        val file = app.cacheDir.resolve("photo.png")
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val photo = AttachmentInfo(file.path, "photo.png", "application/octet-stream", file.length())
            val payload = AttachmentEncoder(app).buildMessageWithAttachments("图片", listOf(photo), current = true)
            val parts = (payload as ChatContent.Multimodal).parts
            assertEquals(ContentPart.TextPart("图片"), parts.first())
            val url = (parts.last() as ContentPart.ImageUrlPart).imageUrl.url
            assertTrue(url.startsWith("data:image/"))
            assertTrue(url.substringAfter(";base64,", "").isNotEmpty())
            assertFalse(url.contains(file.path))
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    @Test fun unsupportedImageDoesNotSilentlyDropAnAttachmentOrBlockAllSubsequentTurns() {
        val image = AttachmentInfo(app.cacheDir.resolve("missing-photo").path, "图片.JPG", "application/octet-stream", 300)
        val encoder = AttachmentEncoder(app)
        assertEquals("image/jpeg", image.imageMime)
        assertThrows(AttachmentUnavailable::class.java) {
            encoder.buildMessageWithAttachments("看看这张", listOf(image), current = true)
        }
        val previous = encoder.buildMessageWithAttachments("", listOf(image), current = false)
        assertEquals(ChatContent.Multimodal(listOf(ContentPart.TextPart("[历史图片已失效]"))), previous)
        val text = image.copy(fileName = "文档.txt", mimeType = "text/plain", content = "测试内容")
        val message = (encoder.buildMessageWithAttachments("总结", listOf(text), current = true) as ChatContent.Text).text
        assertTrue(message.contains("测试内容"))
        assertFalse(message.contains(text.filePath))
    }
}
