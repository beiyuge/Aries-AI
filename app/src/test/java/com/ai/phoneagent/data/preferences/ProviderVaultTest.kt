package com.ai.phoneagent.data.preferences

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.ai.phoneagent.data.preferences.AppPreferencesRepository.Keys
import com.ai.phoneagent.net.remoteEndpoint
import com.ai.phoneagent.net.resolvedModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class ProviderVaultTest {
    private val crypto = TestSecretStore()
    private val prefs = MutableStateFlow(emptyPreferences())
    private val secrets = MutableStateFlow(emptyPreferences())
    private fun vault(store: TestSecretStore = crypto) = ProviderVault(
        prefs, secrets, store, getString = { "fixture-$it" },
    ) { transaction ->
        val updated = secrets.value.toMutablePreferences()
        transaction(updated)
        secrets.value = updated.toPreferences()
    }

    @Test fun keysFollowOnlyTheSelectedServiceAcrossRestartAndDeletion() = runBlocking {
        val vault = vault()
        val initial = vault.snapshots.first()
        val official = vault.change(initial.book, "save_key", "dummy-private", "个人")
        val work = vault.change(official.book, "create", "dummy-work", "工作") {
            put("name", "供应商")
            put("endpoint", "https://example.org/v1/")
            put("model", "chat-one")
        }
        assertFalse(secrets.value.toString().contains("dummy-"))
        assertFalse(work.toString().contains("dummy-"))
        assertNull(vault.credential(official.chat))
        assertEquals("dummy-work", vault().credential(work.chat))
        assertEquals("chat-one", work.chat.resolvedModel())
        assertEquals("chat-one", work.chat.resolvedModel(automation = true))
        val another = vault.change(work.book, "save_key", "Bearer dummy-another", "项目")
        assertEquals("dummy-another", vault.credential(another.chat))
        assertEquals(2, another.book.service!!.keys.size)
        val selected = vault.change(another.book, "select_key") { put("id", work.chat.keyId) }
        assertEquals("dummy-work", vault.credential(selected.chat))
        val removed = vault.change(selected.book, "remove_key") { put("id", work.chat.keyId) }
        assertEquals("", vault.credential(removed.chat))
        assertFalse(secrets.value.asMap().keys.any { it.name.endsWith(work.chat.keyId) })
        val back = vault.change(removed.book, "remove")
        assertEquals("dummy-private", vault.credential(back.chat))
        assertNull(vault.credential(official.chat))
        assertEquals(1, back.book.services.size)
        assertEquals(1, secrets.value.asMap().keys.count { it.name.startsWith("provider_key_") })
    }

    @Test fun enabledModelsPersistPerActiveCredentialAndStaleMenusCannotChangeThem() = runBlocking {
        val store = vault()
        val first = store.change(store.snapshots.first().book, "create", "local-test-one", "个人") {
            put("name", "测试服务")
            put("endpoint", "https://example.org/v1/")
            put("model", "chat")
        }
        val enabled = store.change(first.book, "set_enabled_models") {
            put("models", Json.encodeToJsonElement(listOf("chat", "vision")))
        }
        val active = store.change(enabled.book, "activate_model") {
            put("id", enabled.chat.providerId)
            put("model", "vision")
        }
        val spare = store.change(active.book, "save_key", "local-test-two", "工作")
        assertTrue(spare.book.service!!.enabledModels.isEmpty())
        assertTrue(spare.chat.model.isEmpty())
        assertTrue(runCatching {
            store.change(enabled.book, "activate_model") {
                put("id", enabled.chat.providerId)
                put("model", "chat")
            }
        }.exceptionOrNull() is InvalidProvider)
        val restarted = vault()
        val restored = restarted.change(restarted.snapshots.first().book, "select_key") { put("id", first.chat.keyId) }
        assertEquals(listOf("vision", "chat"), restored.book.service!!.enabledModels)
        assertEquals("vision", restored.chat.resolvedModel())
        assertEquals("vision", restored.chat.resolvedModel(automation = true))
        assertEquals("local-test-one", restarted.credential(restored.chat))
        assertFalse(secrets.value.toString().contains("local-test-"))
    }

    @Test fun failedEncryptionStaleActionsAndCrossDestinationChangesAreAtomic() = runBlocking {
        val v = vault()
        val custom = v.change(v.snapshots.first().book, "create", "dummy-private", "旧") {
            put("name","custom")
            put("endpoint","https://example.org/v1/")
            put("model","")
        }
        val before = secrets.value
        val locked = vault(TestSecretStore(false))
        assertTrue(runCatching {
            locked.change(custom.book, "save_key", "dummy-new", "新", custom.chat.keyId)
        }.exceptionOrNull() is VaultLocked)
        assertTrue(runCatching {
            v.change(custom.book, "update") {
                put("name", "custom")
                put("endpoint", "https://another.example/v1/")
            }
        }.exceptionOrNull() is InvalidProvider)
        assertTrue(runCatching { v.change(custom.book, "select") { put("id", "local") } }.isFailure)
        assertEquals(before, secrets.value)
        val latest = v.change(custom.book, "save_key", "dummy-new", "新", custom.chat.keyId)
        assertTrue(runCatching { v.change(custom.book, "remove") }.isFailure)
        assertEquals("dummy-new", v.credential(latest.chat))
        assertNotEquals(latest.chat.keyId, custom.chat.keyId)
        assertTrue(latest.chat.resolvedModel().isEmpty())
        assertFalse(secrets.value.asMap().keys.any { it.name.endsWith(custom.chat.keyId) })
    }

    @Test fun oldSharedKeyIsBoundOnlyToTheLegacyDestination() = runBlocking {
        val legacy = mutablePreferencesOf(
            Keys.apiUseThirdParty to true,
            Keys.apiThirdPartyBaseUrl to "api.example.com/v1",
            Keys.apiThirdPartyModel to "remote-1",
        )
        prefs.value = legacy
        val s = mutablePreferencesOf(Keys.apiKey to crypto.encrypt("dummy-main")!!,
            Keys.autoglmApiKey to crypto.encrypt("dummy-task")!!)
        val v = vault()
        v.migrate(legacy, s)
        v.migrate(legacy, s)
        secrets.value = s
        val state = v.snapshots.first()
        assertEquals("https://api.example.com/v1/", state.chat.remoteEndpoint())
        assertEquals("dummy-main", v.credential(state.chat))
        assertEquals(2, state.book.service!!.keys.size)
        val official = v.change(state.book,"select") { put("id","official") }
        assertEquals("", v.credential(official.chat))
    }

    @Test fun missingLegacyDestinationCannotSendOldCredentialsToTheOfficialService() = runBlocking {
        val legacy = mutablePreferencesOf(
            Keys.apiUseThirdParty to true, Keys.apiThirdPartyModel to "<invalid-model>",
        )
        val migrated = mutablePreferencesOf(Keys.apiKey to crypto.encrypt("dummy-missing-destination")!!)
        val v = vault()
        v.migrate(legacy, migrated)
        prefs.value = legacy
        secrets.value = migrated
        val state = v.snapshots.first()
        assertEquals("", state.chat.remoteEndpoint())
        assertEquals("", state.chat.resolvedModel())
        assertTrue(state.book.service!!.keys.isNotEmpty())
        val official = v.change(state.book, "select") { put("id", "official") }
        assertEquals("", v.credential(official.chat))
    }

    @Test fun oldAccountCredentialMigratesOnceWithoutReachingAPublicService() = runBlocking {
        val p = mutablePreferencesOf(Keys.useAriesApi to true, Keys.ariesLoggedInUser to "user", Keys.ariesApiSectionUnlocked to true)
        val s = mutablePreferencesOf(Keys.apiKey to crypto.encrypt("dummy-account")!!)
        val v = vault()
        v.migrate(p, s)
        prefs.value = p
        secrets.value = s
        val state = v.snapshots.first()
        assertTrue(state.chat.aries)
        assertEquals("dummy-account", v.credential(state.chat))
        assertFalse(s.contains(Keys.apiKey))
        val back = v.change(state.book,"select") { put("id","official") }
        assertEquals("", v.credential(back.chat))
    }
}
