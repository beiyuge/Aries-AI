package com.ai.phoneagent.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.ai.phoneagent.PermissionSetupSupport
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.VoicePhase
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.speech.SherpaSpeechRecognizer
import com.ai.phoneagent.speech.SherpaSpeechRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Android owns audio and the permission boundary. Flutter owns the hold/slide gesture.
 * A pointer token is meaningful only for the current recording. */
internal class HomeVoice(private val activity: AppCompatActivity, private val router: HomeRouter) : DefaultLifecycleObserver {
    private val chat get() = router.chat
    private val session = VoiceSessionController()
    private var recognizer: SherpaSpeechRecognizer? = null
    private var watchdog: Job? = null
    private var punctuation: Job? = null
    private var earlyFinal: String? = null
    private var origin: Origin? = null
    private data class Origin(val row: Long, val draft: String, val version: Long, val agent: Boolean)
    private fun current() = chat.book?.let { Origin(it.activeId, chat.draft, chat.draftVersion, chat.agent) }
    val phase get() = session.phase
    var amplitude by mutableDoubleStateOf(0.0)
        private set
    val active get() = session.active

    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // The dialog broke the original press. Never start recording on permission grant.
        if (granted) router.toast(R.string.voice_permission_granted_retry_hold)
        else {
            keyboard()
            PermissionSetupSupport.handleMicPermissionResult(activity, intArrayOf(PackageManager.PERMISSION_DENIED))
        }
    }

    fun microphone() {
        if (active || phase == VoicePhase.PREPARING) return
        val engine = recognizer ?: SherpaSpeechRegistry.attach(activity).also { recognizer = it }
        if (engine.isReady()) {
            session.idle(VoicePhase.MICROPHONE)
            return
        }
        session.idle(VoicePhase.PREPARING)
        activity.lifecycleScope.launch {
            val ready = engine.initialize()
            if (phase != VoicePhase.PREPARING) return@launch
            session.idle(if (ready) VoicePhase.MICROPHONE else VoicePhase.KEYBOARD)
            if (!ready) router.toast(R.string.home_audio_setup_error)
        }
    }

    fun keyboard() {
        reset(cancel = true)
        session.idle(VoicePhase.KEYBOARD)
    }

    fun record(pointer: Long): Boolean {
        val engine = recognizer ?: return false
        if (pointer <= 0 || phase != VoicePhase.MICROPHONE || !engine.isReady() ||
            engine.isListening() || chat.generating || chat.importing) return false
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        origin = current() ?: return false
        val id = session.begin(pointer) ?: return false
        engine.startListening(object : SherpaSpeechRecognizer.RecognitionListener {
            override fun onPartialResult(text: String) {
                session.partial(id)
            }
            override fun onResult(text: String) = onPartialResult(text)
            override fun onAmplitude(amplitude: Float) {
                if (session.isActive(id)) this@HomeVoice.amplitude = amplitude.toDouble().coerceIn(0.0, 1.0)
            }
            override fun onFinalResult(text: String) {
                if (!session.isActive(id)) return
                // ASR can detect the endpoint before the finger lifts. A slide can still cancel.
                if (phase == VoicePhase.FINALIZING) finish(id, text) else earlyFinal = text
            }
            override fun onError(exception: Exception) = fail(id, R.string.home_audio_failed)
            override fun onTimeout() = fail(id, R.string.home_audio_timeout)
        })
        return session.isActive(id)
    }

    fun end(pointer: Long, cancel: Boolean): Boolean {
        val id = session.activeSessionId
        if (!session.owns(pointer)) return false
        if (cancel) {
            reset(cancel = true)
            return true
        }
        if (!session.release(pointer)) return false
        val ready = earlyFinal
        if (ready != null) finish(id, ready)
        else {
            watchdog = activity.lifecycleScope.launch {
                delay(8_000)
                fail(id, R.string.voice_finalize_timeout_cancelled)
            }
            recognizer?.stopListening()
        }
        return true
    }

    private fun fail(id: Long, reason: Int) {
        if (!session.isActive(id)) return
        reset(cancel = true)
        router.toast(reason)
    }

    private fun finish(id: Long, text: String) {
        if (!session.consume(id)) return
        watchdog?.cancel()
        val saved = origin
        if (saved == null || saved != current() || text.isBlank()) {
            reset(cancel = false)
            if (text.isBlank()) router.toast(R.string.home_audio_failed)
            return
        }
        val raw = listOf(saved.draft.trim(), text.trim()).filter(String::isNotBlank).joinToString(" ")
        val profile = chat.profile.value
        punctuation = activity.lifecycleScope.launch {
            val spoken = if (raw.length < 10 || raw.any { it in "，。！？；：,.!?;:" } ||
                AlarmRequest.parse(raw) != null || profile == null || saved.agent) raw
            else withTimeoutOrNull(5_000) {
                try {
                    chat.client.connect(profile, false).punctuate(raw)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    raw
                }
            } ?: raw
            if (!session.isActive(id)) return@launch
            reset(cancel = false)
            session.idle(VoicePhase.KEYBOARD)
            if (current() != saved || router.page != 1 || chat.generating ||
                !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
            chat.replaceDraft(spoken)
            if (profile == chat.profile.value) router.submit() else router.toast(R.string.home_profile_changed)
        }
    }

    private fun reset(cancel: Boolean) {
        if (cancel) {
            punctuation?.cancel()
            if (session.active) recognizer?.cancel()
        }
        watchdog?.cancel()
        earlyFinal = null
        origin = null
        amplitude = 0.0
        session.clear()
    }

    override fun onPause(owner: LifecycleOwner) {
        if (active) reset(cancel = true)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        keyboard()
        if (recognizer != null) SherpaSpeechRegistry.release()
        recognizer = null
    }
}
