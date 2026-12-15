package com.ai.phoneagent.data.preferences

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class AutomationResultIdentityTest {
    @Test fun interruptedPreviewBecomesReadOnlyAndRecoveryIsIdempotent() = runBlocking {
        val repository = AutomationResultsRepository(ApplicationProvider.getApplicationContext())
        repository.clearAll()
        repository.saveResult(false, "", 3, 100, "step 3", "run", "view", 10, "RUNNING",
            preview = true, mode = "SHIZUKU", level = "BALANCED")
        val saved = repository.recoverInterruptedPreview()
        assertEquals("INTERRUPTED", saved.status)
        assertFalse(saved.success)
        assertEquals("run", saved.runId)
        assertEquals("SHIZUKU", saved.mode)
        assertEquals("BALANCED", saved.level)
        assertEquals(3, saved.steps)
        assertEquals(saved, repository.recoverInterruptedPreview())
        repository.saveResult(false, "reported", 4, 200, "", "other", "goal", 110, "MODEL_REPORTED_COMPLETE",
            preview = true, mode = "VIRTUAL", level = "CAUTIOUS")
        assertEquals("MODEL_REPORTED_COMPLETE", repository.recoverInterruptedPreview().status)
        repository.saveResult(true, "legacy", 1, 300, "", "old", "goal", 250)
        val legacy = repository.recoverInterruptedPreview()
        assertEquals("SUCCEEDED", legacy.status)
        assertFalse(legacy.preview)
        assertEquals("", legacy.level)
        repository.clearAll()
    }

    @Test fun experimentIsOptInAndDoesNotRewriteExistingPreferences() = runBlocking {
        val repository = VirtualDisplayConfigRepository(ApplicationProvider.getApplicationContext())
        repository.setAutoApproveAutomation(false)
        repository.setUseShizukuInteraction(true)
        repository.setUseVirtualDisplay(false)
        val original = repository.previewSettings.first()
        assertFalse(original.enabled)
        assertEquals("BALANCED", original.level)
        repository.savePreviewSettings(original.copy(enabled = true, level = "CAUTIOUS"))
        assertTrue(repository.previewSettings.first().enabled)
        assertEquals("CAUTIOUS", repository.previewSettings.first().level)
        repository.savePreviewSettings(original)
        assertTrue(repository.getUseShizukuInteraction())
        assertFalse(repository.getUseVirtualDisplay())
        assertFalse(repository.getAutoApproveAutomation())
    }

    @Test fun replacementIsAtomicAndDoesNotMatchOlderTask() = runBlocking {
        val repository = AutomationResultsRepository(ApplicationProvider.getApplicationContext())
        repository.clearAll()
        repository.saveResult(true, "first", 3, 20, "log A", "A", "goal A", 10)
        val first = repository.resultFlow.first()
        assertTrue(first.matchesRun("A"))
        repository.saveResult(false, "stopped", 2, 40, "log B", "B", "goal B", 30, "CANCELLED")
        val latest = repository.resultFlow.first()
        assertFalse(latest.matchesRun("A"))
        assertTrue(latest.matchesRun("B"))
        assertEquals("CANCELLED", latest.status)
        assertEquals("goal B", latest.goal)
        assertEquals("log B", latest.log)
        assertEquals(2, latest.steps)
        assertEquals(30L, latest.startedAt)
        repository.clearAll()
        assertFalse(repository.resultFlow.first().matchesRun(""))
    }
}
