package com.ai.phoneagent.automation

import com.ai.phoneagent.core.automation.AutomationRequest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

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
