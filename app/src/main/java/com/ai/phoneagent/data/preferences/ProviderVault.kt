package com.ai.phoneagent.data.preferences

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.data.preferences.AppPreferencesRepository.Keys
import com.ai.phoneagent.data.security.SecretStore
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.providerEndpoint
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/** Handles, not credentials. These are safe to project into a versioned settings frame. */
@Serializable internal data class KeyHandle(val id: String, val name: String)
@Serializable internal data class RemoteService(
    val id: String,
    val name: String,
    val endpoint: String,
    val model: String,
    val active: String,
    val keys: List<KeyHandle>,
    val enabledModels: List<String> = listOf(model).filter(String::isNotBlank),
    val inactiveModels: Map<String, List<String>> = emptyMap(),
)

@Serializable internal data class ProviderBook(
    val revision: Long,
    val selected: String,
    val services: List<RemoteService>,
) {
    val service get() = services.find { it.id == selected }
    val keyIds get() = services.flatMap { it.keys }.map { it.id }.toSet()
}

internal data class ProviderSnapshot(val book: ProviderBook, val chat: ChatProfile, val unlocked: Boolean)

internal class VaultLocked : IOException()
internal class InvalidProvider : IOException()

/** Metadata and encrypted entries share one excluded-from-backup DataStore transaction.
 * No active key, endpoint or name is copied to a global fallback slot. */
