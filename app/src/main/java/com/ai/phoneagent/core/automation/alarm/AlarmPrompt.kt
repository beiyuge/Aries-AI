package com.ai.phoneagent.core.automation.alarm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred

/** Activity recreation must not detach a displayed date or time from its confirmation. */
internal class AlarmPrompt(val request: AlarmRequest) {
    val id: Long = sequence.incrementAndGet()
    private val reply = CompletableDeferred<LocalTime?>()
    var review by mutableStateOf(AlarmReview(request, request.initialTime?.toString().orEmpty()))
        private set

    fun edit(value: String): Boolean {
        if (reply.isCompleted) return false
        review = AlarmReview(request, value)
        return true
    }

    fun confirm(displayed: AlarmReview, input: String, now: LocalDateTime = LocalDateTime.now()): Boolean {
        if (reply.isCompleted || displayed !== review || input != displayed.input) return false
        val time = displayed.confirmedTime(now)
        if (time == null) {
            review = AlarmReview(request, input, now)
            return false
        }
        return answer(time)
    }

    fun answer(value: LocalTime) = reply.complete(value)
    fun dismiss() = reply.complete(null)
    suspend fun await(): LocalTime? = reply.await()

    private companion object {
        val sequence = AtomicLong()
    }
}
