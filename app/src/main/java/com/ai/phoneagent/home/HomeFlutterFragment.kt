package com.ai.phoneagent.home

import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.automation.HomeHost
import com.ai.phoneagent.automation.HomeListener
import com.ai.phoneagent.automation.TranscriptLine
import com.ai.phoneagent.ui.flutter.VersionedFlutterFragment
import io.flutter.plugin.common.BinaryMessenger

internal sealed interface HomeAction {
    data class Submit(val command: HomeCommand, val token: Long, val value: String) : HomeAction
    class Save(val extension: String, val bytes: ByteArray) : HomeAction
}

/** History and conversation have separate engines. Neither holds a copy of the archive. */
internal class HomeFlutterFragment : VersionedFlutterFragment<HomeFrame, HomeAction>(
    "homeMain", { frame, revision -> frame.copy(revision = revision) },
), HomeHost {
    private var listener: HomeListener? = null
    private var messages: MessageWindow? = null

    override fun connect(messenger: BinaryMessenger, enabled: Boolean) {
        HomeHost.setUp(messenger, if (enabled) this else null)
        listener = if (enabled) HomeListener(messenger) else null
        if (!enabled) messages = null
    }

    override fun publish(frame: HomeFrame) {
        listener?.changed(frame) {}
    }

    internal fun project(
        state: HomeFrame, window: MessageWindow?,
        action: suspend (HomeCommand, Long, String) -> Boolean,
    ) {
        messages = window
        bind(state) { event ->
            when (event) {
                is HomeAction.Submit -> action(event.command, event.token, event.value)
                is HomeAction.Save -> state.alarm == null && state.transcript != null &&
                    saveExport(requireContext().contentResolver, event.extension, event.bytes)
            }
        }
    }

    override fun accepts(frame: HomeFrame, action: HomeAction) = frame.visible

    override fun readMessages(conversationId: Long, version: Long, before: Long): List<TranscriptLine>? {
        val current = currentFrame ?: return null
        if (!isResumed || !current.visible || current.activeId != conversationId || current.transcript?.version != version) return null
        return messages?.page(conversationId, version, before)
    }

    override fun saveFile(revision: Long, extension: String, contents: ByteArray, callback: (Result<Boolean>) -> Unit) =
        dispatch(revision, HomeAction.Save(extension, contents), callback)

    override fun submit(revision: Long, command: HomeCommand, token: Long, value: String, callback: (Result<Boolean>) -> Unit) {
        val current = currentFrame
        // Draft edits and gesture ends have their own stable token. A stream
        // update may supersede the frame between pointer-down and pointer-up.
        val tokenBound = when (command) {
            HomeCommand.RELEASE, HomeCommand.CANCEL -> true
            HomeCommand.INPUT -> current?.composer?.version == token
            HomeCommand.ALARM_TIME -> current?.alarm?.token == token
            else -> false
        }
        dispatch(revision, HomeAction.Submit(command, token, value), callback,
            allowStale = tokenBound, exclusive = !tokenBound)
    }
}
