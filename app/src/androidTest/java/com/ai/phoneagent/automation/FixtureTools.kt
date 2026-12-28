package com.ai.phoneagent.automation

import com.ai.phoneagent.core.automation.AutomationRequest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

private val serial = AtomicInteger()

/** Script only the provider. Go through the real tool registry, receipt and JNI adapters. */
internal fun AutomationRequest.fixtureTool(name: String, args: JsonObjectBuilder.() -> Unit = {}): JsonObject {
    check(tools.any { it.jsonObject.getValue("function").jsonObject.string("name") == name }) { "Missing tool $name" }
    return buildJsonObject {
        put("role", "assistant")
        put("tool_calls", buildJsonArray {
            add(buildJsonObject {
                put("id", "script_${serial.incrementAndGet()}")
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", name)
                    put("arguments", buildJsonObject(args).toString())
                })
            })
        })
    }
}

internal fun AutomationRequest.receipt(): JsonObject {
    val last = messages.last().jsonObject
    check(last.string("role") == "tool")
    return Json.parseToJsonElement(last.string("content")).jsonObject
}

/** Retired or schema-invalid calls leave compact feedback, with no orphan tool role. */
internal fun AutomationRequest.assertCompactFeedback(code: String, ok: Boolean) {
    val turns = messages.map { it.jsonObject }
    assertEquals(listOf("system", "user"), turns.map { it.string("role") })
    assertFalse(turns.any { "tool_calls" in it || "tool_call_id" in it })
    val context = Json.parseToJsonElement(turns.last().string("content")).jsonObject
    val feedback = context.getValue("previous_result").jsonObject
    assertEquals(code, feedback.string("code"))
    assertEquals(ok, feedback.getValue("ok").jsonPrimitive.boolean)
    assertTrue(feedback.string("message").isNotBlank())
    assertFalse("data" in feedback)
    assertEquals(
        tools.map { it.jsonObject.getValue("function").jsonObject.string("name") },
        context.getValue("available_tools").jsonArray.map { it.jsonPrimitive.content },
    )
}
