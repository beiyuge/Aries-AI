package com.ai.phoneagent.automation

import android.content.res.Resources
import android.os.SystemClock
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.model.ContentPart
import com.ai.phoneagent.data.model.ImageUrl
import com.ai.phoneagent.net.ChatRequestMessage
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

internal class TaskDeviceUnavailable : Exception()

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

/** The Rust reducer chooses each effect. The host performs I/O, owns time and serializes cancellation. */
internal class TaskRunner(
    private val strings: Resources,
    private val spec: RunSpec,
    private val device: TaskDevice,
    private val model: AutomationModel,
    private val controls: ReceiveChannel<ControlEvent>,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private var lastActivity = now()
    private var modelDeadline = 0L

    suspend fun run(initial: TaskSnapshot, publish: suspend (TaskSnapshot) -> Unit): TaskSnapshot {
        if (!device.prepare()) throw TaskDeviceUnavailable()
        val target = LAUNCH.find(spec.goal.trim())?.groupValues?.get(1)?.let(device::resolve).orEmpty()
        var task = initial
        RustSession(spec, target).use { session ->
            var event = signal("start")
            while (true) {
                val effect = session.next(event)
                val type = effect.string("type")
                val status = when (type) {
                    "done" -> TaskStatus.valueOf(effect.string("status"))
                    "paused" -> TaskStatus.PAUSED
                    "ask" -> when (effect.string("kind")) {
                        "INPUT" -> TaskStatus.WAITING_INPUT
                        "CONFIRM" -> TaskStatus.WAITING_CONFIRM
                        "TAKE_OVER" -> TaskStatus.TAKE_OVER
                        "VERIFY" -> TaskStatus.VERIFY
                        else -> error("Unknown prompt")
                    }
                    else -> TaskStatus.RUNNING
                }
                val label = progressLabel(type, event, effect)
                // User inputs, raw model output and UI trees must never enter progress logs.
                val line = if (session.steps == 0) label else strings.getString(R.string.automation_engine_log_line, session.steps, label)
                task = task.copy(
                    status = status, steps = session.steps, sequence = session.sequence,
                    promptId = if (type == "ask") session.sequence else 0,
                    message = effect["message"]?.jsonPrimitive?.content?.let(::displayText) ?: label,
                    log = (task.log + "\n" + line).trimStart().takeLast(8192),
                )
                if (status.isTerminal) return task
                publish(task)
                event = when (type) {
                    "paused" -> receive(task)
                    "ask" -> withTimeoutOrNull(USER_WAIT_MS) { receive(task) } ?: signal("timeout")
                    else -> {
                        val idle = spec.config.idleTimeoutMs
                        val remaining = if (idle <= 0) Long.MAX_VALUE else idle - (now() - lastActivity)
                        withTimeoutOrNull(remaining) { performOrControl(effect) } ?: signal("timeout")
                    }
                }
                if (event.string("type") in setOf("answer", "resume") &&
                    event["accepted"]?.jsonPrimitive?.boolean != false &&
                    !spec.config.isolated
                ) delay(400) // Allow Android to restore the target window after leaving the task page.
                if (event.string("type") in setOf("answer", "resume") ||
                    event["result"]?.jsonPrimitive?.content == "DISPATCHED"
                ) lastActivity = now()
                if (type != "request") modelDeadline = 0L
            }
        }
    }

    private fun progressLabel(type: String, event: JsonObject, effect: JsonObject): String {
        val label = when (type) {
            "observe" -> when (event["result"]?.jsonPrimitive?.content) {
                "STALE" -> R.string.automation_engine_log_stale
                "OUTCOME_UNKNOWN" -> R.string.automation_engine_log_unknown
                "TARGET_NOT_FOUND", "INVALID_ARGUMENT", "UNSUPPORTED", "FOCUS_REQUIRED" -> R.string.automation_engine_log_repair
                else -> if (effect.getValue("image").jsonPrimitive.boolean) R.string.automation_engine_log_image else R.string.automation_engine_log_read
            }
            "request" -> if (event.string("type") == "request_failed") R.string.automation_engine_log_retry else R.string.automation_engine_log_model
            "resolve" -> R.string.automation_engine_log_resolve
            "dispatch" -> R.string.automation_engine_log_dispatch
            "paused" -> R.string.automation_engine_log_paused
            "ask" -> R.string.automation_engine_log_ask
            "wait" -> R.string.automation_engine_log_wait
            "done" -> R.string.automation_engine_log_end
            else -> error("Unknown effect")
        }
        return strings.getString(label)
    }

    private suspend fun receive(task: TaskSnapshot): JsonObject {
        while (true) {
            val command = controls.receive()
            if (command.type == "cancel" || command.type == "pause") return command.asJson()
            if (task.status == TaskStatus.PAUSED && command.type == "resume") return command.asJson()
            if (task.promptId != 0L && task.promptId == command.token) return command.asJson()
        }
    }

    private suspend fun performOrControl(effect: JsonObject): JsonObject = coroutineScope {
        while (true) {
            val queued = controls.tryReceive().getOrNull() ?: break
            if (queued.type == "cancel" || queued.type == "pause") return@coroutineScope queued.asJson()
        }
        val work = async { perform(effect) }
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
        "observe" -> {
            val image = effect.getValue("image").jsonPrimitive.boolean
            device.observe(image)
        }
        "resolve" -> buildJsonObject {
            put("type", "resolved")
            put("package", device.resolve(effect.string("app")))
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
            dispatchEvent("DENIED")
        } catch (_: Exception) {
            // A transport exception can arrive after the device accepted the input.
            // The next effect must re-observe and verify, never retry the write.
            dispatchEvent("OUTCOME_UNKNOWN")
        }
        "request" -> request(effect)
        else -> error("Bad effect")
    }

    private suspend fun request(effect: JsonObject): JsonObject {
        if (modelDeadline == 0L) modelDeadline = now() + MODEL_DECISION_MS
        val data = effect.getValue("messages").jsonArray
        val image = if (effect.getValue("image").jsonPrimitive.boolean) checkNotNull(device.image()) else null
        val messages = data.mapIndexed { index, raw ->
            val message = raw.jsonObject
            val text = message.string("content")
            val content = if (image != null && index == data.lastIndex) {
                ChatContent.Multimodal(listOf(
                    ContentPart.ImageUrlPart(ImageUrl("data:${image.mimeType};base64,${image.base64Png}")),
                    ContentPart.TextPart(text),
                ))
            } else ChatContent.Text(text)
            ChatRequestMessage(message.string("role"), content)
        }
        return try {
            val response = withTimeoutOrNull(modelDeadline - now()) {
                delay(effect.getValue("delayMs").jsonPrimitive.long)
                model.request(messages)
            } ?: return signal("timeout")
            buildJsonObject { put("type", "reply"); put("text", response) }
        } catch (e: IOException) {
            val failure = e as? AutomationRequestFailure
            buildJsonObject {
                put("type", "request_failed")
                put("retryable", failure?.retryable == true)
                failure?.retryAfterMs?.let { put("retryAfterMs", it) }
            }
        }
    }

    private companion object {
        const val MODEL_DECISION_MS = 45_000L
        const val USER_WAIT_MS = 300_000L
        val LAUNCH = Regex("^(?:(?:请)?(?:帮我)?(?:打开|启动|进入)|(?:open|launch|start)\\s+)\\s*([^\\s，。；,;]+)", RegexOption.IGNORE_CASE)
        val PRIVATE = Regex("(?i)(?:bearer\\s+|sk-|data:image/)[^\\s]+|\\b[0-9]{6,}\\b")
        fun displayText(value: String) = PRIVATE.replace(value.take(1024), "••••")
    }
}
