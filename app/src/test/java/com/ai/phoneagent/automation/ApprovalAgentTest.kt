package com.ai.phoneagent.automation

import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.alarm.ClockGoal
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.ui.settings.SettingsAction
import com.ai.phoneagent.ui.settings.edit
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class ApprovalAgentTest {
    private val user = "看看美团首页的美食"
    private val instruction = "打开美团，查看首页推荐"
    private fun payload(request: AutomationRequest) =
        Json.parseToJsonElement(request.messages.last().jsonObject.string("content")).jsonObject

    private fun approval(id: String) = buildJsonObject {
        put("role", "assistant")
        put("content", """{"name":"review_action","arguments":{"request_id":"$id","decision":"approve"}}""")
    }

    @Test fun smartIsExplicitAndNeverGrantsFullModeTools() {
        val settings = AutomationSettings()
        fun change(frame: AutomationSettings, type: SettingsCommand, value: String = "") =
            frame.edit(SettingsAction.Command(type, value), SettingsProvider.OFFICIAL)
        assertNull(change(settings, SettingsCommand.LEVEL, "SMART"))
        assertNull(change(settings, SettingsCommand.CONFIRM_SMART, "FULL"))
        val smart = checkNotNull(change(settings, SettingsCommand.CONFIRM_SMART))
        assertEquals("SMART", smart.level)
        assertNull(change(smart, SettingsCommand.SHIZUKU_TOOLS, "true"))
        assertEquals(settings, change(smart, SettingsCommand.LEVEL, "BALANCED"))
    }

    @Test fun reviewUsesOneToolAndCorrelationDoesNotTransferToTheNextProposal() = runTest {
        var previous: JsonObject? = null
        var calls = 0
        val agent = ApprovalAgent { request ->
            calls++
            assertEquals(2, request.messages.size)
            assertEquals("review_action", request.tools.single().jsonObject.getValue("function").jsonObject.string("name"))
            val input = payload(request)
            assertEquals(user, input.string("user_request"))
            assertEquals(instruction, input.getValue("proposal").jsonObject.string("instruction"))
            previous ?: approval(input.string("request_id")).also { previous = it }
        }
        assertTrue(agent.approvesStart(user, instruction, true, "美团"))
        assertFalse(agent.approvesStart(user, instruction, false, "美团"))
        assertFalse(agent.approvesStart("看看音乐", instruction, true, "美团"))
        assertFalse(agent.approvesStart(user, "删除应用", false, null))
        assertEquals(2, calls)
    }

    @Test fun failureTimeoutAndCancellationNeverApproveOrReplay() = runTest {
        var attempts = 0
        val offline = ApprovalAgent { attempts++; throw IOException("private error") }
        assertFalse(offline.approvesStart(user, instruction, true, "美团"))
        val timeout = ApprovalAgent { attempts++; awaitCancellation() }
        assertFalse(timeout.approvesStart(user, instruction, true, "美团"))
        val waiting = CompletableDeferred<Unit>()
        val pending = launch {
            ApprovalAgent { waiting.complete(Unit); awaitCancellation() }.approvesStart(user, instruction, false, null)
            fail("Cancellation must propagate")
        }
        waiting.await()
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        assertEquals(2, attempts)
    }

    @Test fun retryOnlyATransientFailureOnceAndKeepTheSameProposal() = runTest {
        for (scenario in listOf("busy", "repeat", "slow", "unauthorized", "ask")) {
            val attempts = mutableListOf<AutomationRequest>()
            val agent = ApprovalAgent { request ->
                attempts += request
                val id = payload(request).string("request_id")
                when {
                    scenario == "ask" -> buildJsonObject {
                        put("role", "assistant")
                        put("content", """{"name":"review_action","arguments":{"request_id":"$id","decision":"ask"}}""")
                    }
                    scenario == "busy" && attempts.size == 2 -> approval(id)
                    else -> throw AutomationRequestFailure(
                        retryable = scenario != "unauthorized",
                        retryAfterMs = if (scenario == "slow") 60_000L else 300L,
                        message = "mock error",
                    )
                }
            }
            assertEquals(scenario == "busy", agent.approvesStart(user, instruction, true, "美团"))
            assertEquals(if (scenario in listOf("busy", "repeat")) 2 else 1, attempts.size)
            assertSame(attempts.first(), attempts.last())
        }
    }

    @Test fun clockProcedureCanReviewWithoutPlanningAndOfflineDraftsDoNotUseTheModel() {
        val clock = ClockGoal("sample.clock", LocalDateTime.of(2027, 1, 2, 10, 0), verifyList = true)
        fun clockSpec(input: String?) = RunSpec("clock", "新建闹钟", AgentConfiguration.DEFAULT, AutomationLevel.SMART,
            "sample", "test", "demo", false, clockGoal = clock, userRequest = input)
        val live = clockSpec("新建明天十点的闹钟")
        assertFalse(live.modelRequired)
        assertTrue(live.reviewEnabled)
        assertEquals("true", live.configJson().string("cloud"))
        assertEquals(live.userRequest, live.configJson().string("userRequest"))
        val offline = clockSpec(null)
        assertFalse(offline.modelRequired)
        assertFalse(offline.reviewEnabled)
        assertFalse(offline.configJson().containsKey("userRequest"))
        assertEquals("false", offline.configJson().string("cloud"))
        val inspection = RunSpec("inspect", instruction, AgentConfiguration.DEFAULT, AutomationLevel.SMART,
            "", "", "", true, inspectApp = "美团", userRequest = user)
        assertFalse(inspection.reviewEnabled)
        assertFalse(inspection.configJson().containsKey("userRequest"))
    }

    @Test fun userRequestIsRunLocalAndNotALegacyAuthority() {
        for (level in AutomationLevel.entries) {
            val input = RunSpec("case", instruction, AgentConfiguration.DEFAULT, level,
                "hidden-key", "hidden-url", "demo", false, userRequest = user).configJson()
            assertEquals(level == AutomationLevel.SMART, input.containsKey("userRequest"))
            assertFalse("hidden-" in input.toString())
        }
    }
}
