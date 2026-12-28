package com.ai.phoneagent.core.automation

import com.ai.phoneagent.data.local.StoredMessageRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutomationHandoffTest {
    @Test fun retryKeepsTheScreenWithoutChangingTheVisibleCommand() {
        for (background in listOf(true, false, null)) {
            val original = StoredMessageRecord("Aries", "打开后台管理", false, automationBackground = background)
            val saved = Json.encodeToString(original)
            val restored = Json.decodeFromString<StoredMessageRecord>(saved).copy(runId = "retry")
            assertEquals(background, restored.automationBackground)
            assertEquals(original.content, restored.content)
        }
    }

    @Test fun legacyTasksDoNotSilentlyChooseTheForeground() {
        val raw = """{"author":"Aries","content":"后台查看天气","isUser":false}"""
        assertNull(Json.decodeFromString<StoredMessageRecord>(raw).automationBackground)
    }
}
