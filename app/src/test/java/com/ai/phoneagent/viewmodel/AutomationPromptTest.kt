package com.ai.phoneagent.viewmodel

import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AutomationPromptTest {
    @Test fun confirmationUsesOnlyTheLastReviewedValue() = runBlocking {
        val prompt = AlarmPrompt(checkNotNull(AlarmRequest.parse("定个闹钟")))
        assertFalse(prompt.review.valid)
        assertTrue(prompt.edit("0830"))
        val older = prompt.review
        assertTrue(prompt.edit("2462"))
        assertFalse(prompt.confirm(prompt.review, "2462"))
        assertTrue(prompt.edit("0830"))
        assertFalse(prompt.confirm(older, "0830"))
        assertFalse(prompt.confirm(prompt.review, "0831"))
        assertTrue(prompt.confirm(prompt.review, "0830"))
        assertFalse(prompt.edit("1000"))
        assertFalse(prompt.confirm(prompt.review, "0830"))
        assertEquals(LocalTime.of(8, 30), prompt.await()?.toLocalTime())
    }

    @Test fun onlyTheAcceptedHomeFrameCanReleaseTheClockHandoff() = runBlocking {
        for (visible in listOf(true, false)) {
            val alarm = AlarmPrompt(checkNotNull(AlarmRequest.parse("定个闹钟")))
            assertTrue(alarm.edit("1000"))
            val frame = CompletableDeferred<Boolean>()
            val other = CompletableDeferred(true)
            assertFalse(alarm.confirm(alarm.review, "0930", dismissed = other))
            assertTrue(alarm.confirm(alarm.review, "1000", dismissed = frame))
            val pending = async(start = CoroutineStart.UNDISPATCHED) { alarm.awaitDismissal() }
            assertFalse(alarm.confirm(alarm.review, "1000", dismissed = other))
            assertFalse(pending.isCompleted)
            frame.complete(visible)
            assertEquals(visible, pending.await())
        }
    }

    @Test fun aMissingPaintCannotLeaveAnAlarmRunningOrResumeItLate() = runTest {
        val alarm = AlarmPrompt(checkNotNull(AlarmRequest.parse("定个闹钟")))
        assertTrue(alarm.edit("1000"))
        val frame = CompletableDeferred<Boolean>()
        assertTrue(alarm.confirm(alarm.review, "1000", dismissed = frame))
        val decision = async { alarm.awaitDismissal() }
        assertFalse(decision.await())
        frame.complete(true)
        assertFalse(decision.await())
        assertFalse(alarm.confirm(alarm.review, "1000"))
    }

    @Test fun movingTheClockPastAReviewedTimeRequiresAnotherApproval() = runBlocking {
        val alarm = AlarmPrompt(checkNotNull(AlarmRequest.parse("定个早上七点的闹钟")))
        val preview = alarm.review
        val future = LocalDateTime.now().plusDays(2)
        assertFalse(alarm.confirm(preview, preview.input, future))
        assertNotSame(preview, alarm.review)
        assertFalse(alarm.confirm(preview, preview.input, future))
        assertTrue(alarm.confirm(alarm.review, alarm.review.input, future))
        assertEquals(alarm.request.nextOccurrence(LocalTime.of(7, 0), future), alarm.await())
    }

    @Test fun onlyFirstResponseCanFinishAnAlarmRequest() = runBlocking {
        val request = requireNotNull(AlarmRequest.parse("定个闹钟"))
        val prompt = AlarmPrompt(request)
        assertTrue(prompt.edit("0730"))
        assertTrue(prompt.confirm(prompt.review, "0730"))
        assertFalse(prompt.edit("0900"))
        assertFalse(prompt.confirm(prompt.review, "0900"))
        assertFalse(prompt.dismiss())
        assertEquals(LocalTime.of(7, 30), prompt.await()?.toLocalTime())
        assertTrue(TaskStatus.SUBMITTED.isTerminal)
    }

    @Test fun cancelledDialogCannotReplyToTheNextPromptEvenIfTheQuestionIsTheSame() = runBlocking {
        val request = requireNotNull(AlarmRequest.parse("定个闹钟"))
        val old = AlarmPrompt(request)
        assertTrue(old.dismiss())
        val current = AlarmPrompt(request)
        assertNotEquals(current.id, old.id)
        assertFalse(old.edit("1200"))
        assertNull(old.await())
        assertTrue(current.edit("0000"))
        assertTrue(current.confirm(current.review, "0000"))
        assertEquals(LocalTime.MIDNIGHT, current.await()?.toLocalTime())
    }
}
