package com.ai.phoneagent.data.preferences

import org.junit.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** DataStore startup and legacy migration are tested in AppPreferencesSecretsTest. */
class DataStoreRepositoryTest {
    @Test
    fun providerKeysAreOnlyResolvedThroughTheSelectedProfile() {
        val names = AppPreferencesRepository::class.java.declaredMethods.map { it.name }
        assertTrue(names.none { it.endsWith("Blocking") })
        assertTrue(names.none { it in setOf("getApiKey", "setApiKey", "getApiKeyFlow", "writeApiConfig") })
        val properties = AppPreferencesRepository::class.members.map { it.name }.toSet()
        for (flow in listOf("providers", "chatProfileFlow", "userAgreementAcceptedFlow",
            "permGuideShownFlow", "themeModeFlow", "themeColorStyleFlow")) {
            assertTrue(flow in properties, "Missing $flow")
        }
    }

    @Test
    fun `AppPreferencesRepository has legacy migration methods`() {
        val methods = AppPreferencesRepository::class.java.declaredMethods.map { it.name }.toSet()

        assertTrue("getLegacyConversationsJson" in methods, "Missing getLegacyConversationsJson")
        assertTrue("setLegacyConversationsJson" in methods, "Missing setLegacyConversationsJson")
        assertTrue("getLegacyActiveConversationId" in methods, "Missing getLegacyActiveConversationId")
        assertTrue("setLegacyActiveConversationId" in methods, "Missing setLegacyActiveConversationId")
    }

    @Test
    fun `AppPreferencesRepository constructor takes Context parameter`() {
        val constructor = AppPreferencesRepository::class.java.constructors.first()
        val paramTypes = constructor.parameterTypes.map { it.simpleName }
        assertTrue("Context" in paramTypes, "Constructor should take Context, got: $paramTypes")
    }

    // ─── Other repositories exist ────────────────────────────────────────────

    @Test
    fun `all DataStore repository classes exist`() {
        assertNotNull(MainUiPreferencesRepository::class)
        assertNotNull(VirtualDisplayConfigRepository::class)
        assertNotNull(AutomationResultsRepository::class)
    }

    @Test
    fun `all repositories take Context in constructor`() {
        val repos = listOf(
            AppPreferencesRepository::class.java,
            MainUiPreferencesRepository::class.java,
            VirtualDisplayConfigRepository::class.java,
            AutomationResultsRepository::class.java,
        )
        for (repo in repos) {
            val paramTypes = repo.constructors.first().parameterTypes.map { it.simpleName }
            assertTrue(
                "Context" in paramTypes,
                "${repo.simpleName} constructor should take Context, got: $paramTypes"
            )
        }
    }
}
