package com.ai.phoneagent.home

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import com.ai.phoneagent.viewmodel.ChatViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import com.ai.phoneagent.net.ChatRequestMessage
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    private val archive = mockk<ChatArchive>(relaxUnitFun = true)
    private val client = mockk<ChatClient>()
    private val runtime = mockk<AutomationRuntime>()
    private val task = MutableStateFlow<TaskSnapshot?>(null)
    private val settings = MutableStateFlow<AutomationSettings?>(null)
    private val prompt = StoredMessageRecord("我", "打开时钟", true)
    private val card = StoredMessageRecord("AI", "打开时钟", false, structured = true, card = StoredTaskCard("打开时钟"))
    private val photo = AttachmentInfo("/tmp/preview", "图片.JPG", "application/octet-stream", 3)
    private val profile = ChatProfile(false, false, false, "", "", "")
    private val profiles = MutableStateFlow(profile)
    private val original = ConversationBook(listOf(
        ConversationRecord(1, "时钟", listOf(prompt, card), 2),
        ConversationRecord(2, "另一个会话", listOf(prompt), 1),
    ), 1)
    private lateinit var vm: ChatViewModel

    @Before fun setup() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val preferences = mockk<AppPreferencesRepository>()
        val ui = mockk<MainUiPreferencesRepository>()
        val app = mockk<Application>()
        every { app.getString(any<Int>()) } returns "我"
        every { archive.saveFailed } returns MutableStateFlow(false)
        every { preferences.chatProfileFlow } returns profiles
        every { ui.thinkingExpandedByDefaultFlow } returns flowOf(false)
        every { ui.plainMessagesFlow } returns flowOf(false)
        every { runtime.task } returns task
        every { runtime.completions } returns task.filterNotNull().filter { it.status.isTerminal }
        every { runtime.options } returns settings
        coEvery { runtime.restoredTask() } returns null
        coEvery { archive.open(true) } returns original
        vm = ChatViewModel(app, archive, preferences, ui, runtime, client)
    }

    @After fun teardown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun readFailureAndRetryDoNotPersistAnEmptyReplacement() {
        coEvery { archive.open(true) } throws IOException("read failure")
        vm.load(true)
        assertNull(vm.book)
        assertTrue(vm.readFailed)
        vm.retrySave()
        verify(exactly = 0) { archive.save(any()) }
        coEvery { archive.open(true) } returns original
        vm.load(true)
        vm.load(true)
        assertFalse(vm.readFailed)
        assertEquals(original, vm.book)
        coVerify(exactly = 2) { archive.open(true) }
    }

    @Test fun draftAndAttachmentsBelongToOneConversationAndIgnoreLateEdits() {
        vm.load(true)
        val old = vm.draftVersion
        assertTrue(vm.editDraft("草稿", old))
        vm.attachments.addAttachment(photo)
        vm.select(2)
        assertTrue(vm.draft.isBlank())
        assertFalse(vm.editDraft("过期的修改", old))
        assertTrue(vm.attachments.attachments.value.isEmpty())
        vm.replaceDraft("第二个草稿")
        vm.select(1)
        assertEquals("草稿", vm.draft)
        assertEquals(listOf(photo), vm.attachments.attachments.value)
        vm.delete(1)
        assertTrue(vm.draft.isBlank())
        assertTrue(vm.attachments.attachments.value.isEmpty())
        vm.select(2)
        assertEquals("第二个草稿", vm.draft)
    }

    @Test fun fileTokensDisambiguateEqualNamesAndCannotChangeAnotherConversation() {
        vm.load(true)
        val other = photo.copy(filePath = "/tmp/other")
        vm.attachments.addAttachment(photo)
        vm.attachments.addAttachment(other)
        vm.attachments.addAttachment(photo)
        assertEquals(2, vm.attachments.attachments.value.size)
        assertNotEquals(photo.previewToken, other.previewToken)
        val version = vm.draftVersion
        assertTrue(vm.editAttachment(other.previewToken, remove = false))
        assertEquals("【图片.JPG】", vm.draft)
        assertFalse(vm.editDraft("late", version))
        vm.select(2)
        assertFalse(vm.editAttachment(photo.previewToken, remove = true))
        vm.select(1)
        assertTrue(vm.editAttachment(photo.previewToken, remove = true))
        assertFalse(vm.editAttachment(photo.previewToken, remove = true))
        assertEquals(listOf(other), vm.attachments.attachments.value)
    }

    @Test fun pendingImportsPreventPartialSendsAndIgnoreUnrelatedCallbacks() {
        vm.load(true)
        vm.replaceDraft("分析文件")
        assertFalse(vm.intake.begin(HomeCommand.SEND, vm.attachments))
        assertTrue(vm.intake.begin(HomeCommand.DOCUMENT, vm.attachments))
        assertFalse(vm.intake.begin(HomeCommand.CAMERA, vm.attachments))
        vm.intake.complete(HomeCommand.GALLERY)
        assertTrue(vm.importing)
        assertFalse(vm.generate())
        vm.intake.complete(HomeCommand.DOCUMENT)
        assertFalse(vm.importing)
        assertEquals("分析文件", vm.draft)
        coVerify(exactly = 0) { client.connect(any(), any(), any()) }
    }

    @Test fun directTaskCreatesOneLocalCardInTheSendingConversationAndRecoversAnEarlyFinish() {
        vm.load(true)
        vm.select(2L)
        val run = TaskSnapshot("alarm-1", "定个闹钟", 20)
        val done = run.copy(status = TaskStatus.SUBMITTED, message = "已交给时钟")
        task.value = done
        task.value = run.copy(runId = "another-run")
        vm.recordTask(1L, done)
        vm.recordTask(1L, run)
        val saved = checkNotNull(vm.book)
        assertEquals(2L, saved.activeId)
        assertEquals(original.active.messages.size + 1, saved.rows.first().messages.size)
        assertTrue(saved.rows.first().messages[1].card!!.rejected)
        assertEquals(original.rows.last(), saved.active)
        val local = saved.rows.first().messages.last()
        assertFalse(local.isUser)
        assertTrue(local.structured)
        assertEquals(run.runId, local.runId)
        val receipt = checkNotNull(local.card)
        assertEquals(run.goal, receipt.instruction)
        assertEquals("SUBMITTED", receipt.outcome)
        assertEquals(listOf("已交给时钟"), receipt.logs)
        assertNull(vm.autoStartCandidate)
        vm.delete(1L)
        vm.recordTask(1L, run)
        assertTrue(vm.book!!.rows.none { it.id == 1L })
        coVerify(exactly = 0) { client.connect(any(), any(), any()) }
    }

    @Test fun lateDirectLaunchCannotInterruptAnotherChatsPendingResult() {
        vm.load(true)
        assertTrue(vm.bindRun(1L, 1, card, "parent"))
        val other = TaskSnapshot("direct", "定个闹钟", 40)
        task.value = other
        vm.recordTask(2L, other)
        assertNull(vm.book!!.active.messages.last().card!!.outcome)
        task.value = TaskSnapshot("parent", "打开时钟", 35, TaskStatus.OBSERVED)
        assertEquals("OBSERVED", vm.book!!.active.messages.last().card!!.outcome)
        assertNull(vm.book!!.rows.last().messages.last().card!!.outcome)
    }

    @Test fun activeDirectTaskCreatesATitledChatAndReceivesOnlyItsOwnResult() {
        vm.load(true)
        vm.newChat()
        val row = vm.book!!.activeId
        val run = TaskSnapshot("run-1", "打开时钟", 40)
        task.value = run
        vm.recordTask(row, run)
        val live = vm.book!!.active
        assertEquals("打开时钟", live.title)
        assertNull(live.messages.single().card!!.outcome)
        task.value = run.copy(runId = "run-2", status = TaskStatus.SUCCEEDED)
        assertNull(vm.book!!.active.messages.single().card!!.outcome)
        task.value = run.copy(status = TaskStatus.STOP)
        assertEquals("STOP", vm.book!!.active.messages.single().card!!.outcome)
    }

    @Test fun retryCannotDiscardAnActiveTaskAndOnlyItsOwnResultCanFinishTheCard() = runBlocking {
        vm.load(true)
        assertFalse(vm.bindRun(2, 1, card, "other"))
        assertFalse(vm.bindRun(1, 1, card.copy(), "stale"))
        assertTrue(vm.bindRun(1, 1, card, "clock"))
        assertFalse(vm.bindRun(1, 1, card, "duplicate"))
        assertFalse(vm.generate(0, "别的任务"))
        assertEquals(R.string.home_retry_active_task, withTimeout(1000) { vm.notices.first() }.messageId)
        vm.select(2)
        task.value = TaskSnapshot("another", "打开时钟", 1, TaskStatus.SUCCEEDED)
        assertNull(vm.book!!.rows.first().messages.last().card!!.outcome)
        task.value = TaskSnapshot("clock", "打开时钟", 1, TaskStatus.SUBMITTED)
        assertEquals("SUBMITTED", vm.book!!.rows.first().messages.last().card!!.outcome)
        assertEquals(2L, vm.book!!.activeId)
        coVerify(exactly = 0) { client.connect(any(), any(), any()) }
    }

    @Test fun editsDuringPreparationAndCancelledSendsRetainTheDraftAndReleaseOwnership() {
        vm.load(true)
        vm.replaceDraft("发送前")
        vm.attachments.addAttachment(photo)
        val prepared = CompletableDeferred<Unit>()
        coEvery { client.connect(profile, true) } returns mockk(relaxed = true)
        coEvery { client.history(any(), any(), false) } coAnswers { prepared.await(); emptyList() }
        assertTrue(vm.generate())
        assertFalse(vm.generate())
        assertTrue(vm.editDraft("发送后修改", vm.draftVersion))
        prepared.complete(Unit)
        assertEquals("发送后修改", vm.draft)
        assertEquals(original, vm.book)
        assertFalse(vm.generating)
        coEvery { client.history(any(), any(), false) } coAnswers { CompletableDeferred<Unit>().await(); emptyList() }
        assertTrue(vm.generate())
        vm.stop()
        assertFalse(vm.generating)
        assertEquals(listOf(photo), vm.attachments.attachments.value)
        assertTrue(vm.generate())
        vm.delete(1)
        assertFalse(vm.generating)
        assertTrue(vm.book!!.rows.none { it.id == 1L })
    }

    private suspend fun idle() = withTimeout(10_000) { while (vm.generating) delay(10) }

    private fun batch(inspectCount: Int, time: Boolean): String {
        val calls = buildList<JsonObject> {
            fun call(id: String, name: String, args: JsonObject) {
                val index = size
                add(buildJsonObject {
                    put("index", index)
                    put("id", id)
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", name)
                        put("arguments", args.toString())
                    })
                })
            }
            if (time) call("time", "get_time", buildJsonObject {})
            listOf("时钟", "地图").forEachIndexed { index, app ->
                call("call_${12 + index}", "run_automation", buildJsonObject {
                    put("instruction", "打开$app")
                    put("background", index == 1)
                    if (index < inspectCount) put("inspect_app", app)
                })
            }
        }
        return """data: {"choices":[{"delta":{"tool_calls":[${calls.joinToString()}]},"finish_reason":"tool_calls"}]}""" + "\ndata: [DONE]"
    }

    /** A real parent HTTP session with a deterministic Android child boundary. */
    private fun delegation(
        multi: Boolean = false,
        inspectCount: Int = 0,
        originalRequest: String = "打开时钟",
        beforeBinding: (StoredMessageRecord) -> Unit = {},
        block: suspend (List<JsonObject>, StoredMessageRecord) -> Unit,
    ) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<JsonObject>()
        server.createContext("/chat/completions") { exchange ->
            exchange.use {
                requests += Json.parseToJsonElement(it.requestBody.readBytes().decodeToString()).jsonObject
                val sse = if ((multi || inspectCount > 0) && requests.size == 1) {
                    batch(inspectCount, time = multi)
                } else if (requests.size == 1) """
                    data: {"choices":[{"delta":{"role":"assistant","content":"我来查看。","reasoning_content":"内部思考"}}]}
                    data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_12","type":"function","function":{"name":"run_automation","arguments":"{\"instruction\":\"打开时"}}]}}]}
                    data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"钟\",\"background\":false}"}}]},"finish_reason":"tool_calls"}]}
                    data: [DONE]
                """ else """
                    data: {"choices":[{"delta":{"content":"这是主助手的回执。"}}]}
                    data: [DONE]
                """
                val bytes = sse.trimIndent().plus("\n").toByteArray()
                it.responseHeaders.set("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, bytes.size.toLong())
                it.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            val connection = ChatConnection(mockk(), null, "fixture-key", "http://127.0.0.1:${server.address.port}/", "sample")
            coEvery { client.connect(profile, false, any()) } returns connection
            coEvery { client.history(any(), any(), false) } returns listOf(ChatRequestMessage("user", "打开时钟"))
            vm.load(true)
            assertNull(vm.reviewOrigin(1, card))
            vm.replaceDraft(originalRequest)
            assertTrue(vm.generate())
            idle()
            val last = vm.book!!.active.messages.last()
            assertEquals("打开时钟", last.card?.instruction)
            assertEquals(false, last.automationBackground)
            assertEquals(1, requests.size)
            assertEquals(originalRequest, vm.reviewOrigin(1, last)?.user)
            assertNull(vm.reviewOrigin(2, last))
            assertNull(vm.reviewOrigin(1, last.copy()))
            beforeBinding(last)
            assertTrue(vm.bindRun(1, vm.book!!.active.messages.lastIndex, last, "run-12"))
            assertNull(vm.reviewOrigin(1, last))
            block(requests, last)
            idle()
        } finally {
            server.stop(0)
        }
    }

    @Test fun smartManualStartPreservesTheLiveSourceWithoutArmingEitherCard() {
        settings.value = AutomationSettings(level = "SMART", autoStart = false)
        vm.homeVisible(true)
        delegation(inspectCount = 2, beforeBinding = { assertNull(vm.autoStartCandidate) }) { _, _ ->
            task.value = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.OBSERVED, steps = 1)
            val next = vm.book!!.active.messages.last()
            assertEquals("打开地图", next.card?.instruction)
            assertNotNull(vm.reviewOrigin(1, next))
            assertNull(vm.autoStartCandidate)
        }
    }

    @Test fun changingToFullDoesNotAutomaticallyStartTheNextQueuedTask() {
        settings.value = AutomationSettings(level = "SMART")
        vm.homeVisible(true)
        delegation(multi = true, beforeBinding = {
            assertSame(it, vm.autoStartCandidate)
            settings.value = AutomationSettings(level = "FULL")
            assertNull(vm.autoStartCandidate)
        }) { _, _ ->
            task.value = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.SUCCEEDED)
            val next = vm.book!!.active.messages.last()
            assertEquals("打开地图", next.card?.instruction)
            assertNull(vm.autoStartCandidate)
            assertTrue(vm.bindRun(1, vm.book!!.active.messages.lastIndex, next, "manual-13"))
        }
    }

    @Test fun reviewSourceOnlyBelongsToTheLiveOriginalTurn() =
        delegation(originalRequest = "请看我的时钟，别创建闹钟") { _, _ -> }

    @Test fun explicitRetryOfLatestLiveSmartCardRechecksEachToolWithoutReplayingTheParent() {
        settings.value = AutomationSettings(level = "SMART", autoStart = false)
        val original = "请看我的时钟，别创建闹钟"
        delegation(originalRequest = original) { requests, _ ->
            task.value = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.FAILED)
            idle()
            val row = vm.book!!.active
            val index = row.messages.indexOfLast { it.runId == "run-12" }
            val receipt = row.messages[index]
            assertEquals(original, vm.reviewOrigin(1, receipt)?.user)
            assertNull(vm.reviewOrigin(1, receipt.copy()))
            assertNull(vm.autoStartCandidate)
            assertTrue(vm.bindRun(1, index, receipt, "retry-1"))
            assertNull(vm.reviewOrigin(1, receipt))
            task.value = TaskSnapshot("retry-1", "打开时钟", 11, TaskStatus.OBSERVED)
            idle()
            val updated = vm.book!!.active.messages[index]
            assertEquals(original, vm.reviewOrigin(1, updated)?.user)
            assertEquals(2, requests.size)
            assertNull(vm.autoStartCandidate)
            vm.select(2)
            vm.select(1)
            assertNull(vm.reviewOrigin(1, updated))
        }
    }

    @Test fun terminalReceiptReturnsOnceToOriginalParentWithoutLogsOrNestedTools() = delegation { requests, _ ->
        vm.select(2)
        val result = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.SUBMITTED, steps = 2,
            log = "私人记录", message = "请求已提交")
        task.value = result.copy(goal = "不同任务")
        task.value = result.copy(runId = "different")
        task.value = result.copy(status = TaskStatus.RUNNING)
        assertEquals(1, requests.size)
        task.value = result
        idle()
        task.value = result.copy(sequence = 23)
        idle()
        assertEquals(2, requests.size)
        val initial = requests.first()
        val follow = requests.last()
        assertEquals("auto", initial["tool_choice"]!!.jsonPrimitive.content)
        assertEquals("run_automation", initial["tools"]!!.jsonArray.first().jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertFalse("tools" in follow)
        assertFalse("tool_choice" in follow)
        val wire = follow["messages"]!!.jsonArray
        assertEquals(3, wire.size)
        val call = wire[1].jsonObject["tool_calls"]!!.jsonArray.single().jsonObject
        val receipt = wire[2].jsonObject
        assertEquals("tool", receipt["role"]!!.jsonPrimitive.content)
        assertEquals("call_12", receipt["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals(call["id"], receipt["tool_call_id"])
        for (privateValue in listOf("私人记录", "fixture-key", "内部思考", "reasoning_content")) {
            assertFalse(follow.toString().contains(privateValue))
        }
        val content = Json.parseToJsonElement(receipt["content"]!!.jsonPrimitive.content).jsonObject
        assertEquals("SUBMITTED", content["status"]!!.jsonPrimitive.content)
        assertEquals("false", content["verified"]!!.jsonPrimitive.content)
        assertEquals("请求已提交", content["summary"]!!.jsonPrimitive.content)
        assertEquals(2L, vm.book!!.activeId)
        assertEquals(original.rows[1], vm.book!!.active)
        val messages = vm.book!!.rows.first().messages
        assertEquals("这是主助手的回执。", messages.last().content)
        assertEquals("SUBMITTED", messages[messages.lastIndex-1].card?.outcome)
    }

    @Test fun childLaunchFailureIsAReceiptAndCannotReopenTheCall() = delegation { requests, _ ->
        vm.launchFailed("run-12")
        idle()
        vm.launchFailed("run-12")
        assertEquals(2, requests.size)
        assertTrue(requests.last().toString().contains("FAILED"))
        assertEquals("这是主助手的回执。", vm.book!!.active.messages.last().content)
    }

    @Test fun replacementProfileNeverReceivesAnEarlierToolsOutput() = delegation { requests, _ ->
        profiles.value = profile.copy(keyId = "different")
        task.value = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.CANCELLED)
        idle()
        assertEquals(1, requests.size)
        assertTrue(vm.book!!.active.messages.last().notice)
        assertEquals("CANCELLED", vm.book!!.active.messages.first { it.runId == "run-12" }.card!!.outcome)
    }

    @Test fun deletedParentNeverSendsOrRestoresAChildResult() = delegation { requests, _ ->
        vm.delete(1)
        task.value = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.SUCCEEDED)
        assertEquals(1, requests.size)
        assertTrue(vm.book!!.rows.none { it.id == 1L })
    }

    @Test fun mixedTurnAwaitsEachChildOnceThenReturnsAllResultsInWireOrder() = delegation(true) { requests, _ ->
        val first = TaskSnapshot("run-12", "打开时钟", 11, TaskStatus.SUCCEEDED)
        task.value = first
        val row = vm.book!!.active
        val next = row.messages.last()
        assertEquals("打开地图", next.card?.instruction)
        assertEquals(true, next.automationBackground)
        assertNull(next.runId)
        assertEquals(1, requests.size)
        assertTrue(vm.bindRun(1, row.messages.lastIndex, next, "run-13"))
        task.value = first.copy(sequence = 20)
        assertEquals(1, requests.size)
        task.value = TaskSnapshot("run-13", "打开地图", 17, TaskStatus.FAILED)
        idle()
        assertEquals(2, requests.size)
        val messages = requests.last().getValue("messages").jsonArray
        assertEquals(5, messages.size)
        assertEquals(listOf("time", "call_12", "call_13"), messages.drop(2).map {
            it.jsonObject.getValue("tool_call_id").jsonPrimitive.content
        })
        assertTrue(messages[2].toString().contains("timezone"))
        assertTrue(messages[3].toString().contains("SUCCEEDED"))
        assertTrue(messages[4].toString().contains("FAILED"))
    }

    private fun unverifiedQueue(status: TaskStatus) = delegation(true) { requests, _ ->
        task.value = TaskSnapshot("run-12", "打开时钟", 11, status)
        idle()
        assertEquals(2, requests.size)
        val tools = requests.last().getValue("messages").jsonArray.drop(2)
        assertEquals(listOf("time", "call_12", "call_13"), tools.map {
            it.jsonObject.getValue("tool_call_id").jsonPrimitive.content
        })
        val results = tools.drop(1).map {
            Json.parseToJsonElement(it.jsonObject.getValue("content").jsonPrimitive.content).jsonObject
        }
        assertEquals(status.name, results.first().getValue("status").jsonPrimitive.content)
        assertEquals("INTERRUPTED", results.last().getValue("status").jsonPrimitive.content)
        assertTrue(results.all { it.getValue("verified").jsonPrimitive.content == "false" })
        assertFalse(vm.book!!.active.messages.any { it.card?.instruction == "打开地图" })
        assertNull(vm.autoStartCandidate)
    }

    @Test fun twoScopedReadsCollectBothExcerptsWithoutTreatingEitherAsAWrite() = delegation(inspectCount = 2) { requests, first ->
        assertEquals("时钟", first.card?.inspectApp)
        val one = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.OBSERVED, steps = 1, message = "本次画面可见时钟")
        task.value = one
        val row = vm.book!!.active
        val two = row.messages.last()
        assertEquals("地图", two.card?.inspectApp)
        assertEquals(true, two.automationBackground)
        assertEquals(1, requests.size)
        assertNull(two.runId)
        assertTrue(vm.bindRun(row.id, row.messages.lastIndex, two, "run-13"))
        task.value = one.copy(sequence = 2)
        task.value = TaskSnapshot("run-13", "打开地图", 15, TaskStatus.OBSERVED, steps = 1, message = "本次画面可见地图")
        idle()
        assertEquals(2, requests.size)
        val final = requests.last()
        assertFalse("tools" in final)
        val tools = final.getValue("messages").jsonArray.takeLast(2)
        assertEquals(listOf("call_12", "call_13"), tools.map { it.jsonObject.getValue("tool_call_id").jsonPrimitive.content })
        val receipts = tools.map { Json.parseToJsonElement(it.jsonObject.getValue("content").jsonPrimitive.content).jsonObject }
        assertTrue(receipts.all { it.getValue("verified").jsonPrimitive.content == "false" })
        assertEquals(listOf("本次画面可见时钟", "本次画面可见地图"), receipts.map { it.getValue("summary").jsonPrimitive.content })
        assertTrue(vm.book!!.active.messages.none { it.card?.logs.orEmpty().any { line -> "画面可见" in line } })
    }

    @Test fun scopedReadNeverReleasesAQueuedWrite() = delegation(inspectCount = 1) { requests, _ ->
        task.value = TaskSnapshot("run-12", "打开时钟", 10, TaskStatus.OBSERVED, steps = 1, message = "时钟")
        idle()
        assertEquals(2, requests.size)
        assertTrue(requests.last().toString().contains("INTERRUPTED"))
        assertFalse(vm.book!!.active.messages.any { it.card?.instruction == "打开地图" })
        assertNull(vm.autoStartCandidate)
    }

    @Test fun submittedIsNotProofToRunAnotherDeviceAction() = unverifiedQueue(TaskStatus.SUBMITTED)

    @Test fun readingTextDoesNotAuthorizeAnotherDeviceAction() = unverifiedQueue(TaskStatus.OBSERVED)

    @Test fun modelReportIsNotProofToRunAnotherDeviceAction() = unverifiedQueue(TaskStatus.MODEL_REPORTED_COMPLETE)

    @Test fun cancellationAbortsRemainingDeviceQueueButClosesEveryToolId() = delegation(true) { requests, _ ->
        task.value = TaskSnapshot("run-12", "打开时钟", 11, TaskStatus.CANCELLED)
        idle()
        assertEquals(2, requests.size)
        assertTrue(requests.last().toString().contains("INTERRUPTED"))
        assertFalse(vm.book!!.active.messages.any { it.card?.instruction == "打开地图" })
    }
}
