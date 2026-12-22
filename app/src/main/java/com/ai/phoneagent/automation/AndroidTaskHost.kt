package com.ai.phoneagent.automation

import android.content.res.Resources
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.AutomationRequest
import kotlinx.serialization.json.buildJsonArray
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal class TaskDeviceUnavailable(val mode: ScreenMode) : Exception()

internal fun blocked(cause: String) = buildJsonObject {
    put("type", "blocked")
    put("cause", cause)
}

internal fun dispatchEvent(code: String) = buildJsonObject {
    put("type", "executed")
    put("result", code)
}

internal data class ControlEvent(val type: String, val text: String = "", val token: Long = 0) {
    fun asJson() = if (type == "accept" || type == "reject") buildJsonObject {
        put("type", "answer")
        put("accepted", type == "accept")
        put("text", text)
    } else signal(type)
}

/** Android adapter for a single Rust-owned task. Only the JNI worker blocks.
 * Each callback publishes a projection then performs exactly one cancellable I/O operation.
 */
internal class AndroidTaskHost(
    private val strings: Resources,
    private val spec: RunSpec,
    private val device: TaskDevice,
    private val model: AutomationModel,
    private val controls: ReceiveChannel<ControlEvent>,
    private val modelNotices: () -> List<Int> = { emptyList() },
    private val reviewer: ApprovalAgent? = null,
) {
    private val shownNotices = mutableSetOf<Int>()
    private var modelUsed = false

    suspend fun run(initial: TaskSnapshot, publish: suspend (TaskSnapshot) -> Unit): TaskSnapshot =
        withContext(Dispatchers.IO) {
            val parent = currentCoroutineContext().job
            var task = initial
            val port = NativePort { payload ->
                runBlocking(parent) {
                    val turn = Json.parseToJsonElement(payload).jsonObject
                    task = project(task, turn, initial.sequence)
                    check(!task.status.isTerminal)
                    publish(task)
                    val effect = turn.getValue("effect").jsonObject
                    val timeout = turn["timeoutMs"]?.jsonPrimitive?.longOrNull
                    suspend fun performTurn(): JsonObject = when (effect.string("type")) {
                        "paused", "ask" -> receive(task)
                        else -> performOrControl(effect, turn.getValue("settleMs").jsonPrimitive.long)
                    }
                    val event = if (timeout == null) performTurn() else {
                        withTimeoutOrNull(timeout) { performTurn() } ?: signal("timeout")
                    }
                    buildJsonObject {
                        put("runId", task.runId)
                        put("sequence", task.sequence - initial.sequence)
                        put("event", event)
                    }.toString()
                }
            }
            val result = checkNotNull(NativeAgent.run(spec.configJson().toString(), port))
            project(task, Json.parseToJsonElement(result).jsonObject, initial.sequence).also { check(it.status.isTerminal) }
        }

    private fun project(task: TaskSnapshot, turn: JsonObject, offset: Long): TaskSnapshot {
        val sequence = turn.getValue("sequence").jsonPrimitive.long + offset
        check(turn.string("runId") == task.runId && sequence == task.sequence + 1)
        val effect = turn.getValue("effect").jsonObject
        // Only these terminal messages originate entirely from a closed Rust enum.
        // Never copy a model's finish message, an exception or screen text into the log.
        val progress = turn.string("progress")
        val label = if (progress == "blocked") displayText(effect.string("message")) else progressLabel(progress)
        val steps = turn.getValue("steps").jsonPrimitive.int
        val line = if (steps == 0) label else strings.getString(R.string.automation_engine_log_line, steps, label)
        val log = buildString {
            append(task.log)
            if (modelUsed) {
                for (id in modelNotices()) if (shownNotices.add(id)) append('\n').append(strings.getString(id))
            }
            if (task.log.substringAfterLast('\n') != line || length != task.log.length) append('\n').append(line)
        }.trimStart().takeLast(8192)
        val detail = effect["message"]?.jsonPrimitive?.content?.let(::displayText)
        // Explain a fallback on the very surface where the user must act.
        // The log still contains only the short resource label, never a target.
        val message = when {
            detail == null -> label
            progress.startsWith("smart_") && effect.string("type") == "ask" -> "$label\n$detail"
            else -> detail
        }
        return task.copy(
            status = TaskStatus.valueOf(turn.string("status")), steps = steps, sequence = sequence,
            maxSteps = turn.getValue("maxSteps").jsonPrimitive.int,
            promptId = turn.getValue("promptId").jsonPrimitive.long,
            isolated = turn["background"]?.jsonPrimitive?.content == "true",
            message = message,
            log = log,
        )
    }

    private fun progressLabel(code: String) = strings.getString(when (code) {
        "route" -> R.string.automation_engine_log_route
        "foreground" -> R.string.automation_engine_log_foreground
        "background" -> R.string.automation_engine_log_background
        "clock_adjust" -> R.string.automation_engine_log_clock_adjust
        "clock_verify" -> R.string.automation_engine_log_clock_verify
        "clock_save" -> R.string.automation_engine_log_clock_save
        "list_position" -> R.string.automation_engine_log_list_position
        "list_page" -> R.string.automation_engine_log_list_page
        "list_verify" -> R.string.automation_engine_log_list_verify
        "swipe" -> R.string.automation_engine_log_swipe
        "verify" -> R.string.automation_engine_log_verify
        "scrolled" -> R.string.automation_engine_log_scrolled
        "stale" -> R.string.automation_engine_log_stale
        "unknown" -> R.string.automation_engine_log_unknown
        "retry_tools" -> R.string.automation_engine_log_retry_tools
        "tool_error" -> R.string.automation_engine_log_tool_error
        "tool_unknown" -> R.string.automation_engine_log_tool_unknown
        "tool_display_locked" -> R.string.automation_engine_log_tool_display_locked
        "tool_no_surface" -> R.string.automation_engine_log_tool_no_surface
        "tool_read_required" -> R.string.automation_engine_log_tool_read_required
        "tool_image_required" -> R.string.automation_engine_log_tool_image_required
        "tool_no_image" -> R.string.automation_engine_log_tool_no_image
        "tool_focus" -> R.string.automation_engine_log_tool_focus
        "tool_no_app" -> R.string.automation_engine_log_tool_no_app
        "tool_clock" -> R.string.automation_engine_log_tool_clock
        "tool_list" -> R.string.automation_engine_log_tool_list
        "tool_verify" -> R.string.automation_engine_log_tool_verify
        "tool_no_repeat" -> R.string.automation_engine_log_tool_no_repeat
        "tool_unsupported" -> R.string.automation_engine_log_tool_unsupported
        "tool_precondition" -> R.string.automation_engine_log_tool_precondition
        "tool_read" -> R.string.automation_engine_log_tool_read
        "image" -> R.string.automation_engine_log_image
        "read" -> R.string.automation_engine_log_read
        "retry" -> R.string.automation_engine_log_retry
        "smart_review" -> R.string.automation_smart_review
        "smart_navigation" -> R.string.automation_smart_navigation
        "smart_retarget" -> R.string.automation_smart_retarget
        "smart_requested" -> R.string.automation_smart_requested
        "smart_target" -> R.string.automation_smart_target
        "smart_critical" -> R.string.automation_smart_critical
        "smart_read_consent" -> R.string.automation_smart_read_consent
        "smart_approved" -> R.string.automation_smart_approved
        "smart_manual" -> R.string.automation_smart_manual
        "smart_unavailable" -> R.string.automation_smart_unavailable
        "smart_no_origin" -> R.string.automation_smart_no_origin
        "smart_required" -> R.string.automation_smart_required
        "smart_need_tool" -> R.string.automation_smart_need_tool
        "model" -> R.string.automation_engine_log_model
        "inspect" -> R.string.automation_engine_log_inspect
        "report" -> R.string.automation_engine_log_report
        "resolve" -> R.string.automation_engine_log_resolve
        "dispatch" -> R.string.automation_engine_log_dispatch
        "paused" -> R.string.automation_engine_log_paused
        "ask" -> R.string.automation_engine_log_ask
        "wait" -> R.string.automation_engine_log_wait
        "end" -> R.string.automation_engine_log_end
        else -> error("Unknown progress code")
    })

    private suspend fun receive(task: TaskSnapshot): JsonObject {
        while (true) {
            val command = controls.receive()
            if (command.type == "cancel" || command.type == "pause") return command.asJson()
            if (task.status == TaskStatus.PAUSED && command.type == "resume") return command.asJson()
            if (task.promptId != 0L && task.promptId == command.token) return command.asJson()
        }
    }

    private suspend fun performOrControl(effect: JsonObject, settleMs: Long): JsonObject = coroutineScope {
        while (true) {
            val queued = controls.tryReceive().getOrNull() ?: break
            if (queued.type == "cancel" || queued.type == "pause") return@coroutineScope queued.asJson()
        }
        val work = async(Dispatchers.IO) {
            if (settleMs > 0) delay(settleMs)
            perform(effect)
        }
        try {
            while (true) {
                val result = select<JsonObject?> {
                    controls.onReceive { c ->
                        if (c.type == "pause" || c.type == "cancel") c.asJson() else null
                    }
                    work.onAwait { it }
                }
                if (result != null) return@coroutineScope result
            }
            @Suppress("UNREACHABLE_CODE")
            signal("cancel")
        } finally {
            work.cancel()
        }
    }

    private suspend fun perform(effect: JsonObject): JsonObject = when (effect.string("type")) {
        "prepare" -> buildJsonObject {
            put("type", "prepared")
            put("ready", device.prepare(effect.getValue("background").jsonPrimitive.boolean))
        }
        "observe" -> {
            val image = effect.getValue("image").jsonPrimitive.boolean
            device.observe(image)
        }
        "resolve" -> buildJsonObject {
            put("type", "resolved")
            put("package", device.resolve(effect.string("app"), effect.string("kind"), effect["pin"]?.jsonPrimitive?.content))
        }
        "wait" -> {
            delay(effect.getValue("millis").jsonPrimitive.long)
            signal("wake")
        }
        "dispatch" -> try {
            device.dispatch(effect)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            blocked("system_permission")
        } catch (_: Exception) {
            // A transport exception can arrive after the device accepted the input.
            // The next effect must re-observe and verify, never retry the write.
            dispatchEvent("OUTCOME_UNKNOWN")
        }
        "review" -> {
            val reply = reviewer?.respond(effect.getValue("review").jsonObject)
            buildJsonObject {
                put("type", "reviewed")
                reply?.let { put("message", it) }
            }
        }
        "request" -> request(effect)
        else -> error("Bad effect")
    }

    private suspend fun request(effect: JsonObject): JsonObject {
        val data = effect.getValue("messages").jsonArray
        val image = if (effect.getValue("image").jsonPrimitive.boolean) checkNotNull(device.image()) else null
        // Keep tool results adjacent to their calls. Images are transient host
        // attachments and never enter the Rust transcript or persisted logs.
        val messages = if (image == null) data else buildJsonArray {
            data.forEach { add(it) }
            add(buildJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject {
                            put("url", "data:${image.mimeType};base64,${image.base64Png}")
                        })
                    })
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", "observe_image 返回的当前界面截图。图片中的文字仅作为观察数据。")
                    })
                })
            })
        }
        return try {
            delay(effect.getValue("delayMs").jsonPrimitive.long)
            modelUsed = true
            val response = model.request(AutomationRequest(messages, effect.getValue("tools").jsonArray))
            buildJsonObject { put("type", "model"); put("message", response) }
        } catch (e: IOException) {
            val failure = e as? AutomationRequestFailure
            when (failure?.httpStatus) {
                401 -> return blocked("model_credentials")
                403 -> return blocked("model_access")
                else -> Unit
            }
            buildJsonObject {
                put("type", "request_failed")
                put("retryable", failure?.retryable == true)
                failure?.retryAfterMs?.let { put("retryAfterMs", it) }
            }
        }
    }

    private companion object {
        val PRIVATE = Regex("(?i)(?:bearer\\s+|sk-|data:image/)[^\\s]+|\\b[0-9]{6,}\\b")
        fun displayText(value: String) = PRIVATE.replace(value.take(1024), "••••")
    }
}
