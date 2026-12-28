package com.ai.phoneagent.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.updates.ReleaseEntry
import com.ai.phoneagent.updates.ReleaseRepository
import com.ai.phoneagent.updates.ReleaseUiUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UpdateHistoryUiState(
    val releases: List<ReleaseEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = true,
    val includePrerelease: Boolean = false,
) {
    val visible get() = if (includePrerelease) releases else releases.filterNot { it.isPrerelease }
}

/** GitHub pages are unfiltered. Toggling the local filter during a request
 * must not lose releases or make a page of previews look like the last page. */
class UpdateHistoryViewModel(private val repo: ReleaseRepository) : ViewModel() {
    private val state = MutableStateFlow(UpdateHistoryUiState())
    val uiState = state.asStateFlow()
    private var nextPage = 1

    init { loadMore() }

    fun setIncludePrerelease(include: Boolean) {
        state.update { it.copy(includePrerelease = include) }
    }

    fun loadMore() {
        if (state.value.loading || !state.value.hasMore) return
        state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    repo.fetchReleasePage(page = nextPage, perPage = 20).getOrThrow()
                }
                nextPage++
                state.update {
                    it.copy(
                        releases = (it.releases + page).distinctBy(ReleaseEntry::versionTag),
                        loading = false,
                        hasMore = page.isNotEmpty(),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.update { it.copy(loading = false, error = ReleaseUiUtil.formatError(error)) }
            }
        }
    }
}
