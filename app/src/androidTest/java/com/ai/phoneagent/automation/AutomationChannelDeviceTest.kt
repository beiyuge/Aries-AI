package com.ai.phoneagent.automation

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Opt-in on an isolated AVD. The scripted model only targets the test APK's own button. */
@RunWith(AndroidJUnit4::class)
class AutomationChannelDeviceTest {
    private enum class Change { CLOCK_ONLY, SMART_SEQUENCE, SMART_ASK_ONCE, TARGET_BEFORE_ANSWER, TARGET_BEFORE_DISPATCH }

    @Test fun accessibility() = exercise(ScreenMode.ACCESSIBILITY)
    @Test fun smartTapsChangingButtonsWithoutUserConfirmation() =
        exercise(ScreenMode.ACCESSIBILITY, Change.SMART_SEQUENCE)
    @Test fun smartOneConfirmationSurvivesTicker() =
        exercise(ScreenMode.ACCESSIBILITY, Change.SMART_ASK_ONCE)
    @Test fun shizuku() = exercise(ScreenMode.SHIZUKU)
    @Test fun virtual() = exercise(ScreenMode.VIRTUAL)
    @Test fun changedButtonInvalidatesApproval() = exercise(ScreenMode.ACCESSIBILITY, Change.TARGET_BEFORE_ANSWER)
    @Test fun changedButtonBlocksDispatch() = exercise(ScreenMode.ACCESSIBILITY, Change.TARGET_BEFORE_DISPATCH)

    @Test fun foregroundFeed() = inspectFeed(ScreenMode.ACCESSIBILITY)
    @Test fun virtualFeed() = inspectFeed(ScreenMode.VIRTUAL)

