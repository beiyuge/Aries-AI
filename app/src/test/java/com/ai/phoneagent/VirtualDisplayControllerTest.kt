package com.ai.phoneagent

import android.hardware.display.DisplayManager
import com.ai.phoneagent.vdiso.ShizukuVirtualDisplayEngine
import io.mockk.mockk
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

class VirtualDisplayControllerTest {

    @Test
    fun `virtual display can host other applications but never requests mirroring`() {
        for (rotates in listOf(true, false)) {
            val flags = ShizukuVirtualDisplayEngine().buildFlags(rotates)
            assertTrue(flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC != 0)
            assertTrue(flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY != 0)
            assertEquals(0, flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR)
        }
    }

    @Test
    fun `initialization is idempotent for same engine and rejects a second instance`() {
        val engine = mockk<ShizukuVirtualDisplayEngine>(relaxed = true)
        VirtualDisplayController.initialize(engine)
        VirtualDisplayController.initialize(engine)

        assertFailsWith<IllegalStateException> {
            VirtualDisplayController.initialize(mockk(relaxed = true))
        }
    }
}
