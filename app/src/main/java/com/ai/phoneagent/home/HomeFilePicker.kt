package com.ai.phoneagent.home

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.FilePreview
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.helper.AttachmentManager
import com.ai.phoneagent.viewmodel.ChatViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun AttachmentInfo.displayFile() = FilePreview(
    previewToken, fileName.substringAfterLast('/').substringAfterLast('\\').preview(160),
    fileSize.coerceAtLeast(0L), imageMime != null,
)

/** The original draft owns the result, including across a configuration change.
 * The retained state has no reference to the Activity or its launchers. */
internal class AttachmentIntake(private val scope: CoroutineScope) {
    private class Request(val source: HomeCommand, val owner: AttachmentManager, var photo: File? = null)
    private var pending: Request? = null
    var busy by mutableStateOf(false)
        private set

    fun begin(source: HomeCommand, owner: AttachmentManager): Boolean {
        if (busy || source !in sources) return false
        pending = Request(source, owner)
        busy = true
        return true
    }

    fun preparePhoto(directory: File): File? {
        val request = pending?.takeIf { it.source == HomeCommand.CAMERA && it.photo == null } ?: return null
        return File.createTempFile("camera_", ".jpg", directory).also { request.photo = it }
    }

    fun complete(source: HomeCommand, uris: List<Uri> = emptyList(), saved: Boolean = false) {
        val request = pending?.takeIf { it.source == source } ?: return
        pending = null
        scope.launch {
            try {
                if (source == HomeCommand.CAMERA) {
                    request.photo?.let { file ->
                        if (saved) request.owner.importPhoto(file) else file.delete()
                    }
                } else {
                    uris.distinct().forEach { request.owner.importDocument(it) }
                }
            } finally {
                busy = false
            }
        }
    }

    private companion object {
        val sources = setOf(HomeCommand.CAMERA, HomeCommand.GALLERY, HomeCommand.DOCUMENT)
    }
}

/** Register all contracts in a stable order at Activity creation. */
internal class HomeFilePicker(private val host: ComponentActivity, private val chat: ChatViewModel) {
    private val intake = chat.intake
    private val documents = host.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        intake.complete(HomeCommand.DOCUMENT, it)
    }
    private val images = host.registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) {
        intake.complete(HomeCommand.GALLERY, it)
    }
    private val camera = host.registerForActivityResult(ActivityResultContracts.TakePicture()) {
        intake.complete(HomeCommand.CAMERA, saved = it)
    }
    private val permission = host.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) takePhoto() else fail(HomeCommand.CAMERA, R.string.home_camera_permission)
    }

    fun open(source: HomeCommand): Boolean {
        if (!intake.begin(source, chat.attachments)) return false
        try {
            when (source) {
                HomeCommand.CAMERA -> {
                    if (ContextCompat.checkSelfPermission(host, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED) return takePhoto()
                    permission.launch(Manifest.permission.CAMERA)
                }
                HomeCommand.GALLERY -> images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                HomeCommand.DOCUMENT -> documents.launch(arrayOf("*/*"))
                else -> return fail(source, R.string.home_picker_failed)
            }
        } catch (_: Exception) {
            return fail(source, R.string.home_picker_failed)
        }
        return true
    }

    private fun takePhoto(): Boolean {
        try {
            val file = intake.preparePhoto(host.cacheDir) ?: return false
            camera.launch(FileProvider.getUriForFile(host, "${host.packageName}.fileprovider", file))
            return true
        } catch (_: Exception) {
            return fail(HomeCommand.CAMERA, R.string.ui_v2_camera_failed)
        }
    }

    private fun fail(source: HomeCommand, message: Int): Boolean {
        intake.complete(source)
        Toast.makeText(host, message, Toast.LENGTH_SHORT).show()
        return false
    }
}
