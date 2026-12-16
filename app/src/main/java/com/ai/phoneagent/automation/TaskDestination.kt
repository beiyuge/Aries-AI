package com.ai.phoneagent.automation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import com.ai.phoneagent.R
import androidx.fragment.compose.AndroidFragment
import androidx.navigation.NavHostController
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.designsystem.R as DesignR
import io.flutter.embedding.android.FlutterFragment
import io.flutter.embedding.android.RenderMode
import io.flutter.embedding.engine.FlutterEngine
import org.koin.compose.koinInject

@Composable
internal fun automationPalette(): TaskPalette {
    fun Color.argb() = toArgb().toLong() and 0xffffffffL
    val colors = MaterialTheme.colorScheme
    return TaskPalette(
        colors.primary.argb(), colors.surface.argb(), colors.onSurface.argb(),
        colors.surfaceContainer.argb(), colors.outlineVariant.argb(), colors.error.argb(),
        dimensionResource(DesignR.dimen.aries_card_radius).value.toDouble(),
        dimensionResource(DesignR.dimen.aries_page_padding).value.toDouble(),
        dimensionResource(DesignR.dimen.aries_card_gap).value.toDouble(),
    )
}

@Composable
fun TaskDestination(navController: NavHostController, runId: String, resultPage: Boolean = false, onStartNextTask: () -> Unit) {
    val runtime = koinInject<AutomationRuntime>()
    val current by runtime.task.collectAsState()
    var loaded by remember(runId) { mutableStateOf(false) }
    LaunchedEffect(runtime, runId) {
        runtime.restoredTask()
        loaded = true
    }
    val frame = current?.takeIf { it.runId == runId }
    if (frame == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (!loaded) Text(stringResource(R.string.automation_engine_loading))
            else androidx.compose.material3.TextButton(onClick = { navController.popBackStack() }) {
                Text(stringResource(R.string.automation_result_gone))
            }
        }
        return
    }

    val colors = MaterialTheme.colorScheme
    val palette = automationPalette()
    key(runId) {
        // AndroidFragment's onUpdate runs when attaching, not on each recomposition.
        // Keep a single engine for the run and publish every new frame and theme to it.
        var hosted by remember { mutableStateOf<TaskFlutterFragment?>(null) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (hosted?.displayedFrame == null) {
                Text(stringResource(R.string.automation_engine_loading), color = colors.onSurfaceVariant)
            }
            AndroidFragment<TaskFlutterFragment>(modifier = Modifier.fillMaxSize()) { hosted = it }
        }
        SideEffect {
            hosted?.bind(runtime, frame, palette) { next ->
                if (navController.currentBackStackEntry?.arguments?.getString("runId") == runId) {
                    if (next) onStartNextTask() else navController.popBackStack()
                }
            }
        }
    }
}

abstract class AriesFlutterFragment : FlutterFragment() {
    override fun getRenderMode() = RenderMode.texture
    override fun shouldDestroyEngineWithHost() = true

    override fun onResume() {
        super.onResume()
        onPostResume()
    }
}

/** Flutter only sees the task projection and theme tokens. No Android services or model keys cross Pigeon. */
class TaskFlutterFragment : AriesFlutterFragment(), TaskHost {
    private var runtime: AutomationRuntime? = null
    private var navigate: ((Boolean) -> Unit)? = null
    private var frame: TaskFrame? = null
    private var colors: TaskPalette? = null
    private var listener: TaskListener? = null
    private var subscribed = false
    internal var displayedFrame by mutableStateOf<TaskFrame?>(null)
        private set

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        TaskHost.setUp(messenger, this)
        listener = TaskListener(messenger)
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        subscribed = false
        displayedFrame = null
        navigate = null
        listener = null
        runtime = null
        frame = null
        colors = null
        TaskHost.setUp(flutterEngine.dartExecutor.binaryMessenger, null)
        super.cleanUpFlutterEngine(flutterEngine)
    }

    internal fun bind(host: AutomationRuntime, state: TaskSnapshot, palette: TaskPalette, exit: (Boolean) -> Unit) {
        runtime = host
        navigate = exit
        val value = TaskFrame(
            state.runId, state.sequence, state.goal, state.status.name, state.message,
            state.steps.toLong(), state.log, state.startedAt, state.promptId, state.level,
        )
        if (colors != palette) {
            colors = palette
            if (subscribed) listener?.appearance(palette) {}
        }
        if (frame != value) {
            frame = value
            if (subscribed) listener?.changed(value) {}
        }
    }

    override fun attach(): TaskFrame {
        subscribed = true
        return checkNotNull(frame)
    }

    override fun palette(): TaskPalette = checkNotNull(colors)

    override fun displayed(runId: String, sequence: Long) {
        frame?.takeIf { subscribed && it.runId == runId && it.sequence == sequence }?.let {
            displayedFrame = it
        }
    }

    override fun submit(runId: String, sequence: Long, promptId: Long, command: TaskCommand, text: String): Boolean {
        val owner = runtime ?: return false
        val current = owner.task.value?.takeIf { it.runId == runId } ?: return false
        if (frame?.runId != runId) return false
        if (command != TaskCommand.BACK && command != TaskCommand.CANCEL &&
            (displayedFrame?.sequence != sequence || current.sequence != sequence)
        ) return false
        val type = when (command) {
            TaskCommand.BACK, TaskCommand.NEXT -> {
                if (command == TaskCommand.NEXT && !current.status.isTerminal) return false
                val exit = navigate ?: return false
                exit(command == TaskCommand.NEXT)
                return true
            }
            TaskCommand.PAUSE -> "pause"
            TaskCommand.RESUME -> "resume"
            TaskCommand.CANCEL -> "cancel"
            TaskCommand.ANSWER -> "accept"
            TaskCommand.REJECT -> "reject"
        }
        val accepted = owner.submit(runId, sequence, ControlEvent(type, text, promptId))
        if (accepted && !current.isolated && (type == "accept" || type == "resume")) {
            // Leave the caller's application visible for the mandatory fresh observation.
            activity?.moveTaskToBack(true)
        }
        return accepted
    }
}
