package com.ai.phoneagent.ui.onboarding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.fragment.compose.AndroidFragment
import com.ai.phoneagent.automation.GuideAction
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuideHost
import com.ai.phoneagent.automation.GuideListener
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.ui.flutter.VersionedFlutterFragment
import com.ai.phoneagent.ui.updates.item
import io.flutter.plugin.common.BinaryMessenger

/** Keep one engine across related steps. Only a painted revision can authorize a command. */
@Composable
internal fun GuideSurface(
    frame: GuideFrame,
    onDisplayed: suspend (GuidePage) -> Unit = {},
    handle: suspend (GuideAction) -> Boolean,
) {
    var host by remember { mutableStateOf<GuideFlutterFragment?>(null) }
    val displayed = host?.rendered?.page
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (displayed == null) CircularProgressIndicator()
        AndroidFragment<GuideFlutterFragment>(modifier = Modifier.fillMaxSize()) { host = it }
    }
    SideEffect { host?.bind(frame, handle) }
    LaunchedEffect(displayed) { if (displayed != null && displayed == frame.page) onDisplayed(displayed) }
}

class GuideFlutterFragment : VersionedFlutterFragment<GuideFrame, GuideAction>(
    "guidesMain", { frame, revision -> frame.copy(revision = revision) },
), GuideHost {
    private var listener: GuideListener? = null

    override fun connect(messenger: BinaryMessenger, enabled: Boolean) {
        GuideHost.setUp(messenger, if (enabled) this else null)
        listener = if (enabled) GuideListener(messenger) else null
    }

    override fun publish(frame: GuideFrame) {
        listener?.changed(frame) {}
    }

    override fun accepts(frame: GuideFrame, action: GuideAction) = frame.validArguments(action)

    override fun submit(revision: Long, action: GuideAction, callback: (Result<Boolean>) -> Unit) {
        dispatch(revision, action, callback)
    }
}

/** An index is meaningful only in a list. A detail page can act only on
 * the entry it already owns. Never let a malformed index pick a fallback. */
internal fun GuideFrame.validArguments(action: GuideAction): Boolean {
    if ((action.command == GuideCommand.PREVIEW_FEEDBACK) != (action.part != null)) return false
    when (action.command) {
        GuideCommand.PREVIEW_FEEDBACK -> if (page != GuidePage.FEEDBACK || action.flag != null) return false
        GuideCommand.ACCEPT -> if (page != GuidePage.AGREEMENT || firstRun != true || action.flag != true) return false
        GuideCommand.EXPORT_FEEDBACK -> if (page != GuidePage.FEEDBACK || action.flag != true) return false
        GuideCommand.PRERELEASE -> if (page != GuidePage.HISTORY || action.flag == null) return false
        else -> if (action.flag != null) return false
    }
    if (action.command != GuideCommand.DOWNLOAD && action.source != null) return false
    if (page != GuidePage.HISTORY && action.item != null) return false
    return when (action.command) {
        GuideCommand.NOTES -> page == GuidePage.HISTORY && history?.items?.item(action.item) != null
        GuideCommand.DOWNLOAD, GuideCommand.PUBLICATION -> {
            val entry = when (page) {
                GuidePage.HISTORY -> history?.items?.item(action.item)
                GuidePage.RELEASE -> release
                GuidePage.ABOUT -> about?.update
                else -> null
            } ?: return false
            when {
                action.command == GuideCommand.PUBLICATION -> true
                entry.sources.size > 1 -> entry.sources.item(action.source) != null
                else -> action.source == null
            }
        }
        else -> action.item == null
    }
}
