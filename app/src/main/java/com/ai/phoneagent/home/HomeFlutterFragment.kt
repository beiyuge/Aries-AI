package com.ai.phoneagent.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.ai.phoneagent.ui.flutter.AriesFlutterFragment
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.automation.HomeHost
import com.ai.phoneagent.automation.HomeListener
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Pigeon transport for one page. Commands refer to the revision that was painted.
 * Input edits use a draft version and gesture completion uses its original pointer token. */
class HomeFlutterFragment : AriesFlutterFragment(), HomeHost {
    private var listener: HomeListener? = null
    private var pending: ((Result<HomeFrame>) -> Unit)? = null
    private var subscribed = false
    private var submitting = false
    private var frame: HomeFrame? = null
    private var handler: (suspend (HomeCommand, Long, String) -> Boolean)? = null
    internal var rendered by mutableStateOf<HomeFrame?>(null)
        private set
    internal var composerHeight by mutableDoubleStateOf(0.0)
        private set

    override fun getDartEntrypointFunctionName() = "homeMain"

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        HomeHost.setUp(messenger, this)
        listener = HomeListener(messenger)
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        HomeHost.setUp(flutterEngine.dartExecutor.binaryMessenger, null)
        listener = null
        pending = null
        frame = null
        rendered = null
        composerHeight = 0.0
        handler = null
        subscribed = false
        submitting = false
        super.cleanUpFlutterEngine(flutterEngine)
    }

    internal fun bind(state: HomeFrame, action: suspend (HomeCommand, Long, String) -> Boolean) {
        handler = action
        val previous = frame
        if (previous?.copy(revision = 0L) == state) return
        val next = state.copy(revision = (previous?.revision ?: 0L) + 1L)
        frame = next
        val initial = pending
        pending = null
        if (initial != null) initial(Result.success(next))
        else if (subscribed) listener?.changed(next) {}
    }

    override fun attach(callback: (Result<HomeFrame>) -> Unit) {
        subscribed = true
        val current = frame
        if (current == null) pending = callback else callback(Result.success(current))
    }

    override fun displayed(revision: Long, height: Double) {
        val current = frame ?: return
        if (!subscribed || current.revision != revision || !height.isFinite() || height < 0) return
        if (current.composer != null && height > 0) composerHeight = height
        rendered = current
    }

    override fun submit(revision: Long, command: HomeCommand, token: Long, value: String, callback: (Result<Boolean>) -> Unit) {
        val perform = handler
        val current = frame
        val gestureEnd = command == HomeCommand.RELEASE || command == HomeCommand.CANCEL
        val edit = (command == HomeCommand.INPUT && current?.composer?.version == token) ||
            (command == HomeCommand.ALARM_TIME && current?.alarm?.token == token)
        if (perform == null || current == null || !isResumed || !current.visible ||
            (!gestureEnd && !edit && (submitting || revision != current.revision || rendered?.revision != revision))) {
            return callback(Result.success(false))
        }
        val exclusive = !gestureEnd && !edit
        if (exclusive) submitting = true
        lifecycleScope.launch {
            val ok = try {
                perform(command, token, value)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            } finally {
                if (exclusive) submitting = false
            }
            if (listener != null) callback(Result.success(ok))
        }
    }
}
