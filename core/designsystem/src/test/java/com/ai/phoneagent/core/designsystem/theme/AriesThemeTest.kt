package com.ai.phoneagent.core.designsystem.theme

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.ai.phoneagent.core.designsystem.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AriesThemeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `only light forest provides a tinted home composer scrim`() {
        for (palette in ThemeColorStyle.entries.filterNot { it.isDynamic }) {
            val light = fixedColors(palette, dark = false)
            val dark = fixedColors(palette, dark = true)
            val expected = if (palette == ThemeColorStyle.FOREST) Color(0xFFF4F7EB) else light.background
            assertEquals(expected, AriesBackdropStyle(false, false, palette).composerScrim(light))
            assertEquals(dark.background, AriesBackdropStyle(true, false, palette).composerScrim(dark))
        }
    }

    @Test
    fun `accent roles match the original navigation colors across all fixed palettes`() {
        val expected = listOf(
            ThemeColorStyle.DEFAULT to (0xFF8CDDEBL to 0xFFFED3DDL),
            ThemeColorStyle.OCEAN to (0xFF68C0FFL to 0xFFA6F0FDL),
            ThemeColorStyle.FOREST to (0xFFF6FBD3L to 0xFFAFE8F9L),
            ThemeColorStyle.SUNSET to (0xFFB5EFFAL to 0xFFFEFEFEL),
            ThemeColorStyle.ROSE to (0xFFF2AECFL to 0xFFD4C5ECL),
        )
        for ((style, darkPair) in expected) {
            for (dark in listOf(false, true)) {
                val colors = fixedColors(style, dark)
                val pair = if (!dark && style == ThemeColorStyle.FOREST) 0xFFB6CC79L to 0xFF73C9DCL else darkPair
                assertEquals(Color(pair.first), colors.primary)
                assertEquals(Color(pair.second), colors.secondary)
                assertColorClose(lerp(colors.primary, colors.secondary, 0.5f), colors.tertiary)
            }
        }
    }

    @Test
    fun `settings control icons are visible against primary and secondary surfaces`() {
        for (palette in ThemeColorStyle.entries.filterNot { it.isDynamic }) {
            for (dark in listOf(false, true)) {
                val colors = fixedColors(palette, dark).contentColors()
                assertTrue(contrast(colors.onPrimaryContainer, colors.primaryContainer) >= 3)
                assertTrue(contrast(colors.onSecondaryContainer, colors.secondaryContainer) >= 3)
                assertTrue(contrast(colors.onSurfaceVariant, colors.surfaceContainer) >= 3)
            }
        }
    }

    @Test
    fun `status cards support readable text for errors and pending states`() {
        for (dark in listOf(false, true)) {
            val colors = fixedColors(ThemeColorStyle.DEFAULT, dark).contentColors()
            assertTrue(contrast(colors.onErrorContainer, colors.errorContainer) >= 4.5)
            assertTrue(contrast(colors.onError, colors.error) >= 4.5)
            assertTrue(contrast(colors.onSurfaceVariant, colors.surfaceContainerHigh) >= 4.5)
        }
    }

    private fun fixedColors(style: ThemeColorStyle, dark: Boolean): ColorScheme =
        fixedColorScheme(themedContext(dark), dark, style)

    @Test
    fun `forced light app mode shares accents while keeping white surfaces`() {
        val systemContext = ApplicationProvider.getApplicationContext<Context>()
        systemContext.resources.configuration.uiMode =
            (systemContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_YES

        var capturedLightStyle: AriesBackdropStyle? = null
        var capturedLightPrimary: Color? = null
        var capturedBackground: Color? = null
        var capturedSurface: Color? = null
        composeRule.setContent {
            AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.DEFAULT) {
                val backdrop = LocalAriesBackdrop.current
                val scheme = MaterialTheme.colorScheme
                SideEffect {
                    capturedLightStyle = backdrop
                    capturedLightPrimary = scheme.primary
                    capturedBackground = scheme.background
                    capturedSurface = scheme.surface
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(false, capturedLightStyle?.dark)
        assertEquals(Color(0xFF8CDDEB), capturedLightPrimary)
        assertEquals(themedContext(false).themeColor(R.color.m3t_primary), capturedLightPrimary)
        assertEquals(Color.White, capturedBackground)
        assertEquals(Color.White, capturedSurface)
    }

    @Test
    fun `forced dark app mode selects dark resources while system is light`() {
        val systemContext = ApplicationProvider.getApplicationContext<Context>()
        systemContext.resources.configuration.uiMode =
            (systemContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_NO
        var capturedDarkStyle: AriesBackdropStyle? = null
        var capturedDarkPrimary: Color? = null
        composeRule.setContent {
            AriesMaterialTheme(themeMode = ThemeMode.DARK, themeColorStyle = ThemeColorStyle.DEFAULT) {
                val backdrop = LocalAriesBackdrop.current
                val primary = MaterialTheme.colorScheme.primary
                SideEffect {
                    capturedDarkStyle = backdrop
                    capturedDarkPrimary = primary
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(true, capturedDarkStyle?.dark)
        assertEquals(Color(0xFF8CDDEB), capturedDarkPrimary)
        assertEquals(themedContext(true).themeColor(R.color.m3t_primary), capturedDarkPrimary)
    }

    @Test
    fun `accent preview uses requested dark resources while system is light`() {
        val systemContext = ApplicationProvider.getApplicationContext<Context>()
        systemContext.resources.configuration.uiMode =
            (systemContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_NO
        var preview: ThemeAccentPreview? = null
        composeRule.setContent {
            val colors = ThemeAccent.DEFAULT.previewColors(isDarkTheme = true)
            SideEffect { preview = colors }
        }
        composeRule.waitForIdle()
        assertEquals(Color(0xFF8CDDEB), preview?.primary)
        assertEquals(Color(0xFFFED3DD), preview?.secondary)
    }

    @Test
    fun `accent preview shares colors in forced light mode while system is dark`() {
        val systemContext = ApplicationProvider.getApplicationContext<Context>()
        systemContext.resources.configuration.uiMode =
            (systemContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_YES
        var preview: ThemeAccentPreview? = null
        composeRule.setContent {
            val colors = ThemeAccent.DEFAULT.previewColors(isDarkTheme = false)
            SideEffect { preview = colors }
        }
        composeRule.waitForIdle()
        assertEquals(Color(0xFF8CDDEB), preview?.primary)
        assertEquals(Color(0xFFFED3DD), preview?.secondary)
    }

    @Test
    fun `unreadable mixed dynamic accents receive separate readable foreground roles`() {
        val colors = lightColorScheme(
            primary = Color(0xFF0000AA), onPrimary = Color.White,
            secondary = Color(0xFFFFFF00), onSecondary = Color.White,
        ).contentColors()
        assertTrue(contrast(colors.onPrimary, colors.primary) >= 4.5)
        assertTrue(contrast(colors.onSecondary, colors.secondary) >= 4.5)
        assertTrue(contrast(colors.primary, colors.surfaceContainer) >= 4.5)
        assertTrue(contrast(colors.secondary, colors.surfaceContainer) >= 4.5)
    }

    @Test
    fun `fixed accents leave global surfaces and outlines unchanged while retaining accent tint`() {
        val context = themedContext(isDark = false)
        val base =
            lightColorScheme(
                background = Color(0xFFFAFAFA),
                surface = Color(0xFFF1F1F1),
                outline = Color(0xFF777777),
                surfaceTint = Color(0xFF123456),
            )

        val sharedTints =
            mapOf(
                ThemeAccent.OCEAN to Color(0xFF8CCFFF),
                ThemeAccent.FOREST to Color(0xFFD9E9B0),
                ThemeAccent.SUNSET to Color(0xFFB5EFFA),
                ThemeAccent.ROSE to Color(0xFFFFB1C5),
            )
        for (resourceContext in listOf(context, themedContext(isDark = true))) {
            sharedTints.forEach { (accent, tint) ->
                val styled = base.applyThemeAccent(accent, resourceContext)
                assertEquals(base.background, styled.background)
                assertEquals(base.surface, styled.surface)
                assertEquals(base.outline, styled.outline)
                assertEquals(tint, styled.surfaceTint)
            }
        }
    }

    private fun themedContext(isDark: Boolean): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(context.resources.configuration).apply {
            val mode = if (isDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        }
        return context.createConfigurationContext(configuration)
    }

    private fun contrast(foreground: Color, background: Color): Double {
        val lighter = maxOf(foreground.luminance(), background.luminance()).toDouble()
        val darker = minOf(foreground.luminance(), background.luminance()).toDouble()
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun assertColorClose(expected: Color, actual: Color) {
        val tolerance = 1.1f / 255f
        assertTrue(kotlin.math.abs(expected.red - actual.red) <= tolerance)
        assertTrue(kotlin.math.abs(expected.green - actual.green) <= tolerance)
        assertTrue(kotlin.math.abs(expected.blue - actual.blue) <= tolerance)
    }

    private fun lerp(start: Color, end: Color, fraction: Float): Color =
        Color(
            red = start.red + (end.red - start.red) * fraction,
            green = start.green + (end.green - start.green) * fraction,
            blue = start.blue + (end.blue - start.blue) * fraction,
            alpha = start.alpha + (end.alpha - start.alpha) * fraction,
        )
}
