package com.ai.phoneagent.core

import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.config.AgentConfiguration
import org.junit.Assert.*
import org.junit.Test

class CoreModuleTest {
    @Test fun defaultLimitsMatchTheTaskContract() {
        val config = AgentConfiguration.DEFAULT
        assertEquals(100, config.maxSteps)
        assertEquals(3, config.maxModelRetries)
        assertEquals(20000, config.maxContextTokens)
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

    @Test fun gestureCoordinatesAndEditorChecksUseTheSameVisiblePixels() {
        assertEquals(ScreenPoint(150f, 400f), ScreenPoint.parse("500, 500", 300, 800))
        assertEquals(ScreenPoint(500.5f, 35f), ScreenPoint.parse("[500.5, 35]", 1000, 1000))
        assertEquals(ScreenPoint(1079f, 2339f), ScreenPoint.parse("1000,1000", 1080, 2340))
        assertEquals(ScreenPoint(0f, 0f), ScreenPoint.parse("0,0", 1080, 2340))
    }

    @Test fun invalidCoordinatesNeverBecomeARealTap() {
        for (text in listOf(null, "1", "2,3,4", "1001,5", "NaN,200", "200,-1", "500%,300")) {
            assertNull(text, ScreenPoint.parse(text, 1080, 2340))
        }
        assertNull(ScreenPoint.parse("1,2", 0, 0))
    }
}
