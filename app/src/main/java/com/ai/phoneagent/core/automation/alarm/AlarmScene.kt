package com.ai.phoneagent.core.automation.alarm

import com.ai.phoneagent.core.automation.ScreenSnapshot
import java.text.Normalizer
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.put

/** Device-local evidence for the Rust clock procedure. No verdict or model input is built here. */
internal fun ScreenSnapshot.alarmCells() = buildJsonArray {
    for (cell in elements) {
        if (!cell.visible || cell.password) continue
        add(buildJsonObject {
            put("id", cell.id)
            put("text", Normalizer.normalize(cell.fullText, Normalizer.Form.NFKC))
            put("path", Json.encodeToJsonElement(cell.nodePath))
            cell.viewId?.let { put("resource", it.substringAfterLast('/')) }
            if (cell.clickable) put("clickable", true)
            if (cell.actionAnchor) put("anchor", true)
            if (cell.selected) put("selected", true)
            if (cell.checkable) {
                put("checkable", true)
                put("checked", cell.checked == true)
            }
        })
    }
}
