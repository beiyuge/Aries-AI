package com.ai.phoneagent.ui.flutter

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import com.ai.phoneagent.core.designsystem.theme.contentColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.dimensionResource
import com.ai.phoneagent.automation.TaskPalette
import com.ai.phoneagent.core.designsystem.R as DesignR
import io.flutter.embedding.android.FlutterFragment
import io.flutter.embedding.android.RenderMode
import io.flutter.embedding.engine.FlutterEngineGroup
import io.flutter.embedding.engine.FlutterEngineGroupCache

/** Each visible fragment owns its Dart isolate and Pigeon messenger. Overlapping
 * pages share Flutter resources without retaining an Activity or an idle engine. */
abstract class AriesFlutterFragment : FlutterFragment() {
    override fun onAttach(context: Context) {
        val groups = FlutterEngineGroupCache.getInstance()
        if (!groups.contains(GROUP)) groups.put(GROUP, FlutterEngineGroup(context.applicationContext))
        super.onAttach(context)
    }

    override fun getCachedEngineGroupId() = GROUP
    override fun getRenderMode() = RenderMode.texture
    override fun shouldDestroyEngineWithHost() = true

    override fun onResume() {
        super.onResume()
        onPostResume()
    }

    private companion object {
        const val GROUP = "com.ai.phoneagent.flutter"
    }
}

internal data class ReadingStyle(val fontScale: Float, val fontFamily: String)
internal val LocalReadingStyle = staticCompositionLocalOf { ReadingStyle(1f, "default") }

@Composable
internal fun flutterPalette(): TaskPalette {
    fun Color.argb() = toArgb().toLong() and 0xffffffffL
    val base = MaterialTheme.colorScheme
    val colors = remember(base) { base.contentColors() }
    val typography = LocalReadingStyle.current
    return TaskPalette(
        colors.primary.argb(), colors.surface.argb(), colors.onSurface.argb(),
        colors.surfaceContainer.argb(), colors.outlineVariant.argb(), colors.error.argb(),
        dimensionResource(DesignR.dimen.aries_card_radius).value.toDouble(),
        dimensionResource(DesignR.dimen.aries_page_padding).value.toDouble(),
        dimensionResource(DesignR.dimen.aries_card_gap).value.toDouble(),
        typography.fontScale.toDouble(), typography.fontFamily,
    )
}
