package com.ai.phoneagent.core

import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import org.junit.Assert.*
import org.junit.Test

class CoreModuleTest {
    @Test fun storedOutcomesCannotBringBackALiveOrUnknownState() {
        for (status in TaskStatus.entries) {
            val expected = if (status.isTerminal) status else TaskStatus.INTERRUPTED
            assertEquals(expected, TaskStatus.restoredOutcome(status.name))
        }
        assertEquals(TaskStatus.INTERRUPTED, TaskStatus.restoredOutcome("OLD_STATE"))
        assertEquals(TaskStatus.INTERRUPTED, TaskStatus.restoredOutcome(""))
    }

    @Test fun androidDefersToTheEngineForDefaultBudgets() {
        val config = AgentConfiguration.DEFAULT
        assertNull(config.idleTimeoutMs)
        assertFalse(config.isolated)
        assertTrue(config.copy(screenMode = ScreenMode.VIRTUAL).isolated)
    }

    @Test fun oneWindowWaitAfterEachCanonicalGesture() {
        val config = AgentConfiguration.DEFAULT
        assertEquals(2200L, config.getAwaitWindowTimeoutMs("launch"))
        assertEquals(1200L, config.getAwaitWindowTimeoutMs("type"))
        for (name in listOf("tap", "longpress", "doubletap")) {
            assertEquals(1400L, config.getAwaitWindowTimeoutMs(name))
        }
        assertEquals(1600L, config.getAwaitWindowTimeoutMs("swipe"))
    }

    @Test fun gestureAndEditorPixelsStayWithinTheObservedDisplay() {
        assertTrue(ScreenPoint(0, 0).fits(1080, 2340))
        assertTrue(ScreenPoint(1079, 2339).fits(1080, 2340))
        assertFalse(ScreenPoint(1080, 2340).fits(1080, 2340))
        assertFalse(ScreenPoint(0, 0).fits(0, 0))
    }

    @Test fun invalidCoordinatesNeverBecomeARealTap() {
        for (point in listOf(ScreenPoint(-1, 20), ScreenPoint(200, -1), ScreenPoint(1080, 100), ScreenPoint(1, 2340))) {
            assertFalse(point.fits(1080, 2340))
        }
    }
}
