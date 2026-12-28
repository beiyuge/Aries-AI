package com.ai.phoneagent.viewmodel

import android.app.Activity
import android.app.Application
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.ComposerModels
import com.ai.phoneagent.automation.ModelGroup
import com.ai.phoneagent.automation.ProviderKey
import com.ai.phoneagent.automation.ProviderOption
import com.ai.phoneagent.automation.SettingsConnection
import com.ai.phoneagent.automation.SettingsProvider
import com.ai.phoneagent.core.security.ApiConfigSignature
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.data.preferences.InvalidProvider
import com.ai.phoneagent.data.preferences.ProviderSnapshot
import com.ai.phoneagent.data.preferences.VaultLocked
import com.ai.phoneagent.net.AriesOidcAuthManager
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ModelScopeModelDownloader
import com.ai.phoneagent.net.providerEndpoint
import com.ai.phoneagent.net.remoteEndpoint
import com.ai.phoneagent.net.resolvedModel
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl

class SettingsViewModel(
    application: Application,
    private val prefs: AppPreferencesRepository,
    private val ariesOidcAuthManager: AriesOidcAuthManager,
    private val modelScopeModelDownloader: ModelScopeModelDownloader,
) : AndroidViewModel(application) {
    enum class SettingsPage { Home, ModelApi, Membership, Appearance, Automation }

    var currentPage by mutableStateOf(SettingsPage.Home)
        private set
    private val directory = ProviderDirectory(prefs.providers, viewModelScope)
    private var snapshot by mutableStateOf<ProviderSnapshot?>(null)
    internal val loaded get() = snapshot != null
    internal val unlocked get() = snapshot?.unlocked == true
    internal val showingModels get() = directory.picker != null
    private val testing get() = directory.picker == ProviderDirectory.Picker.TEST
    private var testModel by mutableStateOf<String?>(null)
    private var testPassed by mutableStateOf<Boolean?>(null)

    private fun testOptions(chat: ChatProfile): List<String> = buildSet {
        if (chat.model.isNotBlank()) add(chat.model)
        addAll(snapshot?.book?.service?.enabledModels.orEmpty())
        addAll(directory.listing?.ids.orEmpty())
    }.toList()
    internal var loadFailed by mutableStateOf(false)
        private set
    internal var account by mutableStateOf("")
        private set
    internal var checking by mutableStateOf(false)
        private set
    private var ariesReady by mutableStateOf(false)
    private var signingIn by mutableStateOf(false)
    private var localReady by mutableStateOf(false)
    private var downloading by mutableStateOf(false)
    private var pendingFiles by mutableStateOf(false)
    private var checked by mutableStateOf<Boolean?>(null)
    private var check: Job? = null
    private var restore: Job? = null

    internal val provider get() = when (snapshot?.book?.selected) {
        "aries" -> SettingsProvider.ARIES
        "local" -> SettingsProvider.LOCAL
        "official", null -> SettingsProvider.OFFICIAL
        else -> SettingsProvider.CUSTOM
    }
    internal val providerName get() = snapshot?.book?.service?.name ?: text(
        if (provider == SettingsProvider.LOCAL) R.string.settings_provider_local else R.string.settings_provider_aries,
    )
    internal val model get() = snapshot?.chat?.resolvedModel().orEmpty().ifBlank { text(R.string.settings_model_not_selected) }
    internal val positive get() = when (provider) {
        SettingsProvider.LOCAL -> localReady
        SettingsProvider.ARIES -> ariesReady
        else -> checked == true
    }
    internal val status get() = text(when {
        provider == SettingsProvider.LOCAL -> if (localReady) R.string.m3t_sidebar_local_model_ready
            else R.string.m3t_sidebar_local_model_not_ready
        provider == SettingsProvider.ARIES -> if (ariesReady) R.string.settings_model_api_aries_ready
            else R.string.settings_model_api_aries_login_required
        snapshot?.chat?.keyId.isNullOrEmpty() -> R.string.settings_api_key_missing_entry
        snapshot?.chat?.endpoint.isNullOrEmpty() -> R.string.settings_api_invalid_url
        snapshot?.chat?.model.isNullOrEmpty() -> R.string.settings_select_model_required
        checking && testModel == snapshot?.chat?.model -> R.string.settings_api_checking
        checked == true -> R.string.settings_api_available
        checked == false -> R.string.settings_api_failed
        else -> R.string.m3t_sidebar_api_not_checked
    })

    internal fun connection(): SettingsConnection? {
        val book = snapshot?.book ?: return null
        val local = provider == SettingsProvider.LOCAL
        val listing = directory.listing
        return SettingsConnection(
            unlocked = unlocked, activeProvider = book.selected,
            services = book.services.map { ProviderOption(it.id, it.name, it.endpoint, it.keys.size.toLong()) },
            keys = book.service?.keys.orEmpty().map { ProviderKey(it.id, it.name) },
            activeKey = book.service?.active.orEmpty(),
            downloadLabel = if (local) text(when {
                downloading -> R.string.m3t_sidebar_qwen_download_preparing
                pendingFiles -> R.string.settings_model_downloading
                localReady -> R.string.m3t_sidebar_qwen_download_ready
                else -> R.string.m3t_sidebar_qwen_download
            }) else null,
            canDownload = local && !downloading && !pendingFiles && !localReady,
            signingIn = signingIn, selectedModel = snapshot?.chat?.resolvedModel(),
            enabledModels = book.service?.enabledModels,
            models = when {
                testing -> snapshot?.chat?.let(::testOptions)
                showingModels -> (book.service?.enabledModels.orEmpty() + listing?.ids.orEmpty()).distinct()
                else -> null
            },
            testing = testing, testModel = testModel, testPassed = testPassed,
            loadingModels = directory.loading,
            modelCount = listing?.ids?.size?.toLong()?.takeIf { listing.failure == null },
            discoveryHint = directory.hint?.let { text(it) },
        )
    }

    init {
        restoreSettings()
        viewModelScope.launch {
            prefs.qwenPendingDownloadIdsFlow.distinctUntilChanged().collect { ids ->
                val refresh = pendingFiles && ids.isEmpty()
                pendingFiles = ids.isNotEmpty()
                if (refresh) refreshLocalModelState()
            }
        }
        viewModelScope.launch {
            prefs.ariesApiSectionUnlockedFlow.distinctUntilChanged().collect { enabled ->
                if (loaded && enabled != unlocked) restoreSettings()
                if (!enabled && currentPage == SettingsPage.Membership) openHomePage()
            }
        }
    }

    internal fun restoreSettings() {
        if (restore?.isActive == true || signingIn || checking) return
        loadFailed = false
        restore = viewModelScope.launch {
            try {
                val state = prefs.providers.snapshots.first()
                val user = prefs.getAriesLoggedInUser()
                ariesReady = withContext(Dispatchers.IO) { prefs.getAriesApiKey().isNotBlank() }
                if (account != user) directory.reset()
                account = user
                applySnapshot(state)
            } catch (_: VaultLocked) {
                loadFailed = !loaded
                notify(text(R.string.settings_vault_locked))
            } catch (_: IOException) {
                loadFailed = !loaded
                notify(text(R.string.settings_read_failed))
            }
        }
    }

    private fun applySnapshot(next: ProviderSnapshot) {
        val old = snapshot?.chat
        val chat = next.chat
        if (old != chat) {
            check?.cancel()
            checking = false
            testModel = null
            testPassed = null
            checked = null
        }
        if (old?.providerId != chat.providerId || old.keyId != chat.keyId || old.endpoint != chat.endpoint) {
            directory.reset()
        }
        snapshot = next
        if (old != chat && chat.keyId.isNotEmpty()) {
            check = viewModelScope.launch {
                try {
                    val key = prefs.providers.credential(chat) ?: return@launch
                    val result = prefs.providers.checkResult(chat, signature(key, chat))
                    if (snapshot == next && !checking) checked = result
                } catch (_: IOException) {
                    // Stored checks are optional. Discovery surfaces any credential error.
                }
            }
        }
        if (currentPage == SettingsPage.ModelApi) discover()
    }

    fun openModelApiPage() = navigateTo(SettingsPage.ModelApi)
    fun openHomePage() = navigateTo(SettingsPage.Home)
    fun navigateTo(page: SettingsPage) {
        if (page != SettingsPage.ModelApi) directory.reset()
        currentPage = page
        if (page == SettingsPage.ModelApi) discover()
    }

    internal fun refreshLocalModelState() {
        viewModelScope.launch {
            localReady = withContext(Dispatchers.IO) {
                modelScopeModelDownloader.isQwen35ModelReady(getApplication())
            }
        }
    }

    private suspend fun edit(
        op: String,
        replacement: String? = null,
        label: String? = null,
        previous: String? = null,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): Boolean {
        if (signingIn) return false
        val expected = snapshot?.book ?: return false
        restore?.join()
        if (expected != snapshot?.book) return false
        return try {
            applySnapshot(prefs.providers.change(expected, op, replacement, label, previous, fields))
            true
        } catch (_: InvalidProvider) {
            notify(text(R.string.settings_invalid_provider))
            false
        } catch (_: VaultLocked) {
            notify(text(R.string.settings_api_save_encryption_unavailable))
            false
        }
    }

    internal suspend fun changeProvider(id: String): Boolean {
        if (id in setOf("aries", "local") && !unlocked) return false
        if (id == snapshot?.book?.selected) return true
        if (!edit("select") { put("id", id) }) return false
        if (id == "local") refreshLocalModelState()
        return true
    }

    internal suspend fun saveProvider(
        id: String?, name: String, endpoint: String, model: String, label: String?, credential: String?,
    ): Boolean {
        val url = providerEndpoint(endpoint) ?: return false
        if (!url.toHttpUrl().isHttps && url.toHttpUrl().host !in setOf("localhost","127.0.0.1","::1")) return false
        if (id != null) {
            if (id != snapshot?.book?.service?.id || credential != null || label != null) return false
            return edit("update") { put("name", name.trim()); put("endpoint", url) }
        }
        if ((label == null) != (credential == null)) return false
        val saved = edit("create", credential, label) {
            put("name", name.trim())
            put("endpoint", url)
            put("model", model.trim())
        }
        if (saved && credential != null && currentPage == SettingsPage.ModelApi) showModels()
        return saved
    }

    internal suspend fun saveKey(id: String?, label: String, credential: String?): Boolean {
        if (id == null && credential == null) return false
        val active = id == null || id == snapshot?.chat?.keyId
        val saved = edit("save_key", credential, label, id)
        if (saved && active && credential != null && currentPage == SettingsPage.ModelApi) showModels()
        return saved
    }

    internal suspend fun removeProvider(id: String) =
        id == snapshot?.book?.service?.id && edit("remove")
    internal suspend fun selectKey(id: String) = edit("select_key") { put("id", id) }
    internal suspend fun removeKey(id: String) = edit("remove_key") { put("id", id) }
    internal suspend fun manualModel(id: String) = edit("set_model") { put("model", id.trim()) }

    private fun signature(key: String, chat: ChatProfile) =
        ApiConfigSignature.compute(key, chat.remoteEndpoint(), chat.model, chat.providerId)

    /** A probe never mutates the active model. Only its own exact profile
     * can receive a durable connectivity status. */
    internal fun verify(selection: String = ""): Boolean {
        val chat = snapshot?.chat ?: return false
        if (checking || directory.loading || chat.keyId.isEmpty() || chat.endpoint.isBlank()) return false
        val choices = testOptions(chat)
        val target = when {
            testing && selection in choices -> selection
            showingModels || selection.isNotEmpty() || choices.isEmpty() -> return false
            choices.size > 1 -> {
                directory.picker = ProviderDirectory.Picker.TEST
                return true
            }
            else -> choices.single()
        }
        dismissModels()
        check?.cancel()
        checking = true
        testModel = target
        testPassed = null
        check = viewModelScope.launch {
            try {
                val key = prefs.providers.credential(chat)?.takeIf(String::isNotBlank) ?: return@launch
                val result = AutoGlmClient.checkApiDetailed(apiKey = key, baseUrl = chat.remoteEndpoint(), model = target)
                ensureActive()
                if (chat != snapshot?.chat) return@launch
                testPassed = result.ok
                if (!result.ok) notify(result.statusCode?.let { text(R.string.settings_api_failed_http, it) }
                    ?: text(R.string.settings_api_failed_generic))
                if (target == chat.model) {
                    checked = result.ok
                    if (!prefs.providers.recordCheck(chat, signature(key, chat), result.ok)) {
                        notify(text(R.string.settings_check_not_saved))
                    }
                }
            } catch (_: VaultLocked) {
                notify(text(R.string.settings_vault_locked))
            } catch (_: IOException) {
                notify(text(R.string.settings_check_not_saved))
            } finally {
                if (snapshot?.chat == chat) {
                    checking = false
                    if (testPassed == null) testModel = null
                }
            }
        }
        return true
    }

    internal fun discover(automatic: Boolean = true): Boolean {
        val chat = snapshot?.chat ?: return false
        if (chat.local || if (chat.aries) !ariesReady else chat.keyId.isEmpty()) return false
        directory.load(chat, automatic)
        return true
    }

    internal fun showModels(): Boolean {
        if (!discover()) return false
        directory.picker = ProviderDirectory.Picker.SELECT
        return true
    }

    internal fun dismissModels() { directory.picker = null }

    internal suspend fun enableModels(models: List<String>): Boolean {
        if (directory.picker != ProviderDirectory.Picker.SELECT || directory.loading) return false
        val service = snapshot?.book?.service ?: return false
        val offered = (service.enabledModels + directory.listing?.ids.orEmpty()).toHashSet()
        if (models.size > 2048 || models.any { it !in offered }) return false
        if (models != service.enabledModels && !edit("set_enabled_models") {
                put("models", Json.encodeToJsonElement(models))
            }) return false
        dismissModels()
        return true
    }

    private fun menuServices() = snapshot?.book?.services.orEmpty().filter {
        it.active.isNotEmpty() && it.endpoint.isNotEmpty() && it.enabledModels.isNotEmpty()
    }

    internal fun composerModels(): ComposerModels {
        val book = snapshot?.book
        return ComposerModels(
            revision = book?.revision ?: -1L, loading = !loaded && !loadFailed,
            groups = menuServices().map { ModelGroup(it.name, it.enabledModels, it.id == book?.selected) },
        )
    }

    internal suspend fun activateModel(revision: Long, index: Long, model: String): Boolean {
        val book = snapshot?.book ?: return false
        if (revision != book.revision || index !in 0L until book.services.size.toLong()) return false
        val provider = menuServices().getOrNull(index.toInt()) ?: return false
        if (model !in provider.enabledModels) return false
        if (provider.id == book.selected && model == provider.model) return true
        return edit("activate_model") {
            put("id", provider.id)
            put("model", model)
        }
    }

    internal suspend fun selectModel(id: String): Boolean {
        if (directory.picker != ProviderDirectory.Picker.SELECT || id !in directory.listing?.ids.orEmpty()) return false
        if (provider == SettingsProvider.ARIES && unlocked) {
            prefs.setAriesSelectedModel(id)
            applySnapshot(prefs.providers.snapshots.first())
        } else if (!manualModel(id)) return false
        dismissModels()
        return true
    }

    private fun notify(message: String) = Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show()
    private fun text(resId: Int, vararg args: Any) = getApplication<Application>().getString(resId, *args)

    internal fun download(): Boolean {
        if (provider != SettingsProvider.LOCAL || downloading || pendingFiles || localReady || !unlocked) return false
        downloading = true
        viewModelScope.launch {
            try {
                val result = modelScopeModelDownloader.enqueueQwen35Downloads(getApplication()).getOrNull()
                if (result == null) {
                    notify(text(R.string.m3t_sidebar_qwen_download_failed_format, text(R.string.update_download_failed_unknown)))
                    return@launch
                }
                try {
                    prefs.trackDownloads(result.downloadIds)
                } catch (_: IOException) {
                    // DownloadManager still owns the transfers and their notifications.
                }
                refreshLocalModelState()
                notify(
                    when {
                        result.enqueuedCount > 0 -> text(
                            R.string.m3t_sidebar_qwen_download_summary_format, result.enqueuedCount,
                            result.skippedCount, result.targetDir,
                        )
                        result.skippedCount > 0 -> text(R.string.m3t_sidebar_qwen_download_cached)
                        else -> text(R.string.m3t_sidebar_qwen_download_enqueued)
                    },
                )
            } finally {
                downloading = false
            }
        }
        return true
    }

    internal fun signIn(activity: Activity): Boolean {
        if (!unlocked || provider != SettingsProvider.ARIES || signingIn) return false
        signingIn = true
        viewModelScope.launch {
            try {
                val result = ariesOidcAuthManager.signIn(activity)
                if (!result.success || !unlocked || provider != SettingsProvider.ARIES || result.accessToken.isBlank()) {
                    notify(text(R.string.aries_login_failed))
                    return@launch
                }
                if (!prefs.setAriesApiKey(result.accessToken)) {
                    ariesOidcAuthManager.signOut()
                    notify(text(R.string.settings_api_save_encryption_unavailable))
                    return@launch
                }
                val user = result.displayName.takeUnless { it.isBlank() || it.contains(result.accessToken) }
                    ?: text(R.string.aries_sso_user_display)
                prefs.setAriesLoggedInUser(user)
                account = user
                ariesReady = true
                directory.reset()
                if (currentPage == SettingsPage.ModelApi) discover()
                notify(text(R.string.aries_login_success, user))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify(text(R.string.aries_login_failed))
            } finally {
                signingIn = false
            }
        }
        return true
    }

    internal suspend fun signOut(): Boolean {
        if (!unlocked || provider != SettingsProvider.ARIES || signingIn) return false
        ariesOidcAuthManager.signOut()
        prefs.setAriesLoggedInUser("")
        prefs.setAriesApiKey("")
        account = ""
        ariesReady = false
        directory.reset()
        changeProvider("official")
        notify(text(R.string.aries_logout_success))
        return true
    }

}
