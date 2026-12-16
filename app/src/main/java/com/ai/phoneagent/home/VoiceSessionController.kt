package com.ai.phoneagent.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ai.phoneagent.automation.VoicePhase

/** One Android capture per hold. Gesture feedback and hysteresis live in Flutter.
 * The recognizer's session ID is independent of the Flutter pointer token. */
internal class VoiceSessionController {
    var phase by mutableStateOf(VoicePhase.KEYBOARD)
        private set
    var activeSessionId = 0L
        private set
    val active get() = activeSessionId != 0L
    private var pointer = 0L
    private var pending = false
    private var seed = 0L

    fun idle(mode: VoicePhase) {
        require(mode == VoicePhase.KEYBOARD || mode == VoicePhase.MICROPHONE || mode == VoicePhase.PREPARING)
        if (!active) phase = mode
    }

    fun begin(token: Long): Long? {
        if (token <= 0 || active || phase != VoicePhase.MICROPHONE) return null
        pointer = token
        activeSessionId = ++seed
        phase = VoicePhase.RECORDING
        return activeSessionId
    }

    fun owns(token: Long) = active && pointer == token
    fun isActive(id: Long) = active && activeSessionId == id

    fun partial(id: Long) {
        if (isActive(id) && phase == VoicePhase.RECORDING) phase = VoicePhase.RECOGNIZING
    }

    fun release(token: Long): Boolean {
        if (!owns(token) || phase == VoicePhase.FINALIZING) return false
        phase = VoicePhase.FINALIZING
        pending = true
        return true
    }

    fun consume(id: Long): Boolean {
        if (!isActive(id) || !pending) return false
        pending = false
        return true
    }

    fun clear(id: Long = activeSessionId): Boolean {
        if (!isActive(id)) return false
        pending = false
        activeSessionId = 0
        pointer = 0
        phase = VoicePhase.MICROPHONE
        return true
    }
}
