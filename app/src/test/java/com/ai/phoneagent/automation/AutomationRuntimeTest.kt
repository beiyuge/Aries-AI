package com.ai.phoneagent.automation

import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.preferences.AutomationResultsRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutomationRuntimeTest {
    private val settings = mockk<VirtualDisplayConfigRepository> {
        every { automationSettings } returns flowOf(AutomationSettings())
    }
    private val results = mockk<AutomationResultsRepository>(relaxUnitFun = true) {
        coEvery { recoverInterrupted() } returns AutomationResultsRepository.LastResult(false, "", 0, 0, "")
    }

    @Test fun rapidReservationsCannotConflateTerminalReceipts() = runTest {
        val runtime = AutomationRuntime(mockk(), results, settings, mockk(), mockk(), mockk(), mockk())
        assertNull(runtime.restoredTask())
        val received = mutableListOf<TaskSnapshot>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            runtime.completions.collect { received += it }
        }
        val a = TaskSnapshot("clock", "打开时钟", 1)
        val b = TaskSnapshot("map", "打开地图", 2)
        val first = a.copy(status = TaskStatus.SUBMITTED)
        val second = b.copy(status = TaskStatus.CANCELLED)
        val firstRun = checkNotNull(runtime.reserve(a, controls = null))
        runtime.finishSystemAction(first)
        runtime.release(a.runId)
        // The main thread has not processed a single frame since the first reservation.
        val secondRun = checkNotNull(runtime.reserve(b, controls = null))
        runtime.finishSystemAction(first)
        runtime.finishSystemAction(second)
        runtime.finishSystemAction(second)
        runtime.release(b.runId)
        assertEquals(second, runtime.task.value)
        assertEquals(first, firstRun.value)
        assertEquals(second, secondRun.value)
        runCurrent()
        collector.cancelAndJoin()
        assertEquals(listOf(first, second), received)
    }
}
