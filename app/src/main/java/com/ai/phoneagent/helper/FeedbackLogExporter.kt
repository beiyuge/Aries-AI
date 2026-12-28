package com.ai.phoneagent.helper

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.core.content.FileProvider
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.FeedbackPart
import com.ai.phoneagent.data.preferences.AutomationResultsRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object FeedbackLogExporter {
    private val emailRegex = Regex("""[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,253}\.[A-Za-z]{2,}""")
    private val phoneRegex = Regex("""(?<!\d)(?:\+?86[- ]?)?1[3-9]\d{9}(?!\d)""")
    private val keyRegex = Regex("""\bsk-[A-Za-z0-9_\-]{8,}""")
    private val quotedSecretRegex = Regex(
        """(?i)("(?:api[-_]?key|token|access_?token|refresh_?token|password|secret|authorization|cookie)"\s*:\s*)"(?:[^"\\]++|\\.)*+"""",
    )
    private val bearerRegex = Regex("""(?i)(bearer\s+)([A-Za-z0-9._\-+/=]+)""")
    private val headerSecretRegex = Regex(
        """(?im)\b(authorization|cookie|set-cookie|x-api-key|api-key|token|access-token|refresh-token|password|secret)\b\s*[:=]\s*([^\r\n]+)""",
    )
    private val querySecretRegex = Regex(
        """(?i)([?&](?:token|access_token|refresh_token|api_key|apikey|secret|password)=)([^&\s]+)""",
    )
    private val jsonSecretRegex = Regex(
        """(?i)("?(?:apiKey|api_key|token|accessToken|access_token|refreshToken|refresh_token|password|secret|authorization|cookie)"?\s*[:=]\s*"?)([^",\s}]+)""",
    )

    /** The preview and the archive always use the same sanitized bytes.
     * Reading a part never writes to disk or grants any app access to a file. */
    internal class Snapshot(logs: String, task: String, environment: String) {
        private val entries = mapOf(
            FeedbackPart.LOGS to ("logcat_current_process.txt" to redactSensitiveText(logs)),
            FeedbackPart.LAST_TASK to ("automation_last_result.txt" to redactSensitiveText(task)),
            FeedbackPart.ENVIRONMENT to ("metadata.txt" to redactSensitiveText(environment)),
        )

        fun preview(part: FeedbackPart) = entries.getValue(part).second

        fun writeTo(output: OutputStream) {
            ZipOutputStream(BufferedOutputStream(output)).use { zip ->
                for ((name, text) in entries.values) writeEntry(zip, name, text)
            }
        }
    }

    internal suspend fun capture(context: Context): Snapshot = withContext(Dispatchers.IO) {
        val lastResult = AutomationResultsRepository(context).resultFlow.first()
        Snapshot(
            collectCurrentProcessLogcat().ifBlank { context.getString(R.string.about_feedback_empty_logs) },
            formatLastResult(context, lastResult), buildMetadata(context, lastResult),
        )
    }

    internal suspend fun exportSanitizedBundle(context: Context, snapshot: Snapshot?): Result<File> =
        withContext(Dispatchers.IO) {
            try {
                val bundle = snapshot ?: capture(context)
                val dir = File(context.cacheDir, "feedback_exports").apply { mkdirs() }
                pruneOldBundles(dir)
                val file = File.createTempFile("aries_feedback_", ".zip", dir)
                try {
                    bundle.writeTo(file.outputStream())
                } catch (e: Exception) {
                    file.delete()
                    throw e
                }
                Result.success(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun shareBundle(
        context: Context,
        file: File,
        chooserTitle: String,
        subject: String,
    ): Result<Unit> = runCatching {
        val authority = "${context.applicationContext.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private suspend fun buildMetadata(
        context: Context,
        lastResult: AutomationResultsRepository.LastResult,
    ): String {
        val packageInfo =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
        val settings = VirtualDisplayConfigRepository(context).automationSettings.first()
        val exportTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val lastRunTime =
            if (lastResult.time > 0L) {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(lastResult.time))
            } else {
                "无"
            }
        return buildString {
            appendLine("exported_at=$exportTime")
            appendLine("package_name=${context.packageName}")
            appendLine("app_version=${packageInfo.versionName.orEmpty()}")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("android=${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("task_auto_start=${settings.autoStart}")
            appendLine("approval_level=${settings.level}")
            appendLine("reasoning_effort=${settings.reasoningEffort}")
            appendLine("last_result_time=$lastRunTime")
            appendLine("redaction=email,phone,token,api_key,cookie,authorization,password")
        }
    }

    private fun formatLastResult(context: Context, lastResult: AutomationResultsRepository.LastResult): String {
        if (lastResult.time <= 0L) {
            return context.getString(R.string.about_feedback_empty_result)
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(lastResult.time))
        return buildString {
            appendLine("time=$time")
            appendLine("status=${lastResult.status}")
            appendLine("success=${lastResult.success}")
            appendLine("steps=${lastResult.steps}")
            appendLine("message=${lastResult.message}")
            appendLine()
            appendLine("log=")
            append(lastResult.log)
        }
    }

    private fun collectCurrentProcessLogcat(): String {
        val processId = Process.myPid().toString()
        return runCatching {
            ProcessBuilder(
                "logcat",
                "-t", "1000",
                "-v",
                "threadtime",
                "--pid=$processId",
            ).redirectErrorStream(true)
                .start()
                .inputStream
                .bufferedReader()
                .use { it.readText().trim() }
        }.getOrDefault("")
    }

    private fun writeEntry(
        zip: ZipOutputStream,
        name: String,
        text: String,
    ) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun pruneOldBundles(exportDir: File) {
        exportDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(4)
            ?.forEach { it.delete() }
    }

    private fun redactSensitiveText(raw: String): String {
        var sanitized = quotedSecretRegex.replace(raw) { it.groupValues[1] + "\"***\"" }
        sanitized = keyRegex.replace(sanitized, "***")
        sanitized = bearerRegex.replace(sanitized) { match ->
            match.groupValues[1] + "***"
        }
        sanitized = headerSecretRegex.replace(sanitized) { match ->
            "${match.groupValues[1]}: ***"
        }
        sanitized = querySecretRegex.replace(sanitized) { match ->
            match.groupValues[1] + "***"
        }
        sanitized = jsonSecretRegex.replace(sanitized) { match ->
            match.groupValues[1] + "***"
        }
        sanitized = emailRegex.replace(sanitized) { match ->
            maskEmail(match.value)
        }
        sanitized = phoneRegex.replace(sanitized) { match ->
            maskPhone(match.value)
        }
        return sanitized
    }

    private fun maskEmail(value: String): String {
        val parts = value.split('@')
        if (parts.size != 2) return "***"
        val name = parts[0]
        val domain = parts[1]
        val maskedName = if (name.length <= 2) "**" else name.take(1) + "***" + name.takeLast(1)
        return "$maskedName@$domain"
    }

    private fun maskPhone(value: String): String {
        val digits = value.filter { it.isDigit() }
        if (digits.length < 7) return "***"
        return digits.take(3) + "****" + digits.takeLast(4)
    }
}
