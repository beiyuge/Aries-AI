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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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

    @Test fun nestedObservationSurvivesNativeEncodingWithTypesAndEscapesIntact() {
        val payload = buildJsonObject {
            put("runId", "跳转")
            put("sequence", 12345678910L)
            put("event", buildJsonObject {
                put("key", "窗口\n\"阅读器\"\\条目")
                put("hasImage", false)
                put("controls", buildJsonObject {
                    repeat(120) { index ->
                        put(index.toString(), buildJsonObject {
                            put("caption", "同一应用\n入口 $index")
                            put("clickable", index % 2 == 0)
                            put("label", "001")
                        })
                    }
                })
            })
        }
        assertEquals(payload, Json.parseToJsonElement(payload.encodeForAgent()))
    }

    @Test fun displayAndImageFlagsRequireNativeBooleans() {
        val effect = Json.parseToJsonElement("""{"background":false,"image":true}""").jsonObject
        assertFalse(effect.effectFlag("background"))
        assertTrue(effect.effectFlag("image"))
        for (invalid in listOf("\"true\"", "\"false\"", "null", "0", "1")) {
            val malformed = Json.parseToJsonElement("""{"image":$invalid}""").jsonObject
            assertThrows(IllegalArgumentException::class.java) { malformed.effectFlag("image") }
        }
        assertThrows(NoSuchElementException::class.java) { effect.effectFlag("unknown") }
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
