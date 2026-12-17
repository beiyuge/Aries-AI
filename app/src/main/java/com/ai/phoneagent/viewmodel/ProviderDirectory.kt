package com.ai.phoneagent.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ai.phoneagent.R
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.data.preferences.ProviderVault
import com.ai.phoneagent.net.ListingFailure
import com.ai.phoneagent.net.ModelDirectory
import com.ai.phoneagent.net.ModelListing
import com.ai.phoneagent.net.remoteEndpoint
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** The listing is scoped to one provider/key. A late callback must never
 * populate another editor, including when the user switches A -> B -> A. */
internal class ProviderDirectory(
    private val vault: ProviderVault,
    private val scope: CoroutineScope,
) {
    enum class Picker { SELECT, TEST }
    var picker by mutableStateOf<Picker?>(null)
    var loading by mutableStateOf(false)
        private set
    var listing by mutableStateOf<ModelListing?>(null)
        private set
    private var request: Job? = null
    private var generation = 0L

    val hint get() = when (listing?.failure) {
        ListingFailure.AUTH -> R.string.provider_listing_auth
        ListingFailure.UNSUPPORTED -> R.string.provider_listing_unsupported
        ListingFailure.LIMITED -> R.string.provider_listing_limited
        ListingFailure.INVALID -> R.string.provider_listing_invalid
        ListingFailure.NETWORK -> R.string.provider_listing_network
        ListingFailure.INSECURE -> R.string.provider_listing_insecure
        ListingFailure.LOCKED -> R.string.settings_vault_locked
        null -> if (listing?.ids?.isEmpty() == true) R.string.provider_listing_empty else null
    }

    fun reset() {
        request?.cancel()
        generation++
        picker = null
        listing = null
        loading = false
    }

    fun load(profile: ChatProfile, automatic: Boolean) {
        if (loading || automatic && listing != null || profile.local ||
            !profile.aries && profile.keyId.isEmpty()) return
        val token = ++generation
        loading = true
        request = scope.launch {
            try {
                val key = vault.credential(profile) ?: return@launch
                val result = ModelDirectory.list(profile.remoteEndpoint(), key, automatic)
                ensureActive()
                if (token == generation) listing = result
            } catch (_: IOException) {
                if (token == generation) listing = ModelListing(failure = ListingFailure.LOCKED)
            } finally {
                if (token == generation) loading = false
            }
        }
    }
}
