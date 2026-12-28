package com.ai.phoneagent.data.preferences

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ai.phoneagent.data.security.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

typealias ThemeMode = com.ai.phoneagent.core.designsystem.theme.ThemeMode
typealias ThemeColorStyle = com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle

private val Context.appPreferencesDataStore by preferencesDataStore(name = "app_preferences")
private val Context.appSecretsDataStore by preferencesDataStore(name = "app_secrets")
private val Context.legacyAppPreferencesDataStore by preferencesDataStore(name = "app_prefs")

/**
 * 应用主偏好仓库：管理 API 配置（含敏感密钥加密存储）、用户协议、会话持久化、主题外观等设置。
 *
 * 数据分为三个 DataStore：非敏感偏好、敏感密钥（经 [SecretStore] 加密）以及仅作迁移源的旧版混合存储；
 * 公开读写会在旧数据搬迁完成（[migrationReady]）后才开始，避免升级期间读到空值。
 */
class AppPreferencesRepository(
    private val context: Context,
    private val secretStore: SecretStore,
    prefsStoreOverride: DataStore<Preferences>? = null,
    secretsStoreOverride: DataStore<Preferences>? = null,
    legacyStoreOverride: DataStore<Preferences>? = null,
    backgroundMigrationEnabled: Boolean = true,
) {
    private val migrationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val migrationReady = CompletableDeferred<Unit>()

    // 新的非敏感偏好和 secrets 分别落到独立 DataStore；旧 app_prefs 永久只作为迁移源。
    // 这样备份规则可以始终排除旧混合文件，避免首次启动前的备份窗口泄露存量 Key。
    private val prefsStore: DataStore<Preferences> = prefsStoreOverride ?: context.appPreferencesDataStore
    private val secretsStore: DataStore<Preferences> = secretsStoreOverride ?: context.appSecretsDataStore
    private val legacyStore: DataStore<Preferences> = legacyStoreOverride ?: context.legacyAppPreferencesDataStore

    private val readyPrefsFlow: Flow<Preferences> = flow {
        migrationReady.await()
        emitAll(prefsStore.data)
    }
    private val readySecretsFlow: Flow<Preferences> = flow {
        migrationReady.await()
        emitAll(secretsStore.data)
    }

    internal val providers = ProviderVault(
        readyPrefsFlow, readySecretsFlow, secretStore, context::getString, ::editSecrets,
    )

    init {
        // 顺序：先把旧混合 app_prefs 拆到新的非敏感/敏感 DataStore，再加密 legacy secrets。
        // 所有公开读写都会等待 migrationReady，首次升级不会短暂读到空 Key，也不会与搬迁并发写入。
        if (backgroundMigrationEnabled) {
            migrationScope.launch {
                try {
                    val relocated = runCatching { relocateLegacyPreferences() }
                        .onFailure { Log.w(TAG, "Legacy preferences relocation failed; will retry on next launch", it) }
                    runCatching { migrateLegacySecrets() }
                        .onFailure { Log.w(TAG, "Legacy secret migration failed; will retry on next launch", it) }
                    if (relocated.isSuccess) {
                        runCatching {
                            val prefs = prefsStore.data.first()
                            secretsStore.edit { providers.migrate(prefs, it) }
                        }.onFailure { Log.w(TAG, "Provider migration deferred") }
                    }
                } finally {
                    migrationReady.complete(Unit)
                }
            }
        } else {
            migrationReady.complete(Unit)
        }
    }

    private suspend fun editPrefs(transform: suspend (MutablePreferences) -> Unit) {
        migrationReady.await()
        // DataStore executes transforms in the caller context. A UI caller must not
        // leave a pending transform on Main while legacy synchronous readers wait.
        withContext(Dispatchers.IO) { prefsStore.edit(transform) }
    }

    private suspend fun editSecrets(transform: suspend (MutablePreferences) -> Unit) {
        migrationReady.await()
        withContext(Dispatchers.IO) { secretsStore.edit(transform) }
    }

    internal object Keys {
        val apiKey = stringPreferencesKey("api_key")
        val autoglmApiKey = stringPreferencesKey("autoglm_api_key")
        val apiUseThirdParty = booleanPreferencesKey("api_use_third_party")
        val apiUseLocalModel = booleanPreferencesKey("api_use_local_model")
        val apiThirdPartyBaseUrl = stringPreferencesKey("api_third_party_base_url")
        val apiThirdPartyModel = stringPreferencesKey("api_third_party_model")
        val apiLastCheckKey = stringPreferencesKey("api_last_check_key")
        val apiLastCheckSig = stringPreferencesKey("api_last_check_sig")
        val userAgreementAccepted = booleanPreferencesKey("user_agreement_accepted")
        val permGuideShown = booleanPreferencesKey("perm_guide_shown")
        val legacyConversationsJson = stringPreferencesKey("conversations_json")
        val legacyActiveConversationId = longPreferencesKey("active_conversation_id")
        val qwenPendingDownloadIds = stringSetPreferencesKey("qwen_pending_download_ids")
        
        val useAriesApi = booleanPreferencesKey("use_aries_api")
        val ariesApiSectionUnlocked = booleanPreferencesKey("aries_api_section_unlocked")
        val ariesLoggedInUser = stringPreferencesKey("aries_logged_in_user")
        val ariesSelectedModel = stringPreferencesKey("aries_selected_model")
        val ariesApiKey = stringPreferencesKey("aries_api_key")

        // Only the API credential and model choices survive the retired web login.
        val aipingApiKey = stringPreferencesKey("aiping_api_key")
        val useAipingApi = booleanPreferencesKey("use_aiping_api")
        val aipingChatModel = stringPreferencesKey("aiping_chat_model")
        val aipingAutomationModel = stringPreferencesKey("aiping_automation_model")
        val retiredLogin = setOf(
            stringPreferencesKey("aiping_web_access_token"),
            stringPreferencesKey("aiping_account_info"),
            stringPreferencesKey("aiping_logged_in_user"),
        )
        val legacySecrets = setOf(apiKey, autoglmApiKey, ariesApiKey, aipingApiKey, apiLastCheckKey, apiLastCheckSig)

        // ─── Appearance preferences ──────────────────────────────────────────
        val themeMode = stringPreferencesKey("theme_mode")
        val themeColorStyle = stringPreferencesKey("theme_color_style")
        val themeAccent = stringPreferencesKey("theme_accent")
        val amoledDarkEnabled = booleanPreferencesKey("amoled_dark_enabled")
        val dynamicColorEnabled = booleanPreferencesKey("dynamic_color_enabled")
        val chatFontScale = floatPreferencesKey("chat_font_scale")
        val chatFontFamily = stringPreferencesKey("chat_font_family")
        val pencilDefaultsRestored = booleanPreferencesKey("pencil_v2_defaults_restored")
        val codeAutoWrap = booleanPreferencesKey("code_auto_wrap")
        val codeLineNumbers = booleanPreferencesKey("code_line_numbers")
        val codeAutoCollapse = booleanPreferencesKey("code_auto_collapse")
    }

    /**
     * 读取敏感配置。密文解不开时（[SecretStore.ReadResult.Unavailable]/[SecretStore.ReadResult.Corrupt]）
     * 返回空串，但绝不删除存储内容——保留密文让用户重试或重新输入。
     */
    private fun Preferences.readSecret(key: Preferences.Key<String>): String {
        return when (val result = secretStore.decrypt(this[key])) {
            is SecretStore.ReadResult.Available -> result.value
            SecretStore.ReadResult.Missing -> ""
            SecretStore.ReadResult.Unavailable -> {
                Log.w(TAG, "Secret ${key.name} temporarily unavailable; ciphertext kept")
                ""
            }
            SecretStore.ReadResult.Corrupt -> {
                Log.w(TAG, "Secret ${key.name} is corrupted; ciphertext kept for re-entry")
                ""
            }
        }
    }

    /**
     * 写入敏感配置。
     *
     * @return `true` 表示已持久化（空值视为删除，返回 true）；
     *         `false` 表示加密不可用，本次未写入、旧值保留（显式失败，不崩溃）。
     */
    private fun MutablePreferences.writeSecret(key: Preferences.Key<String>, value: String): Boolean {
        if (value.isBlank()) {
            remove(key)
            return true
        }
        val encrypted = secretStore.encrypt(value)
        return if (encrypted != null) {
            this[key] = encrypted
            true
        } else {
            Log.w(TAG, "Encryption unavailable; secret ${key.name} was NOT updated")
            false
        }
    }

    internal val chatProfileFlow: Flow<ChatProfile> = providers.snapshots.map { it.chat }

    val ariesApiSectionUnlockedFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.ariesApiSectionUnlocked] ?: false
        }

    val userAgreementAcceptedFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.userAgreementAccepted] ?: false
        }

    val permGuideShownFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.permGuideShown] ?: false
        }

    val qwenPendingDownloadIdsFlow: Flow<Set<String>> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.qwenPendingDownloadIds] ?: emptySet()
        }

    val themeModeFlow: Flow<String> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.themeMode] ?: "system"
        }

    val themeColorStyleFlow: Flow<String> =
        readyPrefsFlow.map(::resolveThemeColorStyleStorage)

    val amoledDarkEnabledFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.amoledDarkEnabled] ?: true
        }

    val chatFontScaleFlow: Flow<Float> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.chatFontScale] ?: 1.0f
        }

    val chatFontFamilyFlow: Flow<String> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.chatFontFamily] ?: "default"
        }

    val codeAutoWrapFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.codeAutoWrap] ?: true
        }

    val codeLineNumbersFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.codeLineNumbers] ?: true
        }

    val codeAutoCollapseFlow: Flow<Boolean> =
        readyPrefsFlow.map { prefs ->
            prefs[Keys.codeAutoCollapse] ?: false
        }

    suspend fun setAriesApiSectionUnlocked(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.ariesApiSectionUnlocked] = value
        }
    }

    suspend fun getAriesApiSectionUnlocked(): Boolean {
        val prefs = readyPrefsFlow.first()
        return prefs[Keys.ariesApiSectionUnlocked] ?: false
    }

    suspend fun setAriesLoggedInUser(value: String) {
        editPrefs { prefs ->
            if (value.isBlank()) prefs.remove(Keys.ariesLoggedInUser)
            else prefs[Keys.ariesLoggedInUser] = value
        }
    }

    suspend fun getAriesLoggedInUser(): String {
        val prefs = readyPrefsFlow.first()
        return prefs[Keys.ariesLoggedInUser] ?: ""
    }

    suspend fun setAriesSelectedModel(value: String) {
        editPrefs { prefs ->
            if (value.isBlank()) prefs.remove(Keys.ariesSelectedModel)
            else prefs[Keys.ariesSelectedModel] = value
        }
    }

    /**
     * @return `false` 表示加密不可用、本次未保存（旧值保留）。
     */
    suspend fun setAriesApiKey(value: String): Boolean {
        var stored = false
        editSecrets { prefs ->
            stored = prefs.writeSecret(Keys.ariesApiKey, value)
        }
        return stored
    }

    suspend fun getAriesApiKey(): String {
        val prefs = readySecretsFlow.first()
        return prefs.readSecret(Keys.ariesApiKey)
    }

    suspend fun setUserAgreementAccepted(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.userAgreementAccepted] = value
        }
    }

    suspend fun setPermGuideShown(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.permGuideShown] = value
        }
    }

    suspend fun getLegacyConversationsJson(): String? {
        val prefs = readyPrefsFlow.first()
        return prefs[Keys.legacyConversationsJson]
    }

    suspend fun setLegacyConversationsJson(value: String?) {
        editPrefs { prefs ->
            if (value == null) {
                prefs.remove(Keys.legacyConversationsJson)
            } else {
                prefs[Keys.legacyConversationsJson] = value
            }
        }
    }

    suspend fun getLegacyActiveConversationId(defaultValue: Long = -1L): Long {
        val prefs = readyPrefsFlow.first()
        return prefs[Keys.legacyActiveConversationId] ?: defaultValue
    }

    suspend fun setLegacyActiveConversationId(value: Long?) {
        editPrefs { prefs ->
            if (value == null) {
                prefs.remove(Keys.legacyActiveConversationId)
            } else {
                prefs[Keys.legacyActiveConversationId] = value
            }
        }
    }

    suspend fun getQwenPendingDownloadIds(): Set<String> {
        val prefs = readyPrefsFlow.first()
        return prefs[Keys.qwenPendingDownloadIds] ?: emptySet()
    }

    internal suspend fun trackDownloads(ids: List<Long>) {
        if (ids.isEmpty()) return
        editPrefs { prefs ->
            val key = Keys.qwenPendingDownloadIds
            prefs[key] = prefs[key].orEmpty() + ids.map(Long::toString)
        }
    }

    internal suspend fun removeCompletedDownloads(done: Set<String>): Boolean {
        var finished = false
        editPrefs { prefs ->
            val before = prefs[Keys.qwenPendingDownloadIds].orEmpty()
            val remaining = before - done
            finished = before.isNotEmpty() && remaining.isEmpty()
            prefs[Keys.qwenPendingDownloadIds] = remaining
        }
        return finished
    }

    /** Pencil v2 上线时的一次性外观恢复；用户之后的自定义选择不受影响。 */
    suspend fun restorePencilAppearanceOnce() {
        editPrefs { prefs ->
            if (prefs[Keys.pencilDefaultsRestored] != true) {
                prefs[Keys.themeColorStyle] = ThemeColorStyle.DEFAULT.storageKey
                prefs[Keys.themeAccent] = ThemeColorStyle.DEFAULT.storageKey
                prefs[Keys.dynamicColorEnabled] = false
                prefs[Keys.chatFontFamily] = "default"
                prefs[Keys.chatFontScale] = 1f
                prefs[Keys.pencilDefaultsRestored] = true
            }
        }
    }

    suspend fun setThemeColorStyle(value: String) {
        val style = ThemeColorStyle.fromStorage(value)
        editPrefs { prefs ->
            prefs[Keys.themeColorStyle] = style.storageKey
            prefs[Keys.dynamicColorEnabled] = style.isDynamic
            if (!style.isDynamic) {
                prefs[Keys.themeAccent] = style.accentOrDefault.storageKey
            }
        }
    }

    suspend fun setThemeMode(value: String) {
        editPrefs { prefs ->
            prefs[Keys.themeMode] = value
        }
    }

    suspend fun setAmoledDarkEnabled(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.amoledDarkEnabled] = value
        }
    }

    suspend fun setChatFontScale(value: Float) {
        editPrefs { prefs ->
            prefs[Keys.chatFontScale] = value
        }
    }

    suspend fun setChatFontFamily(value: String) {
        editPrefs { prefs ->
            prefs[Keys.chatFontFamily] = value
        }
    }

    suspend fun setCodeAutoWrap(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.codeAutoWrap] = value
        }
    }

    suspend fun setCodeLineNumbers(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.codeLineNumbers] = value
        }
    }

    suspend fun setCodeAutoCollapse(value: Boolean) {
        editPrefs { prefs ->
            prefs[Keys.codeAutoCollapse] = value
        }
    }

    /** 解析主题配色样式的存储值：优先显式设置，其次动态取色开关，最后回退旧 accent 或默认值。 */
    private fun resolveThemeColorStyleStorage(
        prefs: androidx.datastore.preferences.core.Preferences,
    ): String {
        prefs[Keys.themeColorStyle]?.let { return it }
        if (prefs[Keys.dynamicColorEnabled] == true) {
            return ThemeColorStyle.DYNAMIC.storageKey
        }
        return prefs[Keys.themeAccent] ?: ThemeColorStyle.DEFAULT.storageKey
    }

    /**
     * 将历史明文保存的密钥迁移为 AndroidKeyStore 加密存储。
     *
     * **竞态安全**：整个迁移在单次 `edit` 闭包内完成。闭包内先读取当前值，只有当
     * 当前值仍等于启动快照中的 legacy 明文时才加密覆盖——若用户在期间保存了新值
     * （新值必然非 legacy 明文，或与 legacy 不同），该键直接跳过，绝不回写覆盖。
     * 加密后立即在闭包内回读验证，验证失败则恢复原明文，密钥绝不丢失。
     *
     * 幂等，可在每次启动时安全调用。
     *
     * @return 本次成功迁移的键数量。
     */
    suspend fun migrateLegacySecrets(): Int {
        val before = secretsStore.data.first()
        val legacy = linkedMapOf<Preferences.Key<String>, String>()
        for (key in Keys.legacySecrets) {
            val value = before[key]
            if (secretStore.isLegacyPlaintext(value) && value != null) {
                legacy[key] = value
            }
        }
        if (legacy.isEmpty()) return 0

        var migrated = 0
        secretsStore.edit { prefs ->
            for ((key, plain) in legacy) {
                // 竞态守卫：当前值必须仍是启动快照里的 legacy 明文，否则跳过——用户期间已改，绝不覆盖。
                val current = prefs[key]
                if (current != plain) {
                    Log.i(TAG, "Migration skipped for ${key.name}: value changed since snapshot")
                    continue
                }
                val encrypted = secretStore.encrypt(plain)
                if (encrypted == null) {
                    Log.w(TAG, "Migration skipped for ${key.name}: encryption unavailable")
                    continue
                }
                prefs[key] = encrypted
                // 闭包内就地回读验证：密文能解回原明文才算成功，否则恢复原值，绝不丢密钥。
                val stored = prefs[key]
                val verified =
                    stored != null &&
                        !secretStore.isLegacyPlaintext(stored) &&
                        (secretStore.decrypt(stored) as? SecretStore.ReadResult.Available)?.value == plain
                if (!verified) {
                    prefs[key] = plain
                    Log.w(TAG, "Migration rolled back for ${key.name}; original value restored")
                } else {
                    migrated++
                }
            }
        }
        if (migrated > 0) {
            Log.i(TAG, "Migrated $migrated legacy plaintext secret(s) to encrypted storage")
        }
        return migrated
    }

    /**
     * 把历史混合型 `app_prefs` 拆到新的 `app_preferences` 与 `app_secrets`。
     *
     * 旧文件永久列入备份排除清单；非敏感偏好搬到可备份的新文件，secrets 搬到不可备份文件。
     * 所有公开读写都会等待该方法结束，因此首次升级不会先读到空值，也不会与搬迁并发写入。
     * 每一步均为幂等操作：目标已有值时尊重目标值，最后只删除仍等于启动快照的 legacy 项。
     *
     * @return 本次从 legacy 文件移除的条目数。
     */
    private suspend fun relocateLegacyPreferences(): Int {
        val legacySnapshot = legacyStore.data.first()
        val entries = legacySnapshot.asMap()
        // Older previews treated unrecognised fields as ordinary, backup-eligible
        // preferences. Repair that path even after app_prefs has been emptied.
        val ordinary = prefsStore.data.first()
        val privateKeys = Keys.legacySecrets + Keys.retiredLogin
        if (entries.isEmpty() && privateKeys.none { ordinary.contains(it) }) return 0

        secretsStore.edit { target ->
            for (key in Keys.legacySecrets) {
                val value = ordinary[key] ?: legacySnapshot[key] ?: continue
                if (!target.contains(key)) target[key] = value
            }
        }

        prefsStore.edit { target ->
            for (key in privateKeys) {
                if (ordinary.contains(key) && target[key] == ordinary[key]) target.remove(key)
            }
            for ((key, value) in entries) {
                if (key in privateKeys) continue
                putUntypedIfAbsent(target, key, value)
            }
        }

        var removed = 0
        legacyStore.edit { legacy ->
            val current = legacy.asMap()
            for ((key, value) in entries) {
                if (current[key] == value) {
                    removeUntyped(legacy, key)
                    removed++
                }
            }
        }
        if (removed > 0) {
            Log.i(TAG, "Relocated $removed preference(s) out of legacy app_prefs")
        }
        return removed
    }

    @Suppress("UNCHECKED_CAST")
    private fun putUntypedIfAbsent(
        target: MutablePreferences,
        key: Preferences.Key<*>,
        value: Any,
    ) {
        val typedKey = key as Preferences.Key<Any>
        if (!target.contains(typedKey)) target[typedKey] = value
    }

    @Suppress("UNCHECKED_CAST")
    private fun removeUntyped(target: MutablePreferences, key: Preferences.Key<*>) {
        target.remove(key as Preferences.Key<Any>)
    }

    private companion object {
        const val TAG = "AppPreferencesRepo"
    }
}

internal data class ChatProfile(
    val local: Boolean,
    val aries: Boolean,
    val thirdParty: Boolean,
    val endpoint: String,
    val model: String,
    val selected: String,
    val providerId: String = "",
    val keyId: String = "",
    val revision: Long = 0L,
)
