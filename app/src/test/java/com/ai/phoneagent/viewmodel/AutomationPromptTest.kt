package com.ai.phoneagent.viewmodel

import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutomationPromptTest {
    @Test fun onlyFirstResponseCanFinishAnAlarmRequest() = runBlocking {
        val request = requireNotNull(AlarmRequest.parse("定个闹钟"))
        val prompt = AlarmPrompt(request)
        assertTrue(prompt.answer(LocalTime.of(7, 30)))
        assertFalse(prompt.answer(LocalTime.of(9, 0)))
        assertFalse(prompt.dismiss())
        assertEquals(LocalTime.of(7, 30), prompt.await())
        assertTrue(TaskStatus.SUBMITTED.isTerminal)
    }

    @Test fun cancelledDialogCannotReplyToTheNextPromptEvenIfTheQuestionIsTheSame() = runBlocking {
        val request = requireNotNull(AlarmRequest.parse("定个闹钟"))
        val old = AlarmPrompt(request)
        assertTrue(old.dismiss())
        val current = AlarmPrompt(request)
        assertNotEquals(current.id, old.id)
        assertFalse(old.answer(LocalTime.NOON))
        assertNull(old.await())
        assertTrue(current.answer(LocalTime.MIDNIGHT))
        assertEquals(LocalTime.MIDNIGHT, current.await())
    }
}
