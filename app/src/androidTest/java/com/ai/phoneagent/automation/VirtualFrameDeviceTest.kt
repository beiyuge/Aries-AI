package com.ai.phoneagent.automation

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ai.phoneagent.vdiso.VdGlFrameDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Test readback without a preview window, an external app, or any device permissions. */
@RunWith(AndroidJUnit4::class)
class VirtualFrameDeviceTest {
    @Test fun topLeftOriginAndFrameRevisionAreIndependentOfReadback(): Unit = runBlocking {
        val dispatcher = VdGlFrameDispatcher()
        try {
            dispatcher.start(240, 320)
            val surface = checkNotNull(dispatcher.getInputSurface())
            suspend fun draw(top: Int, bottom: Int) {
                val baseline = dispatcher.getLatestFrameTimeMs()
                val canvas = surface.lockCanvas(null)
                try {
                    canvas.drawColor(bottom)
                    canvas.drawRect(0f, 0f, 240f, 160f, Paint().apply { color = top })
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                withTimeout(10_000) {
                    while (dispatcher.getLatestFrameTimeMs() <= baseline) delay(20)
                }
            }
            fun checkImage(top: Int, bottom: Int) {
                val bitmap: Bitmap = checkNotNull(dispatcher.captureBitmapBlocking())
                try {
                    assertEquals(240, bitmap.width)
                    assertEquals(320, bitmap.height)
                    assertEquals(top, bitmap.getPixel(120, 80))
                    assertEquals(bottom, bitmap.getPixel(120, 240))
                } finally {
                    bitmap.recycle()
                }
            }

            draw(Color.RED, Color.BLUE)
            val revision = dispatcher.getLatestFrameTimeMs()
            assertTrue(revision > 0)
            checkImage(Color.RED, Color.BLUE)
            checkImage(Color.RED, Color.BLUE)
            assertEquals(revision, dispatcher.getLatestFrameTimeMs())
            while (SystemClock.uptimeMillis() == revision) delay(1)
            draw(Color.GREEN, Color.WHITE)
            checkImage(Color.GREEN, Color.WHITE)
        } finally {
            dispatcher.stop()
            assertNull(dispatcher.getInputSurface())
        }
    }
}
