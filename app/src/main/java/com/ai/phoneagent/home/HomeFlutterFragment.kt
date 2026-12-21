package com.ai.phoneagent.home

import com.ai.phoneagent.automation.SettingsCommand
import com.ai.phoneagent.automation.SettingsHost
import com.ai.phoneagent.ui.settings.SettingsAction
import com.ai.phoneagent.ui.settings.SettingsProjection
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.automation.HomeHost
import com.ai.phoneagent.automation.HomeListener
import com.ai.phoneagent.automation.TranscriptLine
import com.ai.phoneagent.ui.flutter.VersionedFlutterFragment
import io.flutter.plugin.common.BinaryMessenger

internal sealed interface HomeAction {
    data class Submit(val command: HomeCommand, val token: Long, val value: String) : HomeAction
    class Settings(val action: SettingsAction) : HomeAction
    class Save(val extension: String, val bytes: ByteArray) : HomeAction
}

/** A single Pigeon revision across home, history and settings prevents a stale tap from reaching another tab. */
internal class HomeFlutterFragment : VersionedFlutterFragment<HomeFrame, HomeAction>(
    "homeMain", { frame, revision ->
        frame.copy(revision = revision, settings = frame.settings?.copy(revision = revision))
    },
), HomeHost, SettingsHost {
    private var listener: HomeListener? = null
    private var messages: MessageWindow? = null

    override fun connect(messenger: BinaryMessenger, enabled: Boolean) {
        HomeHost.setUp(messenger, if (enabled) this else null)
        SettingsHost.setUp(messenger, if (enabled) this else null)
        listener = if (enabled) HomeListener(messenger) else null
        if (!enabled) messages = null
    }

    override fun publish(frame: HomeFrame) {
        listener?.changed(frame) {}
    }

    internal fun stream(turn: LiveTurn) {
        val frame = currentFrame ?: return
        if (frame.visible && frame.activeId == turn.conversationId && frame.transcript?.live?.id == turn.reply.id) {
            listener?.updateLive(turn.conversationId, turn.reply) {}
        }
    }

    internal fun level(value: Double) {
        val frame = currentFrame ?: return
        val input = frame.composer ?: return
        if (frame.visible) listener?.voiceLevel(frame.activeId, input.version, value) {}
    }

    internal fun project(
        state: HomeFrame, window: MessageWindow?,
        settings: SettingsProjection?,
        action: suspend (HomeCommand, Long, String) -> Boolean,
    ) {
        messages = window
        bind(state) { event ->
            when (event) {
                is HomeAction.Settings -> settings?.perform?.invoke(event.action) == true
                is HomeAction.Submit -> state.settings == null && action(event.command, event.token, event.value)
                is HomeAction.Save -> state.alarm == null && state.transcript != null &&
                    saveExport(requireContext().contentResolver, event.extension, event.bytes)
            }
        }
    }

    override fun accepts(frame: HomeFrame, action: HomeAction) =
        frame.visible && (frame.settings != null) == (action is HomeAction.Settings)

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

    override fun submit(
        revision: Long,
        command: SettingsCommand,
        value: String,
        callback: (Result<Boolean>) -> Unit,
    ) = dispatch(
        revision, HomeAction.Settings(SettingsAction.Command(command, value)), callback,
    )

    override fun saveProvider(
        revision: Long, id: String?, name: String, endpoint: String, model: String, label: String?,
        credential: String?, callback: (Result<Boolean>) -> Unit,
    ) = dispatch(revision, HomeAction.Settings(SettingsAction.Service(id, name, endpoint, model, label, credential)), callback)

    override fun saveEnabledModels(
        revision: Long, models: List<String>, callback: (Result<Boolean>) -> Unit,
    ) = dispatch(revision, HomeAction.Settings(SettingsAction.EnabledModels(models)), callback)

    override fun saveKey(
        revision: Long, id: String?, label: String, credential: String?, callback: (Result<Boolean>) -> Unit,
    ) = dispatch(revision, HomeAction.Settings(SettingsAction.Key(id, label, credential)), callback)
}
