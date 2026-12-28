/*
 * Aries AI - Android UI Automation Framework
 * Copyright (C) 2025-2026 ZG0704666
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.ai.phoneagent.data.preferences

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.database.MatrixCursor
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.ai.phoneagent.data.security.SecretStore
import com.ai.phoneagent.home.finishedDownloads
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import com.ai.phoneagent.automation.NativeRuntimeRunner
import com.ai.phoneagent.data.preferences.AppPreferencesRepository.Keys
import org.robolectric.annotation.Config

/** Real Preferences DataStore with AES-GCM and the same Rust reducer as the app. */
@RunWith(NativeRuntimeRunner::class)
@Config(sdk = [35], application = Application::class)
class AppPreferencesSecretsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var secretStore: SecretStore
    private lateinit var prefsStore: DataStore<Preferences>
    private lateinit var secretsStore: DataStore<Preferences>
    private lateinit var legacyStore: DataStore<Preferences>
    private lateinit var repo: AppPreferencesRepository

    @Test
    fun missingSystemDownloadsReleaseTheBatchWithoutClearingNewOrPausedJobs() = runBlocking {
        val columns = arrayOf(DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS)
        repo.trackDownloads(listOf(10L, 11L, 12L, 13L, 14L, 15L))
        val pending = repo.getQwenPendingDownloadIds()
        assertTrue(finishedDownloads(pending) { null }.isEmpty())
        val cursor = MatrixCursor(columns).apply {
            // The system removed cancelled download 10 without a final status.
            newRow().add(11L).add(DownloadManager.STATUS_FAILED)
            newRow().add(12L).add(DownloadManager.STATUS_SUCCESSFUL)
            newRow().add(13L).add(DownloadManager.STATUS_PAUSED)
            newRow().add(14L).add(DownloadManager.STATUS_RUNNING)
            newRow().add(15L).add(DownloadManager.STATUS_PENDING)
        }
        val finished = finishedDownloads(pending) { ids ->
            assertEquals(pending, ids.map(Long::toString).toSet())
            cursor
        }
        assertTrue(cursor.isClosed)
        assertEquals(setOf("10", "11", "12"), finished)
        repo.trackDownloads(listOf(16L))
        assertFalse(repo.removeCompletedDownloads(finished))
        val restored = newRepo(secretStore)
        val remaining = restored.getQwenPendingDownloadIds()
        assertEquals(setOf("13", "14", "15", "16"), remaining)
        assertTrue(restored.removeCompletedDownloads(finishedDownloads(remaining) { MatrixCursor(columns) }))
        assertTrue(restored.qwenPendingDownloadIdsFlow.first().isEmpty())
    }

    @Test
    fun providerSelectionIsReadyBeforeSettingsOpens() = runBlocking {
        prefsStore.edit {
            it[Keys.apiUseThirdParty] = true
            it[Keys.apiUseLocalModel] = true
            it[Keys.useAriesApi] = true
            it[Keys.apiThirdPartyModel] = "custom"
        }
        // Legacy preferences can have multiple toggles. The locked providers must
        // not become active just because the settings screen has not been opened.
        val third = repo.chatProfileFlow.first()
        assertTrue(third.thirdParty)
        assertEquals("custom", third.model)
        assertFalse(third.local || third.aries)
        repo.setAriesApiSectionUnlocked(true)
        val aries = repo.chatProfileFlow.first()
        assertTrue(aries.aries)
        assertFalse(aries.local || aries.thirdParty)
        prefsStore.edit { it[Keys.useAriesApi] = false }
        val local = repo.chatProfileFlow.first()
        assertTrue(local.local)
        assertFalse(local.aries || local.thirdParty)
    }

    @Before
    fun setUp() {
        secretStore = TestSecretStore()
        // 每个测试方法使用独立的 DataStore 文件：进程级单例 DataStore 跨用例共享，
        // 而 TestSecretStore 的 AES key 逐用例随机，混用会让上个用例的密文在本用例
        // 不可解（readSecret 返回空串）或被误判为 legacy 明文，断言变得不确定。
        // 同时关闭后台自动迁移，全部改为显式调用，消除与 init 协程的竞态。
        val dir = tempFolder.newFolder()
        prefsStore = PreferenceDataStoreFactory.create {
            File(dir, "app_preferences.preferences_pb")
        }
        secretsStore = PreferenceDataStoreFactory.create {
            File(dir, "app_secrets.preferences_pb")
        }
        legacyStore = PreferenceDataStoreFactory.create {
            File(dir, "app_prefs.preferences_pb")
        }
        repo = newRepo(secretStore)
    }

    private fun newRepo(store: SecretStore, upgrade: Boolean = false): AppPreferencesRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AppPreferencesRepository(
            context = context,
            secretStore = store,
            prefsStoreOverride = prefsStore,
            secretsStoreOverride = secretsStore,
            legacyStoreOverride = legacyStore,
            backgroundMigrationEnabled = upgrade,
        )
    }

    @Test
    fun `preference and secret writes do not use the UI caller thread`() = runBlocking {
        val caller = Thread.currentThread()
        val threads = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        fun recording(store: DataStore<Preferences>) = object : DataStore<Preferences> {
            override val data = store.data
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                threads.add(Thread.currentThread())
                return store.updateData(transform)
            }
        }
        val isolated = AppPreferencesRepository(
            context = ApplicationProvider.getApplicationContext<Context>(),
            secretStore = secretStore,
            prefsStoreOverride = recording(prefsStore),
            secretsStoreOverride = recording(secretsStore),
            legacyStoreOverride = legacyStore,
            backgroundMigrationEnabled = false,
        )
        isolated.restorePencilAppearanceOnce()
        isolated.setAriesApiKey("dummy-aries")
        isolated.setUserAgreementAccepted(true)
        assertEquals(3, threads.size)
        assertTrue(threads.all { it !== caller })
        assertTrue(isolated.userAgreementAcceptedFlow.first())
    }

    @Test
    fun `Pencil restore resets appearance once and preserves later choices and other settings`() = runBlocking {
        repo.setThemeColorStyle(ThemeColorStyle.FOREST.storageKey)
        repo.setChatFontFamily("serif")
        repo.setChatFontScale(1.4f)
        repo.setThemeMode("dark")
        repo.setAmoledDarkEnabled(true)
        repo.restorePencilAppearanceOnce()
        assertEquals(ThemeColorStyle.DEFAULT.storageKey, repo.themeColorStyleFlow.first())
        assertEquals("default", repo.chatFontFamilyFlow.first())
        assertEquals(1f, repo.chatFontScaleFlow.first())
        assertEquals("dark", repo.themeModeFlow.first())
        assertTrue(repo.amoledDarkEnabledFlow.first())
        repo.setThemeColorStyle(ThemeColorStyle.OCEAN.storageKey)
        repo.setChatFontFamily("monospace")
        repo.restorePencilAppearanceOnce()
        assertEquals(ThemeColorStyle.OCEAN.storageKey, newRepo(secretStore).themeColorStyleFlow.first())
        assertEquals("monospace", newRepo(secretStore).chatFontFamilyFlow.first())
    }

    @Test
    fun credentialsAndHealthChecksAreEncryptedAndRemovedTogether() = runBlocking {
        val vault = repo.providers
        val first = vault.change(vault.snapshots.first().book, "save_key", "sample-primary", "个人")
        assertTrue(vault.recordCheck(first.chat, "sample-signature", true))
        assertFalse(secretsStore.data.first().asMap().values.any { it.toString().contains("sample-") })
        assertFalse(prefsStore.data.first().asMap().values.any { it.toString().contains("sample-") })
        assertEquals("sample-primary", vault.credential(first.chat))
        assertEquals(true, vault.checkResult(first.chat,"sample-signature"))
        assertEquals(null, vault.checkResult(first.chat,"different"))
        val removed = vault.change(first.book, "remove_key") { put("id", first.chat.keyId) }
        assertEquals("", vault.credential(removed.chat))
        assertFalse(vault.recordCheck(first.chat,"late",true))
        assertEquals(null, vault.checkResult(first.chat,"sample-signature"))
        assertTrue(secretsStore.data.first().asMap().keys.none { it.name.contains(first.chat.keyId) })
    }

    @Test
    fun inaccessibleKeystoreDoesNotOverwriteExistingValues() = runBlocking {
        val v = repo.providers
        val saved = v.change(v.snapshots.first().book,"save_key","sample-original","个人")
        val broken = newRepo(TestSecretStore(false)).providers
        assertTrue(runCatching {
            broken.change(saved.book,"save_key","sample-next","新", saved.chat.keyId)
        }.exceptionOrNull() is VaultLocked)
        assertFalse(broken.recordCheck(saved.chat,"test",true))
        assertEquals("sample-original", v.credential(saved.chat))
    }

    @Test
    fun legacyPlaintextIsReencryptedAndMigrationIsIdempotent() = runBlocking {
        secretsStore.edit { s ->
            s[Keys.apiKey] = "sample-legacy"
            s[Keys.apiLastCheckKey] = "sample-legacy"
            s[Keys.apiLastCheckSig] = "sample-signature"
        }
        assertEquals(3, repo.migrateLegacySecrets())
        val payload = secretsStore.data.first()
        assertTrue(payload.asMap().values.none { it.toString().startsWith("sample-") })
        assertEquals(SecretStore.ReadResult.Available("sample-legacy"), secretStore.decrypt(payload[Keys.apiKey]))
        assertEquals(SecretStore.ReadResult.Available("sample-signature"), secretStore.decrypt(payload[Keys.apiLastCheckSig]))
        assertEquals(0, repo.migrateLegacySecrets())
    }

    @Test
    fun rerunningLegacyMigrationNeverOverwritesTheReplacement() = runBlocking {
        secretsStore.edit { it[Keys.apiKey] = "sample-legacy" }
        assertEquals(1, repo.migrateLegacySecrets())
        val v = repo.providers
        val old = v.snapshots.first()
        val updated = v.change(old.book,"save_key","sample-new","个人", old.chat.keyId)
        assertEquals(0, repo.migrateLegacySecrets())
        assertEquals("sample-new", v.credential(updated.chat))
        assertFalse(secretsStore.data.first().contains(Keys.apiKey))
    }

    @Test
    fun alphaUpgradeKeepsAiPingCredentialsOutOfBackupsAndOtherProviders() = runBlocking {
        legacyStore.edit {
            it[booleanPreferencesKey("use_aiping_api")] = true
            it[stringPreferencesKey("aiping_api_key")] = "sample-ping"
            it[stringPreferencesKey("aiping_web_access_token")] = "sample-login"
            it[stringPreferencesKey("aiping_account_info")] = "sample-account"
            it[stringPreferencesKey("aiping_logged_in_user")] = "sample-user"
            it[stringPreferencesKey("aiping_chat_model")] = "chat-model"
            it[stringPreferencesKey("aiping_automation_model")] = "vision-model"
            it[Keys.apiKey] = "sample-main"
            it[Keys.apiThirdPartyBaseUrl] = "https://unrelated.example/v1/"
            it[Keys.themeMode] = "dark"
        }
        val upgraded = newRepo(secretStore, upgrade = true)
        val state = upgraded.providers.snapshots.first()
        assertTrue(legacyStore.data.first().asMap().isEmpty())
        assertEquals("dark", upgraded.themeModeFlow.first())
        for (data in listOf(prefsStore, secretsStore)) {
            assertFalse(data.data.first().asMap().values.any { it.toString().contains("sample-") })
        }
        assertEquals("https://aiping.cn/api/v1/", state.chat.endpoint)
        assertEquals("AI Ping", state.book.service?.name)
        assertEquals("原有密钥", state.book.service?.keys?.single()?.name)
        assertEquals("自定义 API", state.book.services.single { it.id == "legacy-custom" }.name)
        assertEquals(listOf("chat-model", "vision-model"), state.book.service?.enabledModels)
        assertEquals("sample-ping", upgraded.providers.credential(state.chat))
        val official = upgraded.providers.change(state.book, "select") { put("id", "official") }
        assertEquals("智谱官方", official.book.service?.name)
        assertEquals("sample-main", upgraded.providers.credential(official.chat))
        val restored = newRepo(secretStore, upgrade = true).providers
        assertEquals(official, restored.snapshots.first())
    }

    @Test
    fun repairsEarlierPreviewOnceWithoutReplacingTheSelectedProviderOrRestoringDeletedKeys() = runBlocking {
        val existing = repo.providers.change(repo.providers.snapshots.first().book, "create", "sample-custom", "个人") {
            put("name", "AI Ping")
            put("endpoint", "https://unrelated.example/v1/")
            put("model", "custom")
        }
        prefsStore.edit {
            it[booleanPreferencesKey("use_aiping_api")] = true
            it[stringPreferencesKey("aiping_api_key")] = "sample-stranded"
            it[stringPreferencesKey("aiping_web_access_token")] = "sample-session"
            it[stringPreferencesKey("aiping_chat_model")] = "<invalid>"
        }
        val fixed = newRepo(secretStore, upgrade = true).providers
        val current = fixed.snapshots.first()
        assertFalse(prefsStore.data.first().asMap().values.any { it.toString().contains("sample-") })
        assertEquals(existing.book.selected, current.book.selected)
        assertEquals("sample-custom", fixed.credential(current.chat))
        val ping = current.book.services.single { it.endpoint == "https://aiping.cn/api/v1/" }
        assertFalse(ping.name.equals("AI Ping", ignoreCase = true))
        val selected = fixed.change(current.book, "select") { put("id", ping.id) }
        assertEquals("sample-stranded", fixed.credential(selected.chat))
        assertEquals("Kimi-K2.6", selected.chat.model)
        val removed = fixed.change(selected.book, "remove")
        assertEquals(removed, newRepo(secretStore, upgrade = true).providers.snapshots.first())
    }

    @Test
    fun retiredWebSessionWithoutAnApiKeyCannotBecomeAProviderCredential() = runBlocking {
        legacyStore.edit {
            it[booleanPreferencesKey("use_aiping_api")] = true
            it[stringPreferencesKey("aiping_web_access_token")] = "sample-session-only"
        }
        val upgraded = newRepo(secretStore, upgrade = true).providers
        val state = upgraded.snapshots.first()
        assertTrue(state.book.keyIds.isEmpty())
        assertEquals("", upgraded.credential(state.chat))
        for (store in listOf(legacyStore, prefsStore, secretsStore)) {
            assertFalse(store.data.first().asMap().values.any { it.toString().contains("sample-session-only") })
        }
    }

    @Test
    fun `首次升级立即读取_等待旧混合存储拆分完成`() = runBlocking {
        legacyStore.edit { legacy ->
            legacy[stringPreferencesKey("api_key")] = "sk-upgrade"
            legacy[stringPreferencesKey("api_last_check_sig")] = "sig-upgrade"
            legacy[booleanPreferencesKey("api_use_third_party")] = true
            legacy[stringPreferencesKey("theme_mode")] = "dark"
        }

        val upgradingRepo = newRepo(secretStore, upgrade = true)

        val selected = upgradingRepo.chatProfileFlow.first()
        assertEquals("sk-upgrade", upgradingRepo.providers.credential(selected))
        assertTrue(selected.thirdParty)
        assertFalse(secretsStore.data.first().contains(Keys.apiLastCheckSig))
        assertEquals("dark", upgradingRepo.themeModeFlow.first())
        assertTrue("legacy app_prefs 迁移完成后应清空", legacyStore.data.first().asMap().isEmpty())
    }
}
