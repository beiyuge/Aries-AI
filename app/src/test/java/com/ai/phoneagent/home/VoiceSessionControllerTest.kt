package com.ai.phoneagent.home

import com.ai.phoneagent.automation.VoicePhase
import org.junit.Assert.*
import org.junit.Test

class VoiceSessionControllerTest {
    private val session = VoiceSessionController()
    private fun begin(token: Long): Long {
        session.idle(VoicePhase.MICROPHONE)
        return checkNotNull(session.begin(token))
    }

    @Test fun releaseWithOrWithoutPartialSendsExactlyOnce() {
        for (partial in listOf(true, false)) {
            val id = begin(42)
            assertEquals(VoicePhase.RECORDING, session.phase)
            if (partial) {
                session.partial(id)
                assertEquals(VoicePhase.RECOGNIZING, session.phase)
            }
            assertFalse(session.consume(id))
            assertTrue(session.release(42))
            session.partial(id)
            assertEquals(VoicePhase.FINALIZING, session.phase)
            assertFalse(session.release(42))
            assertTrue(session.consume(id))
            assertFalse(session.consume(id))
            assertTrue(session.clear(id))
        }
    }

    @Test fun permissionDeniedPreparingAndKeyboardDoNotOwnAHold() {
        assertNull(session.begin(1))
        session.idle(VoicePhase.PREPARING)
        assertNull(session.begin(1))
        assertFalse(session.release(1))
        session.idle(VoicePhase.MICROPHONE)
        assertNull(session.begin(0))
        assertFalse(session.release(0))
        assertFalse(session.isActive(0))
    }

    @Test fun cancelAndWatchdogResetPendingSendAndIgnoreLateResults() {
        for (ended in listOf(false, true)) {
            val id = begin(50)
            session.partial(id)
            if (ended) assertTrue(session.release(50))
            assertTrue(session.clear())
            assertEquals(VoicePhase.MICROPHONE, session.phase)
            assertFalse(session.consume(id))
            assertFalse(session.release(50))
            assertFalse(session.clear(id))
            assertFalse(session.active)
        }
    }

    @Test fun staleCallbacksAndPointerEventsCannotStopTheNewRecording() {
        val old = begin(8)
        assertTrue(session.release(8))
        assertTrue(session.clear(old))
        val current = begin(9)
        assertNotEquals(old, current)
        session.partial(old)
        assertFalse(session.clear(old))
        assertFalse(session.release(8))
        assertFalse(session.owns(8))
        assertNull(session.begin(10))
        assertEquals(VoicePhase.RECORDING, session.phase)
        assertFalse(session.consume(current))
        assertTrue(session.release(9))
        assertFalse(session.consume(old))
        assertTrue(session.consume(current))
    }
}
