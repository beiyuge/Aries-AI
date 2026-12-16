package com.ai.phoneagent.ui.updates

import android.content.Context
import android.widget.Toast
import androidx.core.net.toUri
import com.ai.phoneagent.automation.GuideAction
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideRelease
import com.ai.phoneagent.R
import com.ai.phoneagent.feature.updates.BuildConfig
import com.ai.phoneagent.updates.ApkDownloadUtil
import com.ai.phoneagent.updates.ReleaseEntry
import com.ai.phoneagent.updates.ReleaseUiUtil

/** Validate the full 64-bit wire index before converting it to an Android index. */
internal fun <T> List<T>.item(number: Long?): T? =
    if (number == null || number < 0 || number >= size) null else this[number.toInt()]

private fun ReleaseEntry.sources(): List<Pair<String, String>> =
    if (BuildConfig.GITHUB_TOKEN.isBlank()) ReleaseUiUtil.mirroredDownloadOptions(apkUrl) else emptyList()

internal fun ReleaseEntry.project(withNotes: Boolean) = GuideRelease(
    version = versionTag, title = title, date = date, prerelease = isPrerelease,
    sources = sources().map { it.first }, notes = if (withNotes) body else null,
)

internal fun Context.openPublishedUrl(url: String) {
    val uri = url.toUri()
    if (uri.scheme != "https" || uri.host.isNullOrBlank() || !ReleaseUiUtil.openUrl(this, url)) {
        Toast.makeText(this, R.string.about_open_url_failed, Toast.LENGTH_SHORT).show()
    }
}

/** Source labels and download actions are derived from the same native entry.
 * The renderer never selects a URL, an APK name or an authorization header. */
internal fun Context.handleRelease(entry: ReleaseEntry?, action: GuideAction): Boolean {
    entry ?: return false
    if (action.command == GuideCommand.PUBLICATION) {
        openPublishedUrl(entry.releaseUrl)
        return true
    }
    if (action.command != GuideCommand.DOWNLOAD) return false
    val options = entry.sources()
    if (options.size > 1) {
        val selected = options.item(action.source) ?: return false
        openPublishedUrl(selected.second)
        return true
    }
    if (action.source != null) return false
    when {
        BuildConfig.GITHUB_TOKEN.isNotBlank() -> {
            if (!runCatching { ApkDownloadUtil.enqueueApkDownload(this, entry) }.getOrDefault(false)) {
                Toast.makeText(this, R.string.update_download_submit_failed, Toast.LENGTH_SHORT).show()
                openPublishedUrl(entry.releaseUrl)
            }
        }
        options.isEmpty() -> {
            Toast.makeText(this, R.string.update_apk_missing_fallback_release, Toast.LENGTH_SHORT).show()
            openPublishedUrl(entry.releaseUrl)
        }
        else -> openPublishedUrl(options.single().second)
    }
    return true
}
