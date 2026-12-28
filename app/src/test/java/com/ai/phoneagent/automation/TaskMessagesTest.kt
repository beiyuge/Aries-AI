package com.ai.phoneagent.automation

import android.app.Application
import com.ai.phoneagent.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TaskMessagesTest {
    private val strings = RuntimeEnvironment.getApplication().resources

    private fun render(payload: String) = strings.taskMessage(Json.parseToJsonElement(payload).jsonObject)

    @Test fun terminalTextAndAlarmArgumentsComeFromResources() {
        assertEquals(
            strings.getString(R.string.task_message_background_requires_shizuku),
            render("""{"code":"background_requires_shizuku"}"""),
        )
        assertEquals(
            strings.getString(R.string.task_message_alarm_verified, "10:00"),
            render("""{"code":"alarm_verified","time":"10:00"}"""),
        )
        assertEquals(
            strings.getString(R.string.task_message_confirm_save, "example.clock", "10:00"),
            render("""{"code":"confirm_save","package":"example.clock","time":"10:00"}"""),
        )
        assertEquals(
            strings.getString(R.string.task_message_tool_repeated, strings.getString(R.string.task_message_tool_focus)),
            render("""{"code":"tool_failure","notice":"tool_focus","repeated":true}"""),
        )
    }

    @Test fun listAndQueryMessagesPreserveIndicesAndCounts() {
        assertEquals("列表 2 第37行已可见", render("""{"code":"list_row","list":2,"row":37,"column":null}"""))
        assertEquals("列表 2 第37行第3列已可见", render("""{"code":"list_row","list":2,"row":37,"column":3}"""))
        val page = render("""{"code":"confirm_query","package":"example","count":3,"page":true}""")
        assertTrue(page.contains("3 项读取") && page.contains("尺寸"))
        assertEquals(
            "example 的本次画面可见\n· 100%\n· blocked",
            render("""{"code":"observed","package":"example","labels":["100%","blocked"]}"""),
        )
    }

    @Test fun sensitiveActionsUseTheCorrectWarningAndPreserveLiteralArguments() {
        for ((warning, id) in mapOf(
            "pay" to R.string.task_message_warning_pay,
            "send" to R.string.task_message_warning_send,
            "grant" to R.string.task_message_warning_grant,
            "destructive" to R.string.task_message_warning_destructive,
        )) {
            val text = render("""{"code":"confirm_action","package":"example","warning":"$warning",
                "input":{"kind":"tap"},"target":{"kind":"label","value":"50% 按钮"}}""")
            assertEquals(strings.getString(id) + "\n允许在 example 中点击「50% 按钮」？仅本次有效。", text)
        }
        val edit = render("""{"code":"confirm_action","package":"example","warning":null,
            "input":{"kind":"type","text":"100% 原文"},"target":{"kind":"position","value":"20,50"}}""")
        assertEquals("允许在 example 中输入文字位置 [20,50]？仅本次有效。\n输入内容「100% 原文」", edit)
        assertEquals(
            strings.getString(R.string.task_message_credential_manual),
            render("""{"code":"credential_manual"}"""),
        )
    }

    @Test fun modelContentCannotBeInterpretedAsAResourceIdOrBlocker() {
        assertEquals("blocked", render("""{"code":"model","text":"blocked"}"""))
        assertThrows(IllegalStateException::class.java) { render("""{"code":"app_name"}""") }
        assertThrows(IllegalStateException::class.java) { render("""{"code":"blocked","cause":"app_name"}""") }
    }
}
