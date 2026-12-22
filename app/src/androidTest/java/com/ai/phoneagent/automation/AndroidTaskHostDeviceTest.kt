package com.ai.phoneagent.automation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.ListPlan
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScrollDirection
import com.ai.phoneagent.core.automation.SwipePlan
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real JNI session and Android host. Only the model and physical device are scripted. */
@RunWith(AndroidJUnit4::class)
class AndroidTaskHostDeviceTest {
    private val strings = InstrumentationRegistry.getInstrumentation().targetContext.resources

    private class Device : TaskDevice {
        val observations = mutableListOf<Boolean>()
        val actions = mutableListOf<JsonObject>()
        val resolved = mutableListOf<String>()
        val reads get() = observations.size
        val captures get() = observations.count { it }
        var images = 0
        var ready = true
        var closed = false
        var surface: Boolean? = null
        var revision = 0
        var advanceOnDispatch = true
        var label = "提交"
        var caption: String? = null
        var packageName = "example.fixture"
        var protectedPage = false
        var result = "DISPATCHED"
        var failure: Exception? = null
        var lists: (() -> JsonArray)? = null
        private var lastKey = ""

        override suspend fun prepare(background: Boolean): Boolean {
            check(surface == null)
            surface = background
            return ready
        }

        override fun resolve(target: String, kind: String, pin: String?): String {
            assertEquals(if (target == "地图") "label" else "package", kind)
            assertEquals(null, pin)
            resolved += target
            return when (target) {
                "地图", "example.maps" -> "example.maps"
                "com.android.chrome" -> target
                else -> ""
            }
        }

        override suspend fun observe(image: Boolean): JsonObject {
            check(surface != null && !closed)
            observations += image
            val content = "frame-$revision"
            lastKey = "$content-$image"
            return buildJsonObject {
                put("type", "observed")
                put("observation", buildJsonObject {
                    put("package", packageName)
                    if (packageName == "com.ai.phoneagent") put("host", true)
                    if (packageName == "com.android.chrome") {
                        put("windowKey", "chrome-window")
                        put("controls", buildJsonObject {
                            put("2", buildJsonObject {
                                put("longClickable", true)
                                put("clickable", true)
                                caption?.let { put("caption", it) }
                            })
                        })
                    }
                    if (packageName == "com.miui.gallery") {
                        put("windowKey", "gallery-window")
                        put("controls", buildJsonObject {
                            put("2", buildJsonObject {
                                put("role", "图片")
                                put("clickable", true)
                                put("bounds", Json.parseToJsonElement("[0,240,350,590]"))
                            })
                        })
                    }
                    put("text", "private-page-text")
                    put("protected", protectedPage)
                    put("key", lastKey)
                    put("contentKey", content)
                    put("width", 1080)
                    put("height", 2400)
                    put("hasImage", image)
                    put("targets", buildJsonObject {
                        put("1", "详情")
                        put("2", label)
                    })
                    lists?.invoke()?.let { put("lists", it) }
                })
            }
        }

        override suspend fun dispatch(effect: JsonObject): JsonObject {
            check(surface != null && !closed)
            assertEquals(lastKey, effect.string("key"))
            actions += effect
            failure?.let { throw it }
            val action = effect.getValue("action").jsonObject
            if (result == "DISPATCHED") {
                if (advanceOnDispatch) revision++
                if (action.string("name") == "launch") {
                    packageName = action.getValue("fields").jsonObject.string("package")
                }
            }
            return dispatchEvent(result)
        }

        override fun image(): PhoneAgentAccessibilityService.ScreenshotData {
            check(observations.last() && !closed)
            images++
            return PhoneAgentAccessibilityService.ScreenshotData(10, 10, "Zml4dHVyZQ==")
        }

        override fun close() { closed = true }
    }

    private class Turn(val request: AutomationRequest, val number: Int) {
        val tools = request.tools.map { it.jsonObject.getValue("function").jsonObject.string("name") }
        val messages = request.messages.map { it.jsonObject }
        val hasImage = messages.last()["content"] is JsonArray

        init {
            assertEquals("system", messages.first().string("role"))
            assertEquals(tools.size, tools.distinct().size)
            val ids = mutableSetOf<String>()
            for ((index, message) in messages.withIndex()) {
                when (message.string("role")) {
                    "assistant" -> {
                        val calls = message.getValue("tool_calls").jsonArray
                        assertTrue(calls.isNotEmpty())
                        for ((offset, raw) in calls.withIndex()) {
                            val call = raw.jsonObject
                            assertEquals("function", call.string("type"))
                            assertTrue(call.getValue("function").jsonObject.string("name") in tools)
                            assertTrue(ids.add(call.string("id")))
                            val next = messages[index + 1 + offset]
                            assertEquals("tool", next.string("role"))
                            assertEquals(call.string("id"), next.string("tool_call_id"))
                        }
                    }
                    "tool" -> assertTrue(message.string("tool_call_id") in ids)
                }
            }
        }

        fun receipt(code: String, ok: Boolean = true): JsonObject {
            val message = messages.last { it.string("role") == "tool" }
            val result = Json.parseToJsonElement(message.string("content")).jsonObject
            assertEquals(code, result.string("code"))
            assertEquals(ok, result.getValue("ok").jsonPrimitive.boolean)
            return result
        }

