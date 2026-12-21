package com.ai.phoneagent.helper

import com.ai.phoneagent.automation.FeedbackPart
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class FeedbackLogExporterTest {
    @Test fun onlyTheSanitizedPreviewCanBeSharedAndAllThreeFilesAreIdenticalToIt() {
        val snapshot = FeedbackLogExporter.Snapshot(
            "应用日志\nAuthorization: Bearer exampleAuthorization\nCookie: abc=cookieSecret\n联系 aries@example.org",
            "steps=3\nmessage=手机号 13812345678\n地址 https://example.org/?api_key=myTestKey123&limit=1",
            "approval_level=SMART\n{\"password\":\"a private phrase\"}\n诊断 sk-sampleCredential90123",
        )
        val bytes = ByteArrayOutputStream().also(snapshot::writeTo).toByteArray()
        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().decodeToString()
            }
        }
        assertEquals(3, entries.size)
        assertEquals(snapshot.preview(FeedbackPart.LOGS), entries["logcat_current_process.txt"])
        assertEquals(snapshot.preview(FeedbackPart.LAST_TASK), entries["automation_last_result.txt"])
        assertEquals(snapshot.preview(FeedbackPart.ENVIRONMENT), entries["metadata.txt"])
        val combined = entries.values.joinToString()
        for (secret in listOf("exampleAuthorization", "cookieSecret", "aries@example.org", "13812345678",
            "myTestKey123", "private phrase", "sampleCredential90123")) {
            assertFalse(secret, secret in combined)
        }
        assertFalse("myT***23" in combined || "abc***et" in combined)
        assertTrue("steps=3" in combined && "approval_level=SMART" in combined && "应用日志" in combined)
    }
}
