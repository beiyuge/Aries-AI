package com.ai.phoneagent.viewmodel

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.BuildConfig
import com.ai.phoneagent.core.common.VersionComparator
import com.ai.phoneagent.core.prompt.MainChatPromptRepository
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.R
import com.ai.phoneagent.updates.ReleaseEntry
import com.ai.phoneagent.updates.ReleaseRepository
import com.ai.phoneagent.updates.ReleaseUiUtil
import com.ai.phoneagent.updates.UpdateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AboutUiState(
    val version: String,
    val promptVersion: String = "",
    val checking: Boolean = false,
    val current: Boolean = false,
    val available: ReleaseEntry? = null,
    val error: String? = null,
)

/** Preserve the two independent developer shortcuts across screen refreshes. */
private class TapCounter(private val target: Int) {
    private var last = 0L
    private var count = 0

    fun reached(): Boolean {
        val now = SystemClock.elapsedRealtime()
        count = if (now - last <= 1_200L) count + 1 else 1
        last = now
        if (count < target) return false
        count = 0
        return true
    }
}

class AboutViewModel(
    application: Application,
    private val releaseRepo: ReleaseRepository,
    private val prefs: AppPreferencesRepository,
) : AndroidViewModel(application) {
    private val state = MutableStateFlow(AboutUiState(BuildConfig.VERSION_NAME.trim().removePrefix("v")))
    val uiState = state.asStateFlow()
    private val developer = TapCounter(5)
    private val alias = TapCounter(20)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val prompt = MainChatPromptRepository.getMainChatSystemPromptVersion(application)
            state.update { it.copy(promptVersion = prompt) }
        }
    }

    fun handleDeveloperTap() {
        val context = getApplication<Application>()
        if (!developer.reached()) {
            Toast.makeText(context, R.string.about_thanks, Toast.LENGTH_SHORT).show()
            return
        }
        val shared = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val key = "local_model_download_button_visible"
        val visible = !shared.getBoolean(key, false)
        shared.edit().putBoolean(key, visible).apply()
        val label = if (visible) R.string.about_local_model_download_button_shown
            else R.string.about_local_model_download_button_hidden
        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
    }

    fun handleAliasTap() {
        if (!alias.reached()) return
        viewModelScope.launch {
            val unlocked = !prefs.getAriesApiSectionUnlocked()
            prefs.setAriesApiSectionUnlocked(unlocked)
            val label = if (unlocked) R.string.aries_api_section_unlocked else R.string.aries_api_section_locked
            Toast.makeText(getApplication<Application>(), label, Toast.LENGTH_SHORT).show()
        }
    }

    fun checkForUpdates() {
        if (state.value.checking) return
        state.update { it.copy(checking = true, current = false, available = null, error = null) }
        viewModelScope.launch {
            try {
                val latest = withContext(Dispatchers.IO) {
                    releaseRepo.fetchLatestReleaseResilient(includePrerelease = false).getOrThrow()
                }
                when {
                    latest == null -> state.update {
                        it.copy(checking = false, error = getApplication<Application>().getString(R.string.about_no_release_found))
                    }
                    VersionComparator.compare(latest.version, state.value.version) > 0 -> {
                        UpdateStore.saveLatest(getApplication<Application>(), latest)
                        state.update { it.copy(checking = false, available = latest) }
                    }
                    else -> state.update { it.copy(checking = false, current = true) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.update { it.copy(checking = false, error = ReleaseUiUtil.formatError(error)) }
            }
        }
    }
}