        fun call(name: String, args: String = "{}", id: String = "call-$number"): JsonObject {
            assertTrue("Missing tool $name in $tools", name in tools)
            return buildJsonObject {
                put("role", "assistant")
                put("tool_calls", buildJsonArray {
                    add(buildJsonObject {
                        put("id", id)
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", name)
                            put("arguments", args)
                        })
                    })
                })
            }
        }

        fun finish() = call("finish", """{"message":"已核对"}""")
        fun tap(id: Int = 1) = call("tap", """{"id":$id}""")
    }

    private fun spec(
        mode: ScreenMode = ScreenMode.ACCESSIBILITY,
        level: AutomationLevel = AutomationLevel.BALANCED,
        goal: String = "测试任务",
        background: Boolean? = mode == ScreenMode.VIRTUAL,
        idle: Long = 180_000L,
        effort: ReasoningEffort = ReasoningEffort.DEFAULT,
        original: String? = null,
    ) = RunSpec(
        "jni-fixture", goal, AgentConfiguration(screenMode = mode, idleTimeoutMs = idle),
        level, "", "", "offline-script", false, background = background, reasoningEffort = effort, userRequest = original,
    )

    private suspend fun task(
        device: Device,
        run: RunSpec = spec(),
        controls: Channel<ControlEvent> = Channel(4),
        notices: () -> List<Int> = { emptyList() },
        reviewer: ApprovalAgent? = null,
        onFrame: suspend (TaskSnapshot) -> Unit = { assertEquals(TaskStatus.RUNNING, it.status) },
        respond: suspend Turn.() -> JsonObject,
    ): TaskSnapshot = withTimeout(15_000) {
        var number = 0
        val model = AutomationModel { Turn(it, ++number).respond() }
        val initial = TaskSnapshot(run.runId, run.goal, 1L, sequence = 7L, level = run.level.name)
        var sequence = initial.sequence
        val terminal = device.use {
            AndroidTaskHost(strings, run, it, model, controls, notices, reviewer).run(initial) { frame ->
                assertFalse(device.closed)
                assertEquals(run.runId, frame.runId)
                assertEquals(++sequence, frame.sequence)
                assertEquals(frame.status in setOf(TaskStatus.WAITING_CONFIRM, TaskStatus.WAITING_INPUT,
                    TaskStatus.VERIFY, TaskStatus.TAKE_OVER), frame.promptId > 0)
                onFrame(frame)
            }
        }
        assertTrue(device.closed)
        assertEquals(sequence + 1, terminal.sequence)
        assertEquals(run.runId, terminal.runId)
        assertTrue(terminal.status.isTerminal)
        assertFalse(terminal.log.contains("private-"))
        assertFalse(terminal.log.contains("Zml4dHVyZQ"))
        terminal
    }

    @Test fun allDriversKeepOneSessionAndPairToolResultsAcrossUserPrompts(): Unit = runBlocking {
        for (mode in ScreenMode.entries) {
            val device = Device()
            val controls = Channel<ControlEvent>(4)
            val prompts = mutableListOf<TaskStatus>()
            val terminal = task(device, spec(mode), controls, onFrame = { frame ->
                if (frame.promptId != 0L) prompts += frame.status
                when (frame.status) {
                    TaskStatus.WAITING_INPUT -> {
                        controls.send(ControlEvent("accept", "old-answer", frame.promptId - 1))
                        controls.send(ControlEvent("accept", "private-answer", frame.promptId))
                    }
                    TaskStatus.WAITING_CONFIRM -> controls.send(ControlEvent("accept", token = frame.promptId))
                    else -> assertEquals(TaskStatus.RUNNING, frame.status)
                }
            }) {
                assertFalse(hasImage)
                assertFalse("select_display" in tools)
                when (number) {
                    1 -> {
                        assertFalse(request.messages.toString().contains("private-page-text"))
                        call("note", """{"text":"private-note"}""")
                    }
                    2 -> {
                        receipt("noted")
                        call("interact", """{"message":"日期"}""")
                    }
                    3 -> {
                        val data = receipt("answered").getValue("data").jsonObject
                        assertEquals("private-answer", data.string("answer"))
                        call("tap", """{"id":"not-an-integer"}""")
                    }
                    4 -> {
                        request.assertCompactFeedback("invalid_arguments", ok = false)
                        assertFalse(request.messages.toString().contains("not-an-integer"))
                        assertFalse(request.messages.toString().contains("private-answer"))
                        call("read_screen")
                    }
                    5 -> {
                        val data = receipt("screen").getValue("data").jsonObject
                        assertEquals("private-page-text", data.string("text"))
                        assertEquals(2, data.getValue("elements").jsonArray.size)
                        tap(2)
                    }
                    6 -> {
                        receipt("dispatched")
                        assertFalse(request.messages.toString().contains("private-page-text"))
                        call("read_screen")
                    }
                    7 -> { receipt("screen"); finish() }
                    else -> error("unexpected model request")
                }
            }
            assertEquals(listOf(TaskStatus.WAITING_INPUT, TaskStatus.WAITING_CONFIRM), prompts)
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, terminal.status)
            assertEquals(1, terminal.steps)
            assertEquals("tap", device.actions.single().getValue("action").jsonObject.string("name"))
            assertEquals(mode == ScreenMode.VIRTUAL, device.captures > 0)
            assertEquals(0, device.images)
            assertTrue(terminal.log.contains(strings.getString(R.string.automation_engine_log_tool_error)))
        }
    }

    @Test fun fullSkipsConsentButRequiresVisibleElementsAndFreshCompletionEvidence(): Unit = runBlocking {
        val device = Device()
        val result = task(device, spec(level = AutomationLevel.FULL)) {
            when (number) {
                1 -> tap(2)
                2 -> { receipt("read_required", false); call("find_element", """{"query":"提交"}""") }
                3 -> {
                    val matches = receipt("matches").getValue("data").jsonObject.getValue("matches").jsonArray
                    assertEquals(2, matches.single().jsonObject.getValue("id").jsonPrimitive.int)
                    tap(1)
                }
                4 -> { receipt("read_required", false); tap(2) }
                5 -> { receipt("dispatched"); finish() }
                6 -> { receipt("not_verified", false); call("read_screen") }
                7 -> { receipt("screen"); finish() }
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, device.actions.size)
        assertEquals(1, result.steps)
        assertEquals(0, device.captures)
    }

    @Test fun onlyExplicitImageToolExposesOneFrameAndAuthorizesCoordinates(): Unit = runBlocking {
        for (mode in listOf(ScreenMode.ACCESSIBILITY, ScreenMode.VIRTUAL)) {
            val device = Device()
            val result = task(device, spec(mode, AutomationLevel.FULL)) {
                val point = """{"element":[500,500]}"""
                assertEquals(number == 3 || number == 6, hasImage)
                assertEquals(hasImage, request.messages.toString().contains("Zml4dHVyZQ=="))
                when (number) {
                    1 -> call("tap", point)
                    2 -> { receipt("image_required", false); call("observe_image") }
                    3 -> {
                        receipt("image")
                        assertEquals("user", messages.last().string("role"))
                        val image = messages.last().getValue("content").jsonArray.first().jsonObject
                        assertEquals("data:image/jpeg;base64,Zml4dHVyZQ==", image.getValue("image_url").jsonObject.string("url"))
                        // The isolated display binds the same local frame during read_screen.
                        // That frame must not keep the previous image authorization alive.
                        call("read_screen")
                    }
                    4 -> { receipt("screen"); call("tap", point) }
                    5 -> { receipt("image_required", false); call("observe_image") }
                    6 -> { receipt("image"); call("tap", point) }
                    7 -> { receipt("dispatched"); call("tap", point) }
                    8 -> { receipt("image_required", false); call("read_screen") }
                    9 -> { receipt("screen"); finish() }
                    else -> error("unexpected model request")
                }
            }
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
            assertEquals(2, device.images)
            assertEquals(mode == ScreenMode.VIRTUAL, device.captures > 2)
            val point = device.actions.single().getValue("point").jsonObject
            assertEquals(540, point.getValue("x").jsonPrimitive.int)
            assertEquals(1200, point.getValue("y").jsonPrimitive.int)
        }
    }

    @Test fun approvedQueryOnlyReturnsMetadataFromTheRecheckedVirtualPage(): Unit = runBlocking {
        val device = Device()
        val controls = Channel<ControlEvent>(4)
        val result = task(device, spec(ScreenMode.VIRTUAL), controls, onFrame = { frame ->
            if (frame.status == TaskStatus.WAITING_CONFIRM) {
                assertTrue(frame.message.contains("example.fixture"))
                controls.send(ControlEvent("accept", token = frame.promptId))
            }
        }) {
            assertFalse(hasImage)
            when (number) {
                1 -> call("get_page_info")
                2 -> {
                    val data = receipt("metadata").getValue("data").jsonObject
                    assertEquals(setOf("package", "width", "height", "elements"), data.keys)
                    assertEquals("example.fixture", data.string("package"))
                    assertEquals(2, device.captures)
                    call("read_screen")
                }
                3 -> { receipt("screen"); finish() }
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(0, device.images)
        assertEquals(0, result.steps)
        assertTrue(device.actions.isEmpty())
    }

    @Test fun smartApprovalIsIsolatedAndRequiresTheOriginalTargetAfterTheReply(): Unit = runBlocking {
        for (mode in listOf("approved", "offline", "invalid", "ask", "stale")) {
            val manual = mode in listOf("offline", "invalid", "ask")
            val reason = strings.getString(if (mode == "ask") R.string.automation_smart_manual
                else R.string.automation_smart_unavailable)
            val device = Device().apply { label = "收藏" }
            val controls = Channel<ControlEvent>(4)
            var reviews = 0
            var confirmations = 0
            val reviewer = ApprovalAgent { request ->
                val review = Turn(request, ++reviews)
                assertEquals(listOf("review_action"), review.tools)
                assertEquals(2, review.messages.size)
                val facts = Json.parseToJsonElement(review.messages.last().string("content")).jsonObject
                assertEquals("收藏文章", facts.string("user_request"))
                assertFalse("private-" in request.toString())
                if (mode == "offline") throw java.io.IOException("private-provider-response")
                if (mode == "stale") device.revision++
                review.call("review_action", buildJsonObject {
                    put("request_id", if (mode == "invalid") "wrong-request" else facts.string("request_id"))
                    put("decision", if (mode == "ask") "ask" else "approve")
                }.toString())
            }
            val result = task(device, spec(level = AutomationLevel.SMART, original = "收藏文章"),
                controls, reviewer = reviewer, onFrame = { frame ->
                    if (frame.status == TaskStatus.WAITING_CONFIRM) {
                        confirmations++
                        assertTrue(frame.message.startsWith(reason))
                        assertTrue("收藏" in frame.message)
                        controls.send(ControlEvent("reject", token = frame.promptId))
                    }
                }) {
                assertFalse("review_action" in tools || "收藏文章" in messages.toString())
                when (number) {
                    1 -> call("read_screen")
                    2 -> tap(2)
                    3 -> {
                        if (mode == "stale") receipt("stale", false) else receipt("dispatched")
                        call("read_screen")
                    }
                    4 -> { receipt("screen"); finish() }
                    else -> error("Unexpected planner retry")
                }
            }
            assertEquals(1, reviews)
            assertEquals(if (manual) 1 else 0, confirmations)
            assertEquals(manual, reason in result.log)
            assertEquals(if (mode == "approved") 1 else 0, device.actions.size)
            assertEquals(device.actions.size, result.steps)
            assertEquals(if (manual) TaskStatus.CANCELLED else TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        }
    }

    @Test fun smartReviewCanRequestANewTargetWithoutAskingOrExecutingTheFirstTap(): Unit = runBlocking {
        val user = "在 Chrome 搜索雷军并查看照片"
        val device = Device().apply {
            packageName = "com.android.chrome"
            label = "推荐内容"
        }
        val ids = mutableSetOf<String>()
        val reviewer = ApprovalAgent { request ->
            val review = Turn(request, ids.size + 1)
            val facts = Json.parseToJsonElement(review.messages.last().string("content")).jsonObject
            val proposal = facts.getValue("proposal").jsonObject
            assertEquals(user, facts.string("user_request"))
            assertEquals(device.label, proposal.getValue("target").jsonObject.string("label"))
            assertEquals("inspect", proposal.string("model_intent"))
            assertTrue(device.actions.isEmpty())
            assertEquals(ids.isEmpty(), "retarget" in request.tools.toString())
            assertTrue(ids.add(facts.string("request_id")))
            review.call("review_action", buildJsonObject {
                put("request_id", facts.string("request_id"))
                put("decision", if (ids.size == 1) "retarget" else "approve")
            }.toString())
        }
        val run = spec(level = AutomationLevel.SMART, original = user, goal = user)
        val result = task(device, run, reviewer = reviewer, onFrame = {
            assertEquals(it.message, TaskStatus.RUNNING, it.status)
        }) {
            when (number) {
                1 -> call("read_screen")
                2, 4 -> {
                    receipt("screen")
                    call("tap", """{"id":2,"intent":"inspect"}""")
                }
                3 -> {
                    val state = Json.parseToJsonElement(messages[1].string("content")).jsonObject
                    assertEquals("review_retarget", state.getValue("previous_result").jsonObject.string("code"))
                    assertTrue(device.actions.isEmpty())
                    device.revision++
                    device.label = "雷军照片"
                    call("read_screen")
                }
                5 -> { receipt("dispatched"); call("read_screen") }
                6 -> { receipt("screen"); finish() }
                else -> error("Unexpected planner retry")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertTrue(strings.getString(R.string.automation_smart_retarget) in result.log)
        assertEquals(2, ids.size)
        assertEquals(1, result.steps)
        val fields = device.actions.single().getValue("action").jsonObject.getValue("fields").jsonObject
        assertEquals(setOf("id"), fields.keys)
    }

    @Test fun smartGallerySubmitsAnActualToolAndNeverApprovesAQuestion(): Unit = runBlocking {
        val device = Device().apply {
            packageName = "com.miui.gallery"
            label = "Screenshot_20261221_144500.jpg"
        }
        val user = "打开相册，点开第一张照片"
        val run = spec(level = AutomationLevel.SMART, original = user, goal = "$user，不要分享。",
            effort = ReasoningEffort.ULTRA)
        var reviews = 0
        val result = task(device, run, reviewer = ApprovalAgent { request ->
            val review = Turn(request, ++reviews)
            assertEquals(listOf("review_action"), review.tools)
            assertFalse("Screenshot_" in request.toString() || "private-page" in request.toString())
            val facts = Json.parseToJsonElement(review.messages.last().string("content")).jsonObject
            assertEquals(user, facts.string("user_request"))
            val proposal = facts.getValue("proposal").jsonObject
            assertEquals("tap", proposal.string("operation"))
            val target = proposal.getValue("target").jsonObject
            assertEquals("image_thumbnail", target.string("control"))
            assertEquals(1, target.getValue("visible_index").jsonPrimitive.int)
            review.call("review_action", buildJsonObject {
                put("request_id", facts.string("request_id"))
                put("decision", "approve")
            }.toString())
        }) {
            when (number) {
                1 -> call("read_screen")
                2 -> call("interact", """{"message":"是否能点击第一张照片？"}""")
                3, 4 -> {
                    val state = Json.parseToJsonElement(messages[1].string("content")).jsonObject
                    assertEquals("approval_by_tool", state.getValue("previous_result").jsonObject.string("code"))
                    receipt("screen")
                    assertEquals(0, reviews)
                    if (number == 3) call("take_over", """{"message":"可以点击这张照片吗？"}""") else tap(2)
                }
                5 -> { receipt("dispatched"); call("read_screen") }
                6 -> { receipt("screen"); finish() }
                else -> error("Unexpected planner retry")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, reviews)
        assertEquals(1, result.steps)
        assertEquals("tap", device.actions.single().getValue("action").jsonObject.string("name"))
    }

    @Test fun smartReviewsEachRealTapInSequenceWithoutAskingTheUser(): Unit = runBlocking {
        val labels = listOf("图片", "推荐", "分类")
        val user = "打开浏览器，依次点图片、推荐和分类，不要下单或支付"
        for (mode in listOf(ScreenMode.ACCESSIBILITY, ScreenMode.VIRTUAL)) {
            val device = Device().apply {
                packageName = "com.android.chrome"
                label = ""
                caption = labels.first()
            }
            val ids = mutableSetOf<String>()
            val run = spec(mode, AutomationLevel.SMART, user, original = user)
            val result = task(device, run, reviewer = ApprovalAgent { request ->
                val review = Turn(request, ids.size + 1)
                assertEquals(listOf("review_action"), review.tools)
                val facts = Json.parseToJsonElement(review.messages.last().string("content")).jsonObject
                val proposal = facts.getValue("proposal").jsonObject
                assertEquals(user, facts.string("user_request"))
                assertEquals("tap", proposal.string("operation"))
                assertEquals(labels[ids.size], proposal.getValue("target").jsonObject.string("label"))
                assertTrue(ids.add(facts.string("request_id")))
                review.call("review_action", buildJsonObject {
                    put("request_id", facts.string("request_id"))
                    put("decision", "approve")
                }.toString())
            }) {
                when (number) {
                    1 -> call("read_screen")
                    2, 4, 6 -> {
                        receipt("screen")
                        tap(2)
                    }
                    3, 5, 7 -> {
                        receipt("dispatched")
                        device.caption = labels.getOrNull(device.actions.size)
                        call("read_screen")
                    }
                    8 -> finish()
                    else -> error("Unexpected planner retry")
                }
            }
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
            assertEquals(3, ids.size)
            assertEquals(3, result.steps)
            assertEquals(3, device.actions.size)
        }
    }

    @Test fun chromeReceivesFreshToolsInsteadOfHandingAStaleCatalogToTheUser(): Unit = runBlocking {
        val device = Device().apply {
            packageName = "com.ai.phoneagent"
            label = "雷军图片"
        }
        val goal = "在浏览器搜索雷军并长按图片查看菜单"
        var reviews = 0
        val reviewer = ApprovalAgent { request ->
            val review = Turn(request, ++reviews)
            val facts = Json.parseToJsonElement(review.messages.last().string("content")).jsonObject
            assertEquals(goal, facts.string("user_request"))
            assertFalse("private-page-text" in request.toString())
            assertEquals("雷军图片", facts.getValue("proposal").jsonObject.getValue("target").jsonObject.string("label"))
            review.call("review_action", buildJsonObject {
                put("request_id", facts.string("request_id"))
                put("decision", "approve")
            }.toString())
        }
        val result = task(device, spec(level = AutomationLevel.SMART, original = goal, goal = goal), reviewer = reviewer) {
            when (number) {
                1 -> {
                    assertEquals(listOf("launch", "wait", "note", "interact", "take_over"), tools)
                    call("launch", """{"app":"com.android.chrome"}""")
                }
                2 -> {
                    receipt("dispatched")
                    call("take_over", """{"message":"已打开 Chrome，但仅提供 launch/wait/note/interact/take_over，缺少 read_screen 和 long_press 工具。请人工接管。"}""")
                }
                3 -> {
                    assertTrue(tools.containsAll(listOf("read_screen", "observe_image", "tap", "long_press")))
                    assertFalse("请人工接管" in messages.toString())
                    call("get_page_info")
                }
                4 -> { receipt("metadata"); call("read_screen") }
                5 -> {
                    assertTrue("long_press" in receipt("screen").toString())
                    call("long_press", """{"id":2}""")
                }
                6 -> { receipt("dispatched"); call("read_screen") }
                7 -> { receipt("screen"); finish() }
                else -> error("unexpected planner retry")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, reviews)
        assertEquals(listOf("launch", "longpress"), device.actions.map { it.getValue("action").jsonObject.string("name") })
        assertEquals(2, result.steps)
    }

    @Test fun approvalIsInvalidatedIfThePageChangesBeforeDispatch(): Unit = runBlocking {
        val device = Device()
        val controls = Channel<ControlEvent>(4)
        val result = task(device, controls = controls, onFrame = { frame ->
            if (frame.status == TaskStatus.WAITING_CONFIRM) {
                device.revision++
                controls.send(ControlEvent("accept", token = frame.promptId))
            }
        }) {
            when (number) {
                1 -> call("read_screen")
                2 -> tap(2)
                3 -> { receipt("stale", false); call("read_screen") }
                4 -> { receipt("screen"); finish() }
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertTrue(device.actions.isEmpty())
        assertEquals(0, result.steps)
    }

    @Test fun unknownOutcomeIsObservedAndVerifiedButNeverReplayed(): Unit = runBlocking {
        val device = Device().apply { result = "OUTCOME_UNKNOWN" }
        val controls = Channel<ControlEvent>(4)
        val result = task(device, controls = controls, onFrame = { frame ->
            if (frame.status == TaskStatus.VERIFY) {
                assertEquals(3, device.reads)
                controls.send(ControlEvent("accept", token = frame.promptId))
            }
        }) {
            when (number) {
                1 -> call("read_screen")
                2 -> tap()
                3 -> { receipt("verified_by_user"); call("read_screen") }
                4 -> tap()
                5 -> { receipt("replay_blocked", false); call("read_screen") }
                6 -> finish()
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, device.actions.size)
        assertEquals(1, result.steps)
    }

    @Test fun unchangedPageCannotBeReportedCompleteOrTappedRepeatedly(): Unit = runBlocking {
        val device = Device().apply { advanceOnDispatch = false }
        val result = task(device) {
            when (number) {
                1 -> call("read_screen")
                2 -> tap()
                3 -> { receipt("unchanged", false); call("read_screen") }
                4 -> finish()
                5 -> { receipt("not_verified", false); tap() }
                6 -> {
                    receipt("replay_blocked", false)
                    device.advanceOnDispatch = true
                    call("back")
                }
                7 -> { receipt("dispatched"); call("read_screen") }
                8 -> finish()
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(listOf("tap", "back"), device.actions.map { it.getValue("action").jsonObject.string("name") })
        assertEquals(2, result.steps)
    }

    @Test fun recoverableRefusalNeedsFreshEvidenceAndDoesNotSpendAnInputStep(): Unit = runBlocking {
        val device = Device().apply { result = "FOCUS_REQUIRED" }
        val result = task(device) {
            when (number) {
                1 -> call("read_screen")
                2 -> tap()
                3 -> {
                    receipt("focus_required", false)
                    assertEquals(3, device.reads)
                    device.result = "DISPATCHED"
                    finish()
                }
                4 -> { receipt("not_verified", false); call("read_screen") }
                5 -> tap()
                6 -> { receipt("dispatched"); call("read_screen") }
                7 -> finish()
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(2, device.actions.size)
        assertEquals(1, result.steps)
    }

    @Test fun modelAccessIsNotReportedAsAMissingPhonePermission(): Unit = runBlocking {
        for (status in listOf(401, 403)) for (display in listOf(null, false)) {
            val device = Device()
            val result = task(device, spec(background = display)) {
                assertEquals(1, number)
                throw AutomationRequestFailure(false, message = "private-http", httpStatus = status)
            }
            assertEquals(TaskStatus.FAILED, result.status)
            assertTrue(result.message.contains(status.toString()))
            assertTrue(result.log.contains(result.message))
            assertFalse(result.log.contains("private-http"))
            assertTrue(device.actions.isEmpty())
        }
    }

    @Test fun transportFailureRequiresVerificationButPermissionDenialStopsImmediately(): Unit = runBlocking {
        for (failure in listOf(IOException("private-transport"), SecurityException("private-permission"))) {
            val device = Device().also { it.failure = failure }
            val controls = Channel<ControlEvent>(4)
            var verified = false
            val result = task(device, controls = controls, onFrame = { frame ->
                if (frame.status == TaskStatus.VERIFY) {
                    verified = true
                    assertEquals(3, device.reads)
                    controls.send(ControlEvent("reject", token = frame.promptId))
                }
            }) {
                when (number) {
                    1 -> call("read_screen")
                    2 -> tap()
                    else -> error("unexpected request after dispatch failure")
                }
            }
            assertEquals(failure is IOException, verified)
            assertEquals(if (verified) TaskStatus.CANCELLED else TaskStatus.FAILED, result.status)
            assertEquals(if (verified) 1 else 0, result.steps)
            assertEquals(1, device.actions.size)
            assertFalse(result.message.contains("private-"))
            if (failure is SecurityException) {
                assertTrue(result.message.contains("Android"))
                assertTrue(result.log.contains(result.message))
                assertFalse(result.log.contains("private-"))
            }
        }
    }

    @Test fun evenFullNeverExposesProtectedScreensToTheModel(): Unit = runBlocking {
        val device = Device().apply { protectedPage = true }
        val controls = Channel<ControlEvent>(4)
        val result = task(device, spec(ScreenMode.VIRTUAL, AutomationLevel.FULL), controls, onFrame = { frame ->
            if (frame.status == TaskStatus.TAKE_OVER) {
                controls.send(ControlEvent("reject", token = frame.promptId))
            }
        }) { error("protected page reached model") }
        assertEquals(TaskStatus.CANCELLED, result.status)
        assertEquals(0, device.captures)
        assertTrue(device.actions.isEmpty())
    }

    @Test fun pauseCancelsPendingModelWorkAndResumeReobservesBeforeContinuing(): Unit = runBlocking {
        val device = Device()
        val controls = Channel<ControlEvent>(4)
        var cancelled = false
        val result = task(device, controls = controls, onFrame = { frame ->
            if (frame.status == TaskStatus.PAUSED) {
                assertTrue(cancelled)
                controls.send(ControlEvent("resume"))
            }
        }) {
            when (number) {
                1 -> call("read_screen")
                2 -> {
                    receipt("screen")
                    try {
                        controls.send(ControlEvent("pause"))
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
                3 -> {
                    assertEquals(3, device.reads)
                    tap()
                }
                4 -> { receipt("read_required", false); call("read_screen") }
                5 -> { receipt("screen"); finish() }
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(4, device.reads)
        assertTrue(device.actions.isEmpty())
    }

    @Test fun cancelStopsInFlightModelWithoutRetryOrDispatch(): Unit = runBlocking {
        val device = Device()
        val controls = Channel<ControlEvent>(4)
        var cancelled = false
        val result = task(device, controls = controls) {
            assertEquals(1, number)
            try {
                controls.send(ControlEvent("cancel"))
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertTrue(cancelled)
        assertEquals(TaskStatus.CANCELLED, result.status)
        assertTrue(device.actions.isEmpty())
    }

    @Test fun retryableRequestFailureReusesTheReceiptWithoutRepeatingTheAction(): Unit = runBlocking {
        val device = Device()
        var failedRequest: AutomationRequest? = null
        val notice = R.string.automation_reasoning_unsupported
        val result = task(device, spec(effort = ReasoningEffort.HIGH), notices = { listOf(notice) }) {
            when (number) {
                1 -> call("read_screen")
                2 -> tap()
                3 -> {
                    receipt("dispatched")
                    failedRequest = request
                    throw AutomationRequestFailure(true, 1, "private-transport")
                }
                4 -> {
                    assertEquals(failedRequest, request)
                    call("read_screen")
                }
                5 -> finish()
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, device.actions.size)
        assertTrue(result.log.contains(strings.getString(R.string.automation_engine_log_retry)))
        assertEquals(1, result.log.lines().count { it == strings.getString(notice) })
    }

    @Test fun reusedCallIdAndParallelCallsAreRejectedBeforeAnyInput(): Unit = runBlocking {
        for (parallel in listOf(false, true)) {
            val device = Device()
            val result = task(device) {
                when (number) {
                    1 -> call("read_screen")
                    2 -> if (parallel) {
                        val first = tap().getValue("tool_calls").jsonArray.single()
                        val second = call("back", id = "second").getValue("tool_calls").jsonArray.single()
                        buildJsonObject { put("tool_calls", JsonArray(listOf(first, second))) }
                    } else {
                        call("tap", """{"id":1}""", id = "call-1")
                    }
                    3 -> {
                        assertTrue(messages[1].string("content").contains("retry_tools"))
                        finish()
                    }
                    else -> error("unexpected retry")
                }
            }
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
            assertTrue(device.actions.isEmpty())
        }
    }

    @Test fun missingAndMixedCallsRetryThenTwoReadsShareOneObservation(): Unit = runBlocking {
        val device = Device()
        val result = task(device) {
            when (number) {
                1 -> buildJsonObject { put("tool_calls", JsonArray(emptyList())) }
                2, 3 -> {
                    assertTrue(messages[1].string("content").contains("retry_tools"))
                    val read = call("read_screen", id = "screen").getValue("tool_calls").jsonArray.single()
                    val other = if (number == 2) tap() else call("find_element", """{"query":"详情"}""")
                    buildJsonObject { put("tool_calls", JsonArray(listOf(read, other.getValue("tool_calls").jsonArray.single()))) }
                }
                4 -> {
                    assertEquals("screen", messages[messages.lastIndex - 1].string("tool_call_id"))
                    receipt("matches")
                    finish()
                }
                else -> error("unexpected request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertTrue(device.actions.isEmpty())
        assertEquals(2, device.observations.size)
    }

    @Test fun repeatedInvalidToolArgumentsStopWithoutPhysicalInputOrTimeout(): Unit = runBlocking {
        val device = Device()
        var requests = 0
        val result = task(device) {
            if (number > 1) request.assertCompactFeedback("invalid_arguments", ok = false)
            assertTrue(++requests <= 4)
            call("tap", """{"id":-1}""")
        }
        assertEquals(TaskStatus.STOP, result.status)
        assertEquals(4, requests)
        assertEquals(0, result.steps)
        assertTrue(device.actions.isEmpty())
    }

    @Test fun waitRespectsIdleDeadline(): Unit = runBlocking {
        val result = withTimeout(5_000) {
            task(Device(), spec(idle = 400)) {
                assertEquals(1, number)
                call("wait", """{"duration_ms":60000}""")
            }
        }
        assertEquals(TaskStatus.TIMEOUT, result.status)
        assertEquals(1, result.steps)
    }

    @Test fun reasoningBudgetIsIndependentOfIdleDeadlineAndBoundsNativeRequests() {
        for ((effort, expected) in mapOf(
            ReasoningEffort.DEFAULT to 45_000L,
            ReasoningEffort.NONE to 45_000L,
            ReasoningEffort.MINIMAL to 45_000L,
            ReasoningEffort.LOW to 60_000L,
            ReasoningEffort.MEDIUM to 90_000L,
            ReasoningEffort.HIGH to 150_000L,
            // The separate 180s idle budget remains an upper bound.
            ReasoningEffort.XHIGH to 180_000L,
            ReasoningEffort.MAX to 180_000L,
            ReasoningEffort.ULTRA to 180_000L,
        )) {
            val config = spec(background = null, effort = effort).configJson()
            assertEquals(effort.wire, config.string("reasoningEffort"))
            assertEquals(180_000L, config.getValue("idleTimeoutMs").jsonPrimitive.long)
            val terminal = NativeAgent.run(config.toString(), NativePort { payload ->
                val turn = Json.parseToJsonElement(payload).jsonObject
                assertEquals("request", turn.getValue("effect").jsonObject.string("type"))
                assertEquals(expected, turn.getValue("timeoutMs").jsonPrimitive.long)
                buildJsonObject {
                    put("runId", turn.getValue("runId"))
                    put("sequence", turn.getValue("sequence"))
                    put("event", signal("cancel"))
                }.toString()
            })
            assertEquals("CANCELLED", Json.parseToJsonElement(checkNotNull(terminal)).jsonObject.string("status"))
        }
    }

    @Test fun confirmedScrollCanProgressDespiteUnchangedTree(): Unit = runBlocking {
        val device = Device().apply { result = "SCROLLED" }
        val result = task(device) {
            when (number) {
                1 -> call("read_screen")
                2 -> call("scroll", """{"direction":"down"}""")
                3 -> { receipt("scrolled"); call("read_screen") }
                4 -> call("scroll", """{"direction":"down"}""")
                5 -> { receipt("scrolled"); call("read_screen") }
                6 -> finish()
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(2, result.steps)
        assertEquals(2, device.actions.size)
        for (effect in device.actions) {
            val swipe = Json.decodeFromJsonElement(SwipePlan.serializer(), effect.getValue("swipe"))
            assertEquals(SwipePlan(540, 1824, 540, 624, 400, ScrollDirection.DOWN), swipe)
        }
        assertEquals(0, device.captures)
    }

    @Test fun nativeListAnimationConsumesNoExtraActionOrModelTurn(): Unit = runBlocking {
        val device = Device()
        var animationReads = 0
        device.lists = {
            val row = if (device.actions.isEmpty()) 1 else listOf(7, 19, 37)[(animationReads++).coerceAtMost(2)]
            Json.parseToJsonElement("""
                [
                    {"key":"left","visible":[{"row":37}]},
                    {"key":"right","canPosition":true,"rows":60,"columns":1,"down":true,
                     "visible":[{"row":$row,"column":1}]}
                ]
            """).jsonArray
        }
        val result = task(device) {
            when (number) {
                1 -> call("read_screen")
                2 -> {
                    val data = receipt("screen").getValue("data").jsonObject
                    assertEquals(2, data.getValue("lists").jsonArray.size)
                    call("scroll_to", """{"list":2,"position":37}""")
                }
                3 -> {
                    receipt("list_reached")
                    assertEquals(3, animationReads)
                    call("read_list", """{"list":2}""")
                }
                4 -> {
                    val items = receipt("list").getValue("data").jsonObject.getValue("items").jsonArray
                    assertEquals(37, items.single().jsonObject.getValue("row").jsonPrimitive.int)
                    finish()
                }
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, result.steps)
        val effect = device.actions.single()
        val action = effect.getValue("action").jsonObject
        assertEquals("scroll", action.string("name"))
        assertEquals(ListPlan(2, "right", position = 37),
            Json.decodeFromJsonElement(ListPlan.serializer(), action.getValue("list")))
        assertFalse(effect.containsKey("swipe"))
    }

    @Test fun explicitSwipeRequiresCurrentImageAndStaysBoundToOriginalDisplay(): Unit = runBlocking {
        for (background in listOf(false, true)) {
            val device = Device().apply { result = "SCROLLED" }
            val result = task(device, spec(ScreenMode.SHIZUKU, background = background)) {
                val path = """{"start":[500,760],"end":[500,260],"duration_ms":400}"""
                when (number) {
                    1 -> call("swipe", path)
                    2 -> { receipt("image_required", false); call("observe_image") }
                    3 -> {
                        receipt("image")
                        assertTrue(hasImage)
                        call("swipe", path)
                    }
                    4 -> { receipt("scrolled"); call("read_screen") }
                    5 -> finish()
                    else -> error("unexpected model request")
                }
            }
            assertEquals(background, device.surface)
            assertEquals(background, result.isolated)
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
            assertEquals(1, result.steps)
            val swipe = device.actions.single().getValue("swipe")
            assertEquals(SwipePlan(540, 1824, 540, 624, 400, ScrollDirection.DOWN),
                Json.decodeFromJsonElement(SwipePlan.serializer(), swipe))
        }
    }

    @Test fun singleDirectionalSwipeNeedsMovementReceiptAndNeverRepeats(): Unit = runBlocking {
        for (receipt in listOf("DISPATCHED", "SCROLLED")) {
            val device = Device().apply { result = receipt }
            val result = task(device, spec(goal = "向上滑动")) {
                assertEquals(1, number)
                call("swipe", """{"direction":"up"}""")
            }
            assertEquals(if (receipt == "SCROLLED") TaskStatus.SUCCEEDED else TaskStatus.STOP, result.status)
            assertEquals(1, device.actions.size)
            assertEquals(1, result.steps)
        }
    }

    @Test fun chatAndDirectEntryAgreeOnBackgroundAndLaunchResolvesNameOrPackage(): Unit = runBlocking {
        val chunks = listOf(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"type":"function","id":"c1","function":{"name":"run_automation","arguments":"{\"instruction\":\"打开地图\",\"background\":true}"}}]}}]}""",
            "data: [DONE]",
        ).iterator()
        val port = object : ChatPort {
            override fun line() = if (chunks.hasNext()) chunks.next() else null
            override fun delta(reasoning: String, content: String) = error("tools are not display content")
        }
        val end = kotlinx.serialization.json.Json.decodeFromString<StreamEnd>(checkNotNull(NativeAgent.readStream(port, """{"web":true,"shizuku":false}""", "{}")))
        val handoff = checkNotNull(com.ai.phoneagent.home.ChatProtocol.nextDevice(end.calls))
        assertEquals("打开地图", handoff.instruction)
        assertEquals(true, handoff.background)
        assertEquals(null, com.ai.phoneagent.home.ChatProtocol.answer("""[[AUTO_EXECUTE:{"instruction":"打开地图","background":"false"}]]""".trim()).handoff)
        for (direct in listOf(true, false)) {
            val device = Device()
            val run = spec(ScreenMode.SHIZUKU, goal = handoff.instruction,
                background = if (direct) null else handoff.background)
            val target = if (direct) "地图" else "example.maps"
            val result = task(device, run) {
                assertFalse(hasImage)
                if (direct && number == 1) {
                    assertEquals(listOf("select_display"), tools)
                    assertEquals(0, device.reads)
                    assertEquals(null, device.surface)
                    call("select_display", """{"background":true}""")
                } else {
                    assertEquals(true, device.surface)
                    assertFalse("select_display" in tools)
                    when (number - if (direct) 1 else 0) {
                        1 -> {
                            if (direct) {
                                request.assertCompactFeedback("display_bound", ok = true)
                            }
                            call("launch", """{"app":"$target"}""")
                        }
                        2 -> {
                            receipt("dispatched")
                            call("read_screen")
                        }
                        3 -> {
                            val data = receipt("screen").getValue("data").jsonObject
                            assertEquals("example.maps", data.string("package"))
                            finish()
                        }
                        else -> error("unexpected model request")
                    }
                }
            }
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
            assertTrue(result.isolated)
            assertEquals(listOf(target), device.resolved)
            assertEquals("launch", device.actions.single().getValue("action").jsonObject.string("name"))
            assertEquals(0, device.images)
        }
    }

    @Test fun routeWithAnAppDispatchesOnceBeforeSwitchingToolScopes(): Unit = runBlocking {
        val device = Device()
        val result = task(device, spec(ScreenMode.SHIZUKU, goal = "打开地图", background = null)) {
            when (number) {
                1 -> call("select_display", """{"background":true,"app":"地图"}""")
                2 -> {
                    assertTrue(device.surface == true)
                    assertFalse("select_display" in tools)
                    request.assertCompactFeedback("dispatched", ok = true)
                    call("read_screen")
                }
                3 -> {
                    assertEquals("example.maps", receipt("screen").getValue("data").jsonObject.string("package"))
                    finish()
                }
                else -> error("unexpected model request")
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertTrue(result.isolated)
        assertEquals(listOf("地图"), device.resolved)
        assertEquals("launch", device.actions.single().getValue("action").jsonObject.string("name"))
    }

    @Test fun unavailableBackgroundNeverFallsBackToForeground(): Unit = runBlocking {
        for (mode in listOf(ScreenMode.ACCESSIBILITY, ScreenMode.SHIZUKU)) {
            val device = Device().apply { ready = false }
            val result = task(device, spec(mode, background = null)) {
                assertEquals(1, number)
                assertEquals(listOf("select_display"), tools)
                call("select_display", """{"background":true}""")
            }
            assertEquals(TaskStatus.FAILED, result.status)
            assertEquals(if (mode == ScreenMode.ACCESSIBILITY) null else true, device.surface)
            assertEquals(0, device.reads)
            assertTrue(device.actions.isEmpty())
        }
    }

    @Test fun nativeCountdownNeverAnswersSensitiveOperations() {
        fun start(goal: String) = ExecutionPlan.resolve(goal) { DeviceCapabilities(true, true, false, false) }.start
        assertEquals(ExecutionPlan.Start.COUNTDOWN, start("打开设置"))
        assertEquals(ExecutionPlan.Start.MANUAL, start("打开应用并转账"))
    }
}
