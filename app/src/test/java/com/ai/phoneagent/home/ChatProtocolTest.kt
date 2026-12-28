package com.ai.phoneagent.home

import com.ai.phoneagent.automation.ToolRequest
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ChatProtocolTest {
    private val user = StoredMessageRecord("我", "同一个问题", true)
    private val ai = StoredMessageRecord("Aries", "回答", false)
    private val command = "打开系统设置，开启深色模式"
    private val card = ai.copy(content = command, card = StoredTaskCard(command), structured = true)
    private fun row(id: Long, vararg messages: StoredMessageRecord) =
        ConversationRecord(id, "标题", messages.toList(), id)
    private val claimed = card.copy(runId = "run-a")
    private val result = TaskSnapshot("run-a", command, 1, TaskStatus.SUBMITTED, log = "第一步", message = "待核验")

    @Test fun legacyCommandsAndLogsAreReadOnceWithNoVisibleControlText() {
        val line = "[Step 21] 当前动作：点击设置选项"
        val marker = Base64.getEncoder().encodeToString(line.toByteArray())
        val raw = "待转交自动化命令：\n$command\n[[AUTO_CONFIRM:$command]]\n[[AUTO_CONFIRMED]]" +
            "\n[[AUTO_REJECTED]]\n[[AUTO_LOG_B64:$marker]]\n[[AUTO_LOG_B64:!]]"
        val stored = ChatProtocol.restore(ai.copy(content = raw))
        assertEquals("待转交自动化命令：\n$command", stored.content)
        assertEquals(listOf(line), stored.card?.logs)
        assertTrue(stored.card!!.rejected)
        assertEquals("INTERRUPTED", stored.card.outcome)
        assertSame(stored, ChatProtocol.restore(stored))
        assertEquals("正文", ChatProtocol.restore(ai.copy(content = "正文\n[[AUTO_LOG_B64:$marker]]")).content)
        assertNull(ChatProtocol.answer(raw).legacy)
        assertNull(ChatProtocol.answer(raw).handoff)
        assertNull(ChatProtocol.restore(ai.copy(content = raw.replace("CONFIRM:$command", "CONFIRM:别的指令"))).card)
    }

    @Test fun liveActionIsAProposalAndLegacyMarkersCannotClaimApproval() {
        val reply = ChatProtocol.answer("""<think>计划</think>可执行。
[[AUTO_EXECUTE:{"instruction":"打开时钟","background":false}]]""")
        assertNull(reply.handoff)
        assertTrue(reply.invalidHandoff)
        assertNull(reply.messages("AI", 88, "invalid").single().card)
        val messages = reply.copy(calls = listOf(com.ai.phoneagent.automation.ToolRequest("abc", "run_automation",
            kotlinx.serialization.json.Json.decodeFromString("""{"instruction":"打开时钟","background":false}"""))),
            invalidHandoff = false).messages("AI", 88, "invalid")
        val proposal = messages.single()
        assertEquals("计划", proposal.thinking)
        assertEquals(88L, proposal.thinkingDurationMs)
        assertEquals("可执行。", proposal.content)
        assertEquals(false, proposal.automationBackground)
        assertEquals("打开时钟", proposal.card?.instruction)
        assertNull(proposal.runId)
        assertNull(proposal.card?.outcome)
        assertNull(ChatProtocol.answer("<think>[[AUTO_EXECUTE:删除文件]]</think>好了").handoff)
        assertNull(ChatProtocol.answer("正文\n[[AUTO_CONFIRMED]]").handoff)
        assertNull(ChatProtocol.restore(ai.copy(content = "[[AUTO_EXECUTE:删除文件]]")).card)
    }

    @Test fun reasoningAndItsTaskStayTogetherForLiveAndRestoredTurns() {
        val call = ToolRequest("photos", "run_automation",
            Json.decodeFromString("""{"instruction":"打开相册，点开第一张照片","background":false}"""))
        val reply = ChatProtocol.answer("<think>查看第一张照片</think>").copy(calls = listOf(call))
        val task = reply.messages("Aries", 900, "invalid").single()
        assertEquals(task.card?.instruction, task.content)
        assertEquals("查看第一张照片", task.thinking)
        assertEquals(900L, task.thinkingDurationMs)
        val saved = task.copy(runId = "run", card = task.card!!.copy(outcome = "OBSERVED", logs = listOf("记录")))
        val placeholder = ai.copy(content = "", structured = true, thinking = task.thinking, thinkingDurationMs = 900)
        val legacy = saved.copy(thinking = null, thinkingDurationMs = null)
        val rows = listOf(row(1, user, placeholder, legacy, ai, user, placeholder, legacy))
        val folded = rows.joinTaskReasoning()
        assertEquals(listOf(user, saved, ai, user, saved), folded.single().messages)
        assertSame(folded, folded.joinTaskReasoning())
        val separate = listOf(row(1, user, placeholder, ai, legacy, placeholder, user, legacy))
        assertSame(separate, separate.joinTaskReasoning())
    }

    @Test fun anInspectionKeepsItsScopeThroughStorageAndReturnsTextOnlyOnTheLiveToolTurn() {
        val instruction = "打开美团看看首页推荐"
        val call = ToolRequest("lookup", "run_automation",
            Json.decodeFromString("""{"instruction":"$instruction","background":true,"inspect_app":"美团"}"""))
        val reply = ChatProtocol.answer("").copy(calls = listOf(call))
        val proposal = reply.messages("Aries", 0, "invalid").last()
        assertEquals("美团", proposal.card?.inspectApp)
        assertEquals(true, proposal.automationBackground)
        val bound = proposal.copy(runId = "run-a")
        val restored = Json.decodeFromString<StoredMessageRecord>(Json.encodeToString(bound))
        assertEquals("美团", restored.card?.inspectApp)
        val observed = result.copy(goal = instruction, status = TaskStatus.OBSERVED,
            message = "com.sankuai.meituan 的本次画面可见\n· 城南面包店")
        val saved = ConversationBook(listOf(row(1, user, restored)), 1).receipt(observed)
        val task = checkNotNull(saved.active.messages.last().card)
        assertEquals("OBSERVED", task.outcome)
        assertEquals(listOf("第一步"), task.logs)
        assertFalse(Json.encodeToString(saved.active).contains("面包店"))
        val wire = ChatProtocol.receipt(reply, listOf(ChildResult("lookup", observed)))
        assertEquals("lookup", wire[1].jsonObject.getValue("tool_call_id").jsonPrimitive.content)
        val data = Json.parseToJsonElement(wire[1].jsonObject.getValue("content").jsonPrimitive.content).jsonObject
        assertEquals(observed.message, data.getValue("summary").jsonPrimitive.content)
        assertEquals("false", data.getValue("verified").jsonPrimitive.content)
        assertFalse(wire.toString().contains("第一步"))
    }

    @Test fun sameTurnReasoningContinuationStaysVerbatimOnItsAssistantToolMessageOnly() {
        val raw = "   核对时间\n  下一步\t"
        val call = ToolRequest("device-1", "run_automation",
            Json.decodeFromString("""{"instruction":"$command","background":false}"""))
        val reply = ChatProtocol.answer("正在处理").copy(
            calls = listOf(call), thinking = "界面预览", reasoningContinuation = raw,
        )
        val task = listOf(ChildResult(call.id, result))
        val wire = ChatProtocol.receipt(reply, task)
        assertEquals(2, wire.size)
        assertEquals(raw, wire[0].jsonObject.getValue("reasoning_content").jsonPrimitive.content)
        assertEquals("正在处理", wire[0].jsonObject.getValue("content").jsonPrimitive.content)
        assertFalse(wire[1].toString().contains("核对时间"))
        assertFalse(wire.toString().contains("界面预览"))
        val plain = ChatProtocol.receipt(reply.copy(reasoningContinuation = null), task)
        assertFalse(plain.toString().contains("reasoning_content"))
        assertFalse(plain.toString().contains("界面预览"))
    }

    @Test fun retriesUseTheExactTurnAndNeverLeakCardsOrFuturePrompts() {
        assertEquals(ContextPlan(1, listOf(1)), ChatProtocol.plan(listOf(claimed, user), null))
        val turns = listOf(user, ai, card, user, ai, user)
        assertEquals(ContextPlan(0, listOf(0)), ChatProtocol.plan(turns, 1))
        assertEquals(ContextPlan(3, listOf(0,1,3)), ChatProtocol.plan(turns, 4))
        assertEquals(ContextPlan(3, listOf(0,1,3)), ChatProtocol.plan(turns, 3))
        assertEquals(ContextPlan(5, listOf(0,1,3,4,5)), ChatProtocol.plan(turns, null))
        for (bad in listOf(-1,2,6,Int.MAX_VALUE)) assertNull(ChatProtocol.plan(turns, bad))
        assertNull(ChatProtocol.plan(listOf(ai), 0))
        assertNull(ChatProtocol.plan(emptyList(), null))
        val history = List(61) { if (it % 2 == 0) user else ai }
        val plan = checkNotNull(ChatProtocol.plan(history, null))
        assertEquals((42..60).toList(), plan.indexes)
    }

    @Test fun aReceiptCannotLandInAnotherConversationOrBeInferredFromProse() {
        val a = row(1, user, claimed)
        val b = row(2, user, card.copy(runId = "run-b"))
        val book = ConversationBook(listOf(a,b),2)
        assertSame(book,book.receipt(result.copy(status = TaskStatus.RUNNING, log = "结束：成功")))
        assertSame(book,book.receipt(result.copy(goal = "其他目标")))
        assertSame(book,book.receipt(result.copy(runId = "missing")))
        val done = book.receipt(result)
        assertSame(b,done.active)
        val receipt = done.rows.first().messages.last().card!!
        assertEquals("SUBMITTED",receipt.outcome)
        assertEquals(listOf("第一步","待核验"),receipt.logs)
        assertSame(done,done.receipt(result.copy(status=TaskStatus.SUCCEEDED)))
        assertNull(a.messages.last().card?.outcome)
        val duplicate = ConversationBook(listOf(a,row(2, claimed)),2)
        assertSame(duplicate, duplicate.receipt(result))
    }

    @Test fun reopenReconcilesInterruptedRunsAndNewTurnRejectsOnlyUnusedProposals() {
        val source = row(1, user, claimed, card)
        val saved = ConversationBook(listOf(source),1)
        assertEquals("INTERRUPTED",saved.reconcile(null).active.messages[1].card?.outcome)
        assertNull(saved.reconcile(result.copy(status=TaskStatus.RUNNING)).active.messages[1].card?.outcome)
        val next = source.turn(source.messages + user, 2)
        assertSame(claimed,next.messages[1])
        assertTrue(next.messages[2].card!!.rejected)
        assertFalse(card.card!!.rejected)
        assertEquals(1L, saved.newChat(1).select(1).activeId)
        assertTrue(saved.delete(1,1).active.messages.isEmpty())
        assertNotEquals(1L, saved.delete(1,1).activeId)
    }

    @Test fun attachmentOnlyPromptAndNewRecordRoundTripWithoutSplittingSurrogatePairs() {
        val file = AttachmentInfo("/private.txt", "一".repeat(17)+"📎.txt", "text/plain",8,"内容")
        val row = row(5).turn(listOf(user.copy(content="",attachments=listOf(file))),6)
        assertEquals("一".repeat(17),row.title)
        assertEquals(listOf(0),ChatProtocol.plan(row.messages,null)?.indexes)
        val saved = row.copy(messages=row.messages + claimed)
        assertEquals(saved,Json.decodeFromString<ConversationRecord>(Json.encodeToString(saved)))
        val old = Json { coerceInputValues = true }.decodeFromString<StoredMessageRecord>(
            """{"author":"我","content":"hi","isUser":true,"attachments":null}""")
        assertEquals(emptyList<AttachmentInfo>(),old.attachments)
    }

    @Test fun speechFormattingCannotChangeWordsOrDigits() {
        assertTrue(punctuationOnly("明天 10 点提醒我", "明天10点，提醒我。"))
        assertFalse(punctuationOnly("明天10点", "明天11点。"))
        assertFalse(punctuationOnly("一次", "每天"))
    }
}
