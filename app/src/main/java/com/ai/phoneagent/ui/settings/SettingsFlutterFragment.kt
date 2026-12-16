package com.ai.phoneagent.ui.settings

import com.ai.phoneagent.automation.SettingsCommand
import com.ai.phoneagent.automation.SettingsFrame
import com.ai.phoneagent.automation.SettingsHost
import com.ai.phoneagent.automation.SettingsListener
import com.ai.phoneagent.ui.flutter.VersionedFlutterFragment
import io.flutter.plugin.common.BinaryMessenger

internal sealed interface SettingsAction {
    class Command(val type: SettingsCommand, val value: String) : SettingsAction

    // Deliberately not data classes. A secret must never appear in toString().
    class Service(
        val id: String?, val name: String, val endpoint: String, val model: String,
        val label: String?, val credential: String?,
    ) : SettingsAction
    class Key(val id: String?, val label: String, val credential: String?) : SettingsAction
}

internal class SettingsFlutterFragment : VersionedFlutterFragment<SettingsFrame, SettingsAction>(
    "settingsMain", { frame, revision -> frame.copy(revision = revision) },
), SettingsHost {
    private var listener: SettingsListener? = null

    override fun connect(messenger: BinaryMessenger, enabled: Boolean) {
        SettingsHost.setUp(messenger, if (enabled) this else null)
        listener = if (enabled) SettingsListener(messenger) else null
    }

    override fun publish(frame: SettingsFrame) {
        listener?.changed(frame) {}
    }

    override fun submit(
        revision: Long,
        command: SettingsCommand,
        value: String,
        callback: (Result<Boolean>) -> Unit,
    ) = dispatch(
        revision, SettingsAction.Command(command, value), callback,
        allowStale = command == SettingsCommand.BACK,
    )

    override fun saveProvider(
        revision: Long, id: String?, name: String, endpoint: String, model: String, label: String?,
        credential: String?, callback: (Result<Boolean>) -> Unit,
    ) = dispatch(revision, SettingsAction.Service(id, name, endpoint, model, label, credential), callback)

    override fun saveKey(
        revision: Long, id: String?, label: String, credential: String?, callback: (Result<Boolean>) -> Unit,
    ) = dispatch(revision, SettingsAction.Key(id, label, credential), callback)
}
