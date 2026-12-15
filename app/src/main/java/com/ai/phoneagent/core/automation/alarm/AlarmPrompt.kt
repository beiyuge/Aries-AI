package com.ai.phoneagent.core.automation.alarm

import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred

/** A reply can only complete the exact request that produced its review, even after rotation. */
internal class AlarmPrompt(val request: AlarmRequest) {
    val id: String = UUID.randomUUID().toString()
    private val reply = CompletableDeferred<LocalTime?>()

    fun answer(value: LocalTime) = reply.complete(value)
    fun dismiss() = reply.complete(null)
    suspend fun await(): LocalTime? = reply.await()
}
