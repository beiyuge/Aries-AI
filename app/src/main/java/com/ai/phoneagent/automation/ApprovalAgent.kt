package com.ai.phoneagent.automation

import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.data.preferences.ChatProfile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Live only. Never reconstruct user authority from a stored card or Intent. */
internal class ReviewOrigin(val user: String, val profile: ChatProfile)

/** A single isolated exchange per decision. No screen attachments, planner
 * continuations, shared transcript or action executor are available here. */
internal class ApprovalAgent(private val transport: AutomationModel) {
    suspend fun respond(review: JsonObject): JsonObject? = try {
        val request = AutomationRequest(review.getValue("messages").jsonArray, review.getValue("tools").jsonArray)
        try {
            transport.request(request)
        } catch (failure: AutomationRequestFailure) {
            // Retry the same isolated query once within its existing deadline.
            // Only the transport can signal a transient failure. A decision,
            // malformed reply or post-send timeout never gets a second vote.
            val wait = failure.retryAfterMs ?: 500L
            if (!failure.retryable || wait !in 0L..2_000L) throw failure
            delay(wait)
            currentCoroutineContext().ensureActive()
            transport.request(request)
        }
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    suspend fun approvesStart(user: String, instruction: String, background: Boolean, inspectApp: String?): Boolean {
        val proposal = buildJsonObject {
            put("userRequest", user)
            put("instruction", instruction)
            put("background", background)
            inspectApp?.let { put("inspectApp", it) }
        }
        val raw = NativeAgent.reviewProposal(proposal.toString()) ?: return false
        val review = Json.parseToJsonElement(raw).jsonObject
        val message = withTimeoutOrNull(30_000) { respond(review) } ?: return false
        return NativeAgent.reviewApproved(review.string("id"), message.toString())
    }
}
