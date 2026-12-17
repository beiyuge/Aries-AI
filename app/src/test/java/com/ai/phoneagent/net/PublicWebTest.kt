package com.ai.phoneagent.net

import java.net.InetAddress
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicWebTest {
    @Test fun documentsAndRedirectsNeedPublicCredentialFreeHttps() {
        val page = "https://docs.example.org/topic".toHttpUrl()
        assertTrue(PublicWeb.allowed(page))
        assertTrue(PublicWeb.allowed(checkNotNull(page.resolve("/next"))))
        for (url in listOf(
            "http://example.org", "https://abc:def@example.org",
            "https://docs.example.org:8888", "https://localhost/", "https://router.local/",
            "https://private.localhost./", "https://127.0.0.1/", "https://[::1]/", "https://0x7f000001",
        )) {
            assertFalse(url, PublicWeb.allowed(checkNotNull(page.resolve(url))))
        }
    }

    @Test fun everyResolvedAddressMustBePublicIncludingIpv6() {
        for (ip in listOf("8.8.8.8", "1.1.1.1", "2001:4860:4860::8888", "2606:4700:4700::1111")) {
            assertTrue(ip, PublicWeb.publicAddress(InetAddress.getByName(ip)))
        }
        for (ip in listOf(
            "127.0.0.1", "0.0.0.0", "10.0.0.1", "169.254.169.254", "172.16.0.13", "192.168.0.2",
            "100.64.0.2", "192.0.2.1", "198.18.0.5", "198.51.100.7", "203.0.113.9", "239.255.0.1",
            "::", "::1", "::ffff:127.0.0.1", "fc00::1", "fe80::1", "ff02::1", "64:ff9b::1",
            "2001::1", "2001:db8::1", "2002:7f00:1::1", "3fff:123::",
        )) {
            assertFalse(ip, PublicWeb.publicAddress(InetAddress.getByName(ip)))
        }
    }
}
