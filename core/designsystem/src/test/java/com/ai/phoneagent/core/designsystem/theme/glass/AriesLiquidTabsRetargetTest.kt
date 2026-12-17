package com.ai.phoneagent.core.designsystem.theme.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.down
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.up
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.emptyBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AriesLiquidTabsRetargetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `latest tap wins when returning to settled tab before animation finishes`() {
        val harness = setTabs()

        tap(2, 50)
        tap(0, 80)
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()

        assertEquals(0f, sliderPosition(), 0.01f)
        assertEquals(listOf(2, 0), harness.requests)
    }

    @Test
    fun `retarget carries the in flight spring velocity into the new animation`() {
        setTabs()

        tap(2, 80)
        tap(0, 16)

        assertTrue("retarget discarded the in-flight velocity", kotlin.math.abs(retargetVelocity()) > 0.01f)
    }

    @Test
    fun `repeated tap on the same in flight target does not restart the spring`() {
        val harness = setTabs()

        tap(2, 80)
        val positionBeforeRepeat = sliderPosition()
        tap(2, 16)
        assertTrue(sliderPosition() >= positionBeforeRepeat)

        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        assertEquals(2f, sliderPosition(), 0.01f)
        assertEquals(listOf(2, 2), harness.requests)
    }

    @Test
    fun `latest of several rapid taps wins`() {
        val harness = setTabs()

        tap(2, 50)
        tap(1, 80)
        tap(0, 120)
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()

        assertEquals(0f, sliderPosition(), 0.01f)
        assertEquals(listOf(2, 1, 0), harness.requests)
    }

    @Test
    @Config(sdk = [30])
    fun `selecting a conversation returns the highlight home after a slower history transition`() {
        val harness = setTabs()
        harness.selected = 1
        composeRule.mainClock.advanceTimeBy(1_000)
        tap(0, 2_000)
        assertEquals(0f, sliderPosition(), 0.01f)

        harness.selected = 1
        composeRule.mainClock.advanceTimeBy(80)
        assertTrue(sliderPosition() > 0f && sliderPosition() < 1f)
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(0), harness.requests)
        assertEquals(1f, sliderPosition(), 0.01f)
    }

    @Test
    @Config(sdk = [30])
    fun `API 30 fallback accepts a new destination without a second request`() {
        val harness = setTabs()
        tap(2, 50)
        harness.selected = 1
        composeRule.mainClock.advanceTimeBy(2_000)
        assertEquals(listOf(2), harness.requests)
        assertEquals(1f, sliderPosition(), 0.01f)
    }

    @Test
    fun `blocked navigation cannot change the selected tab while recording`() {
        val harness = setTabs()
        harness.accept = false
        tap(2, 1_000)
        assertEquals(listOf(2), harness.requests)
        assertEquals(0f, sliderPosition(), 0.01f)
        harness.accept = true
        tap(1, 1_000)
        assertEquals(1f, sliderPosition(), 0.01f)
    }

    @Test
    fun `drag takes over the currently displayed spring and settles at the new selection`() {
        val harness = setTabs()
        tap(2, 50)
        val before = sliderPosition()
        composeRule.onNodeWithTag(AriesLiquidTabSliderTestTag).performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeByFrame()
        val atStart = sliderPosition()
        assertTrue(atStart >= before && atStart < 2f)
        composeRule.onNodeWithTag(AriesLiquidTabSliderTestTag).performTouchInput {
            moveBy(Offset(24f, 0f))
        }
        composeRule.mainClock.advanceTimeBy(48)
        assertTrue(sliderPosition() > atStart)
        composeRule.onNodeWithTag(AriesLiquidTabSliderTestTag).performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(2_000)
        assertEquals(harness.selected.toFloat(), sliderPosition(), 0.01f)
    }

    @Test
    fun `an external back while the pill is moving reaches the new destination`() {
        val harness = setTabs()
        tap(2, 80)
        harness.selected = 0
        composeRule.mainClock.advanceTimeBy(2_000)
        assertEquals(listOf(2), harness.requests)
        assertEquals(0f, sliderPosition(), 0.01f)
    }

    private fun setTabs(): TabsHarness {
        composeRule.mainClock.autoAdvance = false
        val harness = TabsHarness()
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAriesLiquidTabsStateReader provides reader) {
                    AriesLiquidTabs(
                        selectedIndex = harness.selected,
                        onSelect = { index ->
                            harness.requests += index
                            if (harness.accept) harness.selected = index
                            harness.accept
                        },
                        backdrop = emptyBackdrop(),
                        modifier = Modifier.size(width = 300.dp, height = 64.dp),
                    ) { index ->
                        Box(Modifier.fillMaxSize().testTag("tab-$index"))
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        return harness
    }

    private fun tap(index: Int, elapsedMs: Long) {
        composeRule.onAllNodesWithTag("tab-$index", useUnmergedTree = true)[0]
            .performTouchInput { click() }
        composeRule.mainClock.advanceTimeBy(elapsedMs)
    }

    private fun sliderPosition(): Float = reader.sliderPosition

    private fun retargetVelocity(): Float = reader.retargetVelocity

    private val reader = AriesLiquidTabsStateReader()

    private class TabsHarness {
        var selected by mutableIntStateOf(0)
        var accept = true
        val requests = mutableListOf<Int>()
    }
}
