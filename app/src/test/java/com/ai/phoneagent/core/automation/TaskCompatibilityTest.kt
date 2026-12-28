package com.ai.phoneagent.core.automation

import com.ai.phoneagent.data.local.StoredMessageRecord
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TaskCompatibilityTest {
    @Test fun legacyMessageWithoutTaskIdentityStillLoads() {
        val message = Json.decodeFromString<StoredMessageRecord>("""{"author":"AI","content":"old log","isUser":false}""")
        assertNull(message.runId)
        assertEquals("old log", message.content)
    }

    @Test fun taskIdentitySurvivesPersistence() {
        val message = StoredMessageRecord("AI", "task", false, runId = "run-123")
        assertEquals(message, Json.decodeFromString<StoredMessageRecord>(Json.encodeToString(StoredMessageRecord.serializer(), message)))
    }

    @Test fun waitingAndPausedTasksRemainInteractiveOnlyUntilTerminal() {
        val active = setOf(TaskStatus.RUNNING, TaskStatus.PAUSED, TaskStatus.WAITING_CONFIRM,
            TaskStatus.WAITING_INPUT, TaskStatus.TAKE_OVER, TaskStatus.VERIFY)
        for (status in TaskStatus.entries) {
            assertEquals(status.name, status !in active, status.isTerminal)
        }
    }
}
