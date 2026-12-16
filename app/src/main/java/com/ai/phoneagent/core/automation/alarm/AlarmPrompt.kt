package com.ai.phoneagent.core.automation.alarm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull

/** Activity recreation must not detach a displayed date or time from its confirmation. */
internal class AlarmPrompt(val request: AlarmRequest) {
    val id: Long = sequence.incrementAndGet()
    private val reply = CompletableDeferred<LocalDateTime?>()
    private var dismissal: Deferred<Boolean>? = null
    var review by mutableStateOf(AlarmReview(request, request.initialTime?.toString().orEmpty()))
        private set

    fun edit(value: String): Boolean {
        if (reply.isCompleted) return false
        review = AlarmReview(request, value)
        return true
    }

    fun confirm(
        displayed: AlarmReview,
        input: String,
        now: LocalDateTime = LocalDateTime.now(),
        dismissed: Deferred<Boolean>? = null,
    ): Boolean {
        if (reply.isCompleted || displayed !== review || input != displayed.input) return false
        val occurrence = displayed.confirmedOccurrence(now)
        if (occurrence == null) {
            review = AlarmReview(request, input, now)
            return false
        }
        dismissal = dismissed
        return reply.complete(occurrence)
    }

    /** A disconnected home must not launch the clock later, after the user has moved on. */
    suspend fun awaitDismissal(): Boolean {
        val rendered = dismissal ?: return true
        return withTimeoutOrNull(20_000L) { rendered.await() } == true
    }

    fun dismiss() = reply.complete(null)
    suspend fun await(): LocalDateTime? = reply.await()

    private companion object {
        val sequence = AtomicLong()
    }
}
