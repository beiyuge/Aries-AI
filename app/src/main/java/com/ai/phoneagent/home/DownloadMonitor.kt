package com.ai.phoneagent.home

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.ai.phoneagent.R
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.net.ModelScopeModelDownloader
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Re-read DownloadManager on each foreground transition, including broadcasts missed while stopped. */
internal class DownloadMonitor(
    private val context: Context,
    private val preferences: AppPreferencesRepository,
    private val downloader: ModelScopeModelDownloader,
) : DefaultLifecycleObserver {
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) refresh.trySend(Unit)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        worker = owner.lifecycleScope.launch {
            launch {
                preferences.qwenPendingDownloadIdsFlow.distinctUntilChanged().collect {
                    if (it.isNotEmpty()) refresh.trySend(Unit)
                }
            }
            for (ignored in refresh) {
                val message = try {
                    withContext(Dispatchers.IO) { checkDownloads() }
                } catch (_: IOException) {
                    null // Retain pending IDs and recheck next time.
                } catch (_: SecurityException) {
                    null
                }
                if (message != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        context.unregisterReceiver(receiver)
        worker?.cancel()
    }

    private suspend fun checkDownloads(): String? {
        val ids = preferences.getQwenPendingDownloadIds().mapNotNull(String::toLongOrNull)
        if (ids.isEmpty()) return null
        val manager = context.getSystemService(DownloadManager::class.java) ?: return null
        val finished = mutableSetOf<String>()
        manager.query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            while (cursor.moveToNext()) {
                when (cursor.getInt(status)) {
                    DownloadManager.STATUS_FAILED, DownloadManager.STATUS_SUCCESSFUL -> finished += cursor.getLong(id).toString()
                }
            }
        }
        if (finished.isEmpty() || !preferences.removeCompletedDownloads(finished)) return null
        return if (downloader.isQwen35ModelReady(context)) context.getString(R.string.m3t_sidebar_qwen_download_complete)
        else context.getString(R.string.m3t_sidebar_qwen_download_failed_format, context.getString(R.string.update_download_failed_unknown))
    }
}
