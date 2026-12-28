package com.ai.phoneagent.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContentColorsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun contentRolesStayReadableWithoutChangingTheTopBarPalette() {
        compose.setContent {
            for (palette in ThemeColorStyle.entries.filterNot { it.isDynamic }) {
                for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
                    AriesMaterialTheme(mode, palette, amoledDark = mode == ThemeMode.DARK) {
                        val navigation = MaterialTheme.colorScheme
                        val colors = navigation.contentColors()
                            SideEffect {
                                assertEquals(navigation.background, colors.background)
                                assertEquals(navigation.surface, colors.surface)
                                assertReadable(colors.onPrimary, colors.primary)
                                assertReadable(colors.onPrimaryContainer, colors.primaryContainer)
                                assertReadable(colors.onSecondary, colors.secondary)
                                assertReadable(colors.onSecondaryContainer, colors.secondaryContainer)
                                for (surface in listOf(colors.surface, colors.surfaceContainer, colors.surfaceContainerHighest)) {
                                    assertReadable(colors.primary, surface)
                                    assertReadable(colors.onSurfaceVariant, surface)
                                    assertReadable(colors.onSurface, surface)
                                    assertReadable(colors.outline, surface, minimum = 3f)
                                }
                            }
                        val restored = MaterialTheme.colorScheme
                        SideEffect { assertSame(navigation, restored) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertReadable(foreground: Color, background: Color, minimum: Float = 4.5f) {
        val a = foreground.luminance() + .05f
        val b = background.luminance() + .05f
        assertTrue("$foreground on $background", maxOf(a, b) / minOf(a, b) >= minimum)
    }
}
