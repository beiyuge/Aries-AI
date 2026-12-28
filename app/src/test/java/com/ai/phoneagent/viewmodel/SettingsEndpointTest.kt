package com.ai.phoneagent.viewmodel

import com.ai.phoneagent.net.providerEndpoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsEndpointTest {
    @Test fun serverAddressesSupportCompatibleAndLocalHosts() {
        assertTrue(providerEndpoint("https://api.example.org:8443/path/v1/") != null)
        assertTrue(providerEndpoint("http://localhost:1234/v1") != null)
        assertTrue(providerEndpoint("http://[::1]:1234/v1") != null)
    }

    @Test fun credentialsEmbeddedInOldAddressesNeverRoundTripInSettingsFrames() {
        listOf(
            "", "file:///tmp/config", "ftp://example.org", "https://",
            "https://username:password@example.org/v1",
            "https://token@example.org", "https://example.org/v1?api_key=test",
            "https://example.org/v1#token",
        ).forEach { assertFalse(providerEndpoint(it) != null) }
    }
}