internal class ProviderVault(
    private val preferences: Flow<Preferences>,
    private val secrets: Flow<Preferences>,
    private val crypto: SecretStore,
    private val getString: (Int) -> String,
    private val store: suspend (suspend (MutablePreferences) -> Unit) -> Unit,
) {
    private val registry = stringPreferencesKey("provider_registry_v1")

    private fun checkSlot(id: String) = stringPreferencesKey("provider_check_$id")

    suspend fun checkResult(chat: ChatProfile, signature: String): Boolean? = withContext(Dispatchers.IO) {
        if (chat.keyId.isEmpty()) return@withContext null
        val saved = secrets.first()[checkSlot(chat.keyId)] ?: return@withContext null
        val actual = (crypto.decrypt(saved) as? SecretStore.ReadResult.Available)?.value
        when (actual) {
            "ok:$signature" -> true
            "failed:$signature" -> false
            else -> null
        }
    }

    /** Save status and signature together. A late probe for a replaced key
     * cannot resurrect the key or mark its replacement as working. */
    suspend fun recordCheck(chat: ChatProfile, signature: String, ok: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (chat.keyId.isEmpty()) return@withContext false
        val p = preferences.first()
        val value = crypto.encrypt((if (ok) "ok:" else "failed:") + signature) ?: return@withContext false
        var saved = false
        store { s ->
            if (read(p, s).chat == chat) {
                s[checkSlot(chat.keyId)] = value
                saved = true
            }
        }
        saved
    }

    private fun slot(id: String) = when (id) {
        "legacy-main" -> Keys.apiKey
        "legacy-task" -> Keys.autoglmApiKey
        "legacy-aiping-key" -> Keys.aipingApiKey
        else -> stringPreferencesKey("provider_key_$id")
    }

    /** The old shared key belongs to exactly one destination. If an old Aries
     * login was using it, promote it to the dedicated login slot without decrypting it. */
    internal fun migrate(prefs: Preferences, vault: MutablePreferences) {
        vault[registry]?.let { existing ->
            // Repair an earlier preview without switching the user's current service.
            if (!vault[Keys.aipingApiKey].isNullOrBlank()) {
                val book = Json.decodeFromString<ProviderBook>(existing)
                val updated = book.withAiPing(prefs, vault, activate = false)
                if (updated != book) {
                    vault[registry] = Json.encodeToString(updated.copy(revision = book.revision + 1))
                }
            }
            return
        }
        if (prefs[Keys.useAriesApi] == true && !prefs[Keys.ariesLoggedInUser].isNullOrBlank() &&
            !vault.contains(Keys.ariesApiKey)
        ) {
            vault[Keys.apiKey]?.let {
                vault[Keys.ariesApiKey] = it
                vault.remove(Keys.apiKey)
            }
        }
        vault[registry] = Json.encodeToString(legacy(prefs, vault))
        vault.remove(Keys.apiLastCheckKey)
        vault.remove(Keys.apiLastCheckSig)
    }

    private fun validModel(value: String): Boolean =
        value.isNotBlank() && value.length <= 256 &&
            value.none { it.isISOControl() || it in "<>\u202e\u2066\u2067\u2068\u2069" }

    private fun ProviderBook.withAiPing(p: Preferences, s: Preferences, activate: Boolean): ProviderBook {
        if (s[Keys.aipingApiKey].isNullOrBlank() || services.size >= 64 ||
            services.any { it.id == "legacy-aiping" } || "legacy-aiping-key" in keyIds
        ) return this
        val models = listOfNotNull(
            p[Keys.aipingChatModel]?.trim()?.takeIf(::validModel) ?: "Kimi-K2.6",
            p[Keys.aipingAutomationModel]?.trim()?.takeIf(::validModel),
        ).distinct()
        val base = getString(R.string.provider_aiping)
        val name = generateSequence(1) { it + 1 }
            .map { if (it == 1) base else "$base ($it)" }
            .first { candidate -> services.none { it.name.equals(candidate, ignoreCase = true) } }
        val key = KeyHandle("legacy-aiping-key", getString(R.string.provider_legacy_main_key))
        val service = RemoteService(
            "legacy-aiping", name, "https://aiping.cn/api/v1/", models.first(), key.id, listOf(key), models,
        )
        return copy(services = services + service, selected = if (activate) service.id else selected)
    }

    private fun legacy(p: Preferences, s: Preferences): ProviderBook {
        val custom = p[Keys.apiUseThirdParty] == true
        val keys = buildList {
            if (!s[Keys.apiKey].isNullOrBlank()) {
                add(KeyHandle("legacy-main", getString(R.string.provider_legacy_main_key)))
            }
            if (!s[Keys.autoglmApiKey].isNullOrBlank()) {
                add(KeyHandle("legacy-task", getString(R.string.provider_legacy_task_key)))
            }
        }
        val raw = p[Keys.apiThirdPartyBaseUrl].orEmpty().trim()
        val model = p[Keys.apiThirdPartyModel].orEmpty().trim()
        val selected = when {
            p[Keys.ariesApiSectionUnlocked] == true && p[Keys.useAriesApi] == true -> "aries"
            p[Keys.ariesApiSectionUnlocked] == true && p[Keys.apiUseLocalModel] == true -> "local"
            custom -> "legacy-custom"
            else -> "official"
        }
        val services = buildList {
            val officialKeys = if (custom) emptyList() else keys
            add(RemoteService("official", getString(R.string.provider_official), AutoGlmClient.DEFAULT_BASE_URL,
                AutoGlmClient.DEFAULT_MODEL, officialKeys.firstOrNull()?.id.orEmpty(), officialKeys))
            if (custom || raw.isNotEmpty() || model.isNotEmpty()) {
                val url = when {
                    raw.isEmpty() -> ""
                    "://" in raw -> raw
                    else -> "https://$raw"
                }
                val scoped = if (custom) keys else emptyList()
                // An invalid legacy URL is never sent to the renderer or replaced
                // with a different service while its credential is still present.
                add(RemoteService("legacy-custom", getString(R.string.provider_legacy_custom), providerEndpoint(url).orEmpty(),
                    model.ifEmpty { AutoGlmClient.DEFAULT_MODEL }.takeIf(::validModel).orEmpty(),
                    scoped.firstOrNull()?.id.orEmpty(), scoped))
            }
        }
        return ProviderBook(0, selected, services).withAiPing(p, s, activate = p[Keys.useAipingApi] == true)
    }

    private fun read(p: Preferences, s: Preferences): ProviderSnapshot {
        val stored = s[registry]?.let {
            try { Json.decodeFromString<ProviderBook>(it) }
            catch (_: IllegalArgumentException) { throw IOException("Invalid provider registry") }
        } ?: legacy(p, s)
        val unlocked = p[Keys.ariesApiSectionUnlocked] == true
        val book = if (!unlocked && stored.selected in setOf("local", "aries")) {
            stored.copy(selected = "official")
        } else stored
        val current = book.service
        return ProviderSnapshot(book, ChatProfile(
            local = book.selected == "local", aries = book.selected == "aries",
            thirdParty = current != null && current.id != "official",
            endpoint = current?.endpoint.orEmpty(), model = current?.model.orEmpty(),
            selected = p[Keys.ariesSelectedModel].orEmpty(),
            providerId = book.selected, keyId = current?.active.orEmpty(), revision = book.revision,
        ), unlocked)
    }

    val snapshots = preferences.combine(secrets, ::read).distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Resolve the exact shown revision from a single vault snapshot. An old
     * request cannot accidentally borrow a new endpoint's credential. */
    suspend fun credential(profile: ChatProfile): String? = withContext(Dispatchers.IO) {
        val p = preferences.first()
        val s = secrets.first()
        if (read(p, s).chat != profile) return@withContext null
        val key = when {
            profile.local -> return@withContext ""
            profile.aries -> Keys.ariesApiKey
            profile.keyId.isEmpty() -> return@withContext ""
            else -> slot(profile.keyId)
        }
        when (val result = crypto.decrypt(s[key])) {
            is SecretStore.ReadResult.Available -> result.value.trim()
            SecretStore.ReadResult.Missing -> ""
            else -> throw VaultLocked()
        }
    }

    suspend fun change(
        expected: ProviderBook,
        op: String,
        replacement: String? = null,
        label: String? = null,
        previous: String? = null,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): ProviderSnapshot = withContext(Dispatchers.IO) {
        val p = preferences.first()
        fun id() = UUID.randomUUID().toString()
        val keyId = if (replacement != null) id() else previous
        val key = replacement?.let { AutoGlmClient.normalizeApiKey(it) }
        if (key != null && (key.length !in 1..8192 || key.any { it.code !in 33..126 })) throw InvalidProvider()
        val edit = buildJsonObject {
            put("op", op)
            fields()
            if (op == "create") put("id", id())
            if (previous != null) put("previous", previous)
            if (keyId != null) {
                val name = label?.trim().orEmpty()
                if (name.isBlank()) throw InvalidProvider()
                put("key", Json.encodeToJsonElement(KeyHandle(keyId, name)))
            }
        }
        if (key != null && key.length >= 6 && edit.toString().contains(key)) throw InvalidProvider()
        val request = buildJsonObject {
            put("registry", Json.encodeToJsonElement(expected))
            put("edit", edit)
        }
        val raw = NativeAgent.changeProviders(request.toString()) ?: throw InvalidProvider()
        val next = Json.decodeFromString<ProviderBook>(raw)
        if (next.services.any { it.endpoint.isNotEmpty() && providerEndpoint(it.endpoint) != it.endpoint } ||
            next.selected in setOf("aries", "local") && p[Keys.ariesApiSectionUnlocked] != true ||
            next.keyIds - expected.keyIds != (if (key != null) setOfNotNull(keyId) else emptySet<String>())
        ) throw InvalidProvider()
        val encrypted = key?.let { crypto.encrypt(it) ?: throw VaultLocked() }
        lateinit var result: ProviderSnapshot
        store { s ->
            if (read(p, s).book != expected) throw InvalidProvider()
            if (encrypted != null && keyId != null) s[slot(keyId)] = encrypted
            (expected.keyIds - next.keyIds).forEach {
                s.remove(slot(it))
                s.remove(checkSlot(it))
            }
            s[registry] = raw
            s.remove(Keys.apiLastCheckKey)
            result = read(p, s)
        }
        result
    }
}