    /** Real windows, accessibility events, package binding, Rust and JNI. No account or network. */
    private fun inspectFeed(mode: ScreenMode): Unit = runBlocking {
        val selection = InstrumentationRegistry.getArguments().getString("previewChannels")
        assumeTrue(selection == "all" || selection == mode.name)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.packageName
        val services = GlobalContext.get()
        val virtual = mode == ScreenMode.VIRTUAL
        val service = withTimeout(60_000) {
            while (PhoneAgentAccessibilityService.instance == null ||
                (virtual && !ShizukuBridge.isShizukuAvailable())) delay(200)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }
        val spec = RunSpec("feed-" + mode.name, "打开$fixture，看看首页有哪些吃的",
            AgentConfiguration(screenMode = mode), AutomationLevel.BALANCED, "", "", "script",
            false, background = virtual, inspectApp = fixture)
        val labels = listOf("首页", "美食", "城南面包店", "白云小馆")
        var calls = 0
        val model = AutomationModel { request ->
            val names = request.tools.map { it.jsonObject.getValue("function").jsonObject.string("name") }
            assertTrue(names.all { it in setOf("read_screen", "read_list", "find_element", "observe_image",
                "report_visible", "finish", "wait") })
            if (calls++ == 0) return@AutomationModel request.fixtureTool("read_screen")
            val visible = if ("read_screen" in names) {
                val data = request.receipt().getValue("data").jsonObject
                assertEquals(fixture, data.string("package"))
                val elements = data.getValue("elements").jsonArray
                assertTrue(elements.any { it.jsonObject.string("label") == "下单" })
                // Deliberately simulate an indecisive model on the virtual display.
                if (virtual) {
                    check(calls <= 3)
                    return@AutomationModel request.fixtureTool("read_screen")
                }
                elements
            } else {
                assertTrue(virtual)
                assertEquals(listOf("report_visible", "finish"), names)
                val latest = request.messages[1].jsonObject.string("content")
                Json.parseToJsonElement(latest).jsonObject.getValue("visible_elements").jsonArray
            }
            request.fixtureTool("report_visible") {
                put("ids", buildJsonArray {
                    for (label in labels) {
                        add(visible.single { it.jsonObject.string("label") == label }.jsonObject.getValue("id"))
                    }
                })
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            AndroidTaskDevice(context, service, spec, services.get(), services.get(), services.get(),
                SystemClock.elapsedRealtime()) { false }.use { device ->
                var display = 0
                var launches = 0
                var mainWindow: Int? = null
                var headline: String? = null
                val content = mutableSetOf<String>()
                val windows = mutableSetOf<String>()
                suspend fun awaitLabel(text: String, previous: String? = null): AccessibilityNodeInfo = withTimeout(60_000) {
                    fun find() = service.targetRoot(display)?.takeIf { it.packageName?.toString() == fixture }
                        ?.findAccessibilityNodeInfosByText(text)?.singleOrNull { it.packageName?.toString() == fixture }
                    var node = find()
                    while (node == null || node.text.toString() == previous) {
                        delay(100)
                        node = find()
                    }
                    node
                }
                val feed = object : TaskDevice by device {
                    override suspend fun dispatch(effect: JsonObject): JsonObject {
                        val action = effect.getValue("action").jsonObject
                        assertEquals("launch", action.string("name"))
                        assertEquals(fixture, action.getValue("fields").jsonObject.string("package"))
                        assertEquals(1, ++launches)
                        if (virtual) {
                            display = checkNotNull(VirtualDisplayController.getDisplayId())
                            assertTrue(display > 0)
                            mainWindow = checkNotNull(service.targetRoot(0)).windowId
                            return device.dispatch(effect)
                        }
                        // The virtual test alias requires DUMP. Start the signature-protected
                        // fixture explicitly on the primary display instead.
                        val intent = Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        scenario.onActivity { it.startActivity(intent) }
                        return dispatchEvent("DISPATCHED")
                    }

                    override suspend fun observe(image: Boolean): JsonObject {
                        check(!image) { "A readable feed must not request video frames" }
                        if (headline == null) {
                            assertTrue(awaitLabel("Start clock").performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                            awaitLabel("城南面包店")
                            android.util.Log.i("AriesFeedTest", "Dynamic fixture ready on $mode")
                        }
                        headline = awaitLabel("今日推荐", headline).text.toString()
                        return device.observe(false).also { event ->
                            val o = event.getValue("observation").jsonObject
                            assertEquals(fixture, o.string("package"))
                            windows.add(o.string("windowKey"))
                            content.add(o.string("contentKey"))
                        }
                    }
                }
                val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis(), isolated = virtual)
                val result = withTimeout(180_000) {
                    AndroidTaskHost(context.resources, spec, feed, model, Channel(4)).run(initial) { frame ->
                        assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                    }
                }
                assertEquals(result.message, TaskStatus.OBSERVED, result.status)
                assertEquals("$fixture 的本次画面可见\n· " + labels.joinToString("\n· "), result.message)
                assertTrue(!result.log.contains("面包店") && !result.log.contains("白云小馆"))
                assertEquals(1, result.steps)
                assertEquals(1, launches)
                assertEquals(if (virtual) 4 else 2, calls)
                assertTrue(content.size >= 2)
                assertTrue(windows.single().isNotEmpty())
                assertEquals("下单", awaitLabel("下单").text.toString())
                if (virtual) assertEquals(mainWindow, service.targetRoot(0)?.windowId)
                android.util.Log.i("AriesFeedTest", "$mode checked ${content.size} revisions, 1 window, 1 launch, no inputs")
            }
        }
        if (virtual) assertEquals(null, VirtualDisplayController.getDisplayId())
    }

    @Test fun unpaidOrderOnlyAsksAtPayment() = exerciseBoundary(chooser = false)
    @Test fun systemChooserClicksTheSelectedApplication() = exerciseBoundary(chooser = true)

    // The implicit intent is limited to two aliases in the fixture APK. The
    // resolver is Android's real window. No app outside this test can be picked.
    private fun exerciseBoundary(chooser: Boolean): Unit = runBlocking {
        val selection = InstrumentationRegistry.getArguments().getString("previewChannels")
        assumeTrue(selection == "all" || selection == ScreenMode.ACCESSIBILITY.name)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.packageName
        val services = GlobalContext.get()
        val service = withTimeout(60_000) {
            while (PhoneAgentAccessibilityService.instance == null) delay(200)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }
        val goal = if (chooser) "选择 Fixture Reader 打开文件" else "提交未付款订单，到付款前停下"
        val spec = RunSpec("boundary", goal, AgentConfiguration(), AutomationLevel.SMART, "", "", "script",
            false, background = false, userRequest = goal)
        val labels = listOf("加入购物车", "去结算", "提交订单", "立即支付")
        val controls = Channel<ControlEvent>(4)
        var prompts = 0
        var taps = 0
        var calls = 0
        val model = AutomationModel { request ->
            check(++calls <= 12)
            if (calls == 1 || request.receipt().string("code") == "dispatched") {
                return@AutomationModel request.fixtureTool("read_screen")
            }
            val data = request.receipt().getValue("data").jsonObject
            val elements = data.getValue("elements").jsonArray.map { it.jsonObject }
            if (chooser && data.string("package") == fixture) {
                assertTrue(elements.any { it.string("label") == "com.ai.phoneagent.automation.ChooserReader" })
                return@AutomationModel request.fixtureTool("finish") { put("message", "已打开测试页") }
            }
            val expected = if (chooser) "Fixture Reader" else labels[taps]
            if (!chooser) assertEquals(fixture, data.string("package"))
            val target = elements.singleOrNull {
                expected in it.string("label").lines() &&
                    it["actions"]?.jsonArray?.any { action -> action.toString() == "\"tap\"" } == true
            } ?: error("Missing clickable fixture target $expected in $elements")
            taps++
            request.fixtureTool("tap") {
                put("id", target.getValue("id"))
                put("intent", if (expected == "提交订单") "commit" else "navigate")
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val intent = if (chooser) {
                    val view = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("ariestest://fixture")).setPackage(fixture)
                    Intent.createChooser(view, "打开方式")
                } else {
                    Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                        .putExtra("unpaidOrder", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                activity.startActivity(intent)
            }
            val expected = if (chooser) "Fixture Reader" else labels.first()
            withTimeout(60_000) {
                while (service.targetRoot(0)?.findAccessibilityNodeInfosByText(expected).isNullOrEmpty()) delay(200)
            }
            delay(700)
            AndroidTaskDevice(context, service, spec, services.get(), services.get(), services.get(),
                SystemClock.elapsedRealtime()) { false }.use { device ->
                val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis(), level = spec.level.name)
                val result = withTimeout(120_000) {
                    AndroidTaskHost(context.resources, spec, device, model, controls,
                        reviewer = ApprovalAgent { error("Unexpected remote approval") }).run(initial) { frame ->
                        if (!chooser && frame.status == TaskStatus.WAITING_CONFIRM) {
                            assertTrue(frame.message.contains("立即支付"))
                            assertEquals(3, frame.steps)
                            prompts++
                            controls.send(ControlEvent("reject", token = frame.promptId))
                        } else assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                    }
                }
                assertEquals(result.message, if (chooser) TaskStatus.MODEL_REPORTED_COMPLETE else TaskStatus.CANCELLED, result.status)
                assertEquals(if (chooser) 1 else 4, taps)
                assertEquals(if (chooser) 1 else 3, result.steps)
                assertEquals(if (chooser) 0 else 1, prompts)
                if (!chooser) assertTrue(!service.targetRoot(0)?.findAccessibilityNodeInfosByText("立即支付").isNullOrEmpty())
            }
        }
    }

    private fun exercise(mode: ScreenMode, change: Change = Change.CLOCK_ONLY): Unit = runBlocking {
        val selection = InstrumentationRegistry.getArguments().getString("previewChannels")
        assumeTrue(selection == "all" || selection == mode.name)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.packageName
        val services = GlobalContext.get()
        val service = withTimeout(60_000) {
            while (PhoneAgentAccessibilityService.instance == null ||
                (mode != ScreenMode.ACCESSIBILITY && !ShizukuBridge.isShizukuAvailable())
            ) delay(200)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }
        val virtual = mode == ScreenMode.VIRTUAL
        val askOnce = change == Change.SMART_ASK_ONCE
        val smart = askOnce || change == Change.SMART_SEQUENCE
        val goal = when {
            askOnce -> "先问我，再点击 Fixture button"
            smart -> "在测试应用中依次点击 Fixture button、Received 1 和 Received 2"
            virtual -> "open $fixture"
            else -> "Run fixture"
        }
        val spec = RunSpec(
            "channel-" + mode.name, goal, AgentConfiguration(screenMode = mode),
            if (smart) AutomationLevel.SMART else AutomationLevel.BALANCED, "", "", "script", false,
            userRequest = goal.takeIf { smart },
        )
        val controls = Channel<ControlEvent>(4)
        var confirmed = 0
        val labels = if (smart && !askOnce) listOf("Fixture button", "Received 1", "Received 2") else listOf("Fixture button")
        val expectedLabel = when (change) {
            Change.CLOCK_ONLY, Change.SMART_SEQUENCE, Change.SMART_ASK_ONCE -> "Received ${labels.size}"
            else -> "Changed target"
        }
        val reviewer = if (!smart) null else ApprovalAgent { error("Unexpected per-tap review") }
        var refreshed = 0
        var sawOutcome = false
        var calls = 0
        var routed = false
        var bound = false
        val model = AutomationModel { request ->
            if (!routed) {
                routed = true
                check(request.tools.size == 1)
                return@AutomationModel request.fixtureTool("select_display") {
                    put("background", virtual)
                    if (virtual) put("app", fixture)
                }
            }
            if (!bound) {
                // select_display is retired once the display is fixed. Virtual mode
                // also dispatches a launch before the first screen-model request.
                request.assertCompactFeedback(if (virtual) "dispatched" else "display_bound", ok = true)
                check(request.tools.none { it.jsonObject.getValue("function").jsonObject.string("name") == "select_display" })
                bound = true
                return@AutomationModel request.fixtureTool("read_screen")
            }
            val receipt = request.receipt()
            if (receipt.string("code") != "screen") return@AutomationModel request.fixtureTool("read_screen")
            val data = receipt.getValue("data").jsonObject
            assertEquals(fixture, data.string("package"))
            // The Android tree carries each visible label once, in its element.
            // A substring match on a page dump could mistake "Received 10" for "Received 1".
            val elements = data.getValue("elements").jsonArray.map { it.jsonObject }
            fun JsonObject.label() = string("label").removePrefix("+ ")
            if (elements.any { it.label() == expectedLabel }) {
                assertEquals(labels.size, calls)
                assertEquals(1, elements.count { it.label() == expectedLabel })
                sawOutcome = true
                request.fixtureTool("finish") { put("message", "done") }
            } else {
                check(calls < labels.size) { "The original tap must never be requested twice" }
                val expected = labels[calls++]
                val item = elements.single { it.label() == expected }
                request.fixtureTool("tap") {
                    put("id", item.getValue("id"))
                    if (smart) put("intent", "inspect")
                }
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val device = AndroidTaskDevice(context, service, spec, services.get(), services.get(), services.get(),
                SystemClock.elapsedRealtime()) { false }
            device.use {
                var display = 0
                var ready = false
                var mainWindow: Int? = null

                // Only operate the test APK's setup controls, on the same display as the task.
                fun findNode(text: String) = service.targetRoot(display)
                    ?.takeIf { it.packageName?.toString() == fixture }
                    ?.findAccessibilityNodeInfosByText(text)
                    ?.singleOrNull { it.packageName?.toString() == fixture }

                suspend fun awaitNode(text: String, changedFrom: String? = null): AccessibilityNodeInfo = withTimeout(60_000) {
                    var node = findNode(text)
                    while (node == null || node.text.toString() == changedFrom) {
                        delay(150)
                        node = findNode(text)
                    }
                    node
                }

                suspend fun pressControl(label: String) {
                    val node = awaitNode(label)
                    assertEquals(label, node.text.toString())
                    assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }

                suspend fun replaceTarget() {
                    pressControl("Replace target")
                    awaitNode("Changed target")
                }

                val fixtureDevice = object : TaskDevice by device {
                    override suspend fun prepare(background: Boolean): Boolean {
                        assertEquals(virtual, background)
                        if (!device.prepare(background)) return false
                        if (virtual) {
                            display = checkNotNull(VirtualDisplayController.getDisplayId())
                            assertTrue(display > 0)
                            mainWindow = checkNotNull(service.targetRoot(0)).windowId
                            // Let the Rust launch shortcut and the production display driver open the fixture.
                            assertEquals(fixture, device.resolve(fixture, "package", null))
                            return true
                        }
                        val intent = Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                            .putExtra("rollingRecommendation", smart)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        scenario.onActivity { activity -> activity.startActivity(intent) }
                        return true
                    }

                    override suspend fun observe(image: Boolean): JsonObject {
                        if (!ready) {
                            pressControl("Start clock")
                            awaitNode("Replace target")
                            delay(700)
                            ready = true
                        }
                        return device.observe(image)
                    }

                    override suspend fun dispatch(effect: JsonObject): JsonObject = when (change) {
                        Change.CLOCK_ONLY -> device.dispatch(effect)
                        Change.SMART_SEQUENCE, Change.SMART_ASK_ONCE -> {
                            assertTrue(effect.string("tapKey").isNotBlank())
                            // Force a real unrelated update between planning and the
                            // production driver's final validation of the tap target.
                            val before = awaitNode("今日推荐").text.toString()
                            awaitNode("今日推荐", changedFrom = before)
                            refreshed++
                            device.dispatch(effect)
                        }
                        Change.TARGET_BEFORE_ANSWER -> throw AssertionError("Old approval reached a different target")
                        Change.TARGET_BEFORE_DISPATCH -> {
                            // The reducer has approved a still-current button. Race the host's final check.
                            replaceTarget()
                            device.dispatch(effect).also { assertEquals("STALE", it.string("result")) }
                        }
                    }
                }
                val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis(), isolated = virtual)
                val overlay = services.get<AutomationOverlay>()
                val confirmedByWindow = kotlinx.coroutines.CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    overlay.attach(service, initial) { run, seq, event ->
                        val sent = run == spec.runId && seq == event.token && event.type == "accept" &&
                            controls.trySend(event).isSuccess
                        if (sent) confirmedByWindow.complete(Unit)
                        sent
                    }
                }
                val result = try {
                    withTimeout(180_000) {
                        AndroidTaskHost(context.resources, spec, fixtureDevice, model, controls, reviewer = reviewer).run(initial) { frame ->
                            withContext(Dispatchers.Main) { overlay.render(frame, "test") }
                            if (frame.status == TaskStatus.WAITING_CONFIRM) {
                                assertTrue(frame.message, !smart || askOnce)
                                assertTrue(frame.message.contains("Fixture button"))
                                assertEquals("Repeated approval for one tap", 1, ++confirmed)
                                // Wait for a real tree change, not an assumed timer delay on a slow AVD.
                                val ticker = if (smart) "今日推荐" else ":"
                                val before = awaitNode(ticker).text.toString()
                                if (!smart) assertTrue(Regex("""\d{2}:\d{2}:\d{2}""").matches(before))
                                awaitNode(ticker, changedFrom = before)
                                if (change == Change.TARGET_BEFORE_ANSWER) replaceTarget()
                                // Send a real gesture to the window, keeping the fixture in the foreground.
                                val (x, y) = withContext(Dispatchers.Main) {
                                    val panel = checkNotNull(overlay.view)
                                    val button = panel.findViewById<View>(R.id.automation_panel_positive)
                                    withTimeout(8_000) {
                                        while (!button.isShown || !button.isLaidOut || button.isLayoutRequested) delay(50)
                                    }
                                    if (askOnce) {
                                        assertTrue(frame.message.startsWith(context.getString(R.string.automation_smart_requested)))
                                        panel.captureTestPanel("smart-ask")
                                    }
                                    if (virtual) {
                                        val preview = checkNotNull(overlay.view).findViewById<android.view.TextureView>(R.id.automation_isolated_screen)
                                        withTimeout(10_000) { while (!preview.isAvailable) delay(100) }
                                        assertTrue(preview.isShown)
                                    }
                                    val location = IntArray(2)
                                    button.getLocationOnScreen(location)
                                    (location[0] + button.width / 2f) to (location[1] + button.height / 2f)
                                }
                                assertTrue(service.clickAwait(x, y))
                                withTimeout(10_000) { confirmedByWindow.await() }
                            } else {
                                assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                            }
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { overlay.finish(spec.runId, "test") }
                }
                assertEquals(result.message, TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
                assertTrue("Did not observe $expectedLabel", sawOutcome)
                assertEquals(if (smart && !askOnce) 0 else 1, confirmed)
                assertEquals(if (smart) labels.size else 0, refreshed)
                val expectedSteps = when {
                    smart -> labels.size
                    change != Change.CLOCK_ONLY -> 0
                    virtual -> 2 // Launch plus one tap.
                    else -> 1
                }
                assertEquals(expectedSteps, result.steps)
                if (virtual) assertEquals(mainWindow, service.targetRoot(0)?.windowId)
            }
        }
        if (virtual) assertEquals(null, VirtualDisplayController.getDisplayId())
    }
}
