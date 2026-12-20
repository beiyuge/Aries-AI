package com.ai.phoneagent.data.preferences

import android.app.Application
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.ai.phoneagent.core.automation.ReasoningEffort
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
    @Test fun interruptedRunBecomesReadOnlyAndRecoveryIsIdempotent() = runBlocking {
        val repository = AutomationResultsRepository(ApplicationProvider.getApplicationContext())
        repository.clearAll()
        repository.saveResult(false, "", 3, 100, "step 3", "run", "view", 10, "RUNNING",
            level = "BALANCED")
        val saved = repository.recoverInterrupted()
        assertEquals("INTERRUPTED", saved.status)
        assertFalse(saved.success)
        assertEquals("run", saved.runId)
        assertEquals("BALANCED", saved.level)
        assertEquals(3, saved.steps)
        assertEquals(saved, repository.recoverInterrupted())
        repository.saveResult(false, "reported", 4, 200, "", "other", "goal", 110, "MODEL_REPORTED_COMPLETE",
            level = "CAUTIOUS")
        assertEquals("MODEL_REPORTED_COMPLETE", repository.recoverInterrupted().status)
        repository.saveResult(true, "handed off", 1, 240, "", "alarm", "goal", 230, "SUBMITTED")
        val submitted = repository.recoverInterrupted()
        assertEquals("SUBMITTED", submitted.status)
        assertFalse(submitted.success)
        repository.saveResult(true, "legacy", 1, 300, "", "old", "goal", 250)
        val legacy = repository.recoverInterrupted()
        assertEquals("SUCCEEDED", legacy.status)
        assertTrue(legacy.success)
        assertEquals("", legacy.level)
        repository.clearAll()
    }

    @Test fun approvalDefaultsToBalancedAndDoesNotRewriteExistingPreferences() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = context.virtualDisplayConfigDataStore
        val shizuku = booleanPreferencesKey("use_shizuku_interaction")
        val virtual = booleanPreferencesKey("use_virtual_display")
        store.edit {
            it[booleanPreferencesKey("auto_approve_automation")] = false
            it[shizuku] = true
            it[virtual] = false
        }
        val repository = VirtualDisplayConfigRepository(context)
        val original = repository.automationSettings.first()
        assertEquals("BALANCED", original.level)
        assertFalse(original.countdown)
        repository.saveAutomationSettings(original.copy(level = "CAUTIOUS"))
        assertEquals("CAUTIOUS", repository.automationSettings.first().level)
        repository.saveAutomationSettings(original.copy(countdown = true))
        assertTrue(repository.automationSettings.first().countdown)
        repository.saveAutomationSettings(original)
        assertEquals(true, store.data.first()[shizuku])
        assertEquals(false, store.data.first()[virtual])
        assertFalse(repository.automationSettings.first().countdown)
    }

    @Test fun reasoningDefaultsToProviderAndRoundTripsIndependentlyOfSafetySettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = context.virtualDisplayConfigDataStore
        val repository = VirtualDisplayConfigRepository(context)
        val key = stringPreferencesKey("automation_reasoning_effort")
        val before = store.data.first()
        try {
            store.edit { it.remove(key) }
            val original = repository.automationSettings.first()
            assertEquals("medium", original.reasoningEffort)
            store.edit { it[key] = "unsupported" }
            assertEquals(original, repository.automationSettings.first())
            assertEquals("unsupported", store.data.first()[key])
            store.edit { it[key] = "none" }
            assertEquals("minimal", repository.automationSettings.first().reasoningEffort)
            for (wire in listOf("minimal", "low", "high", "xhigh", "max", "ultra", "medium")) {
                assertEquals(wire, ReasoningEffort.from(wire).wire)
                val selection = original.copy(reasoningEffort = wire)
                repository.saveAutomationSettings(selection)
                assertEquals(selection, VirtualDisplayConfigRepository(context).automationSettings.first())
            }
            assertNull(store.data.first()[key])
        } finally {
            store.updateData { before }
        }
    }

    @Test fun displaySettingsPreserveLegacySizesAndReadWithoutRewriting() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = context.virtualDisplayConfigDataStore
        val repository = VirtualDisplayConfigRepository(context)
        val preset = stringPreferencesKey("resolution_preset")
        val dpi = intPreferencesKey("virtual_display_dpi")
        store.edit {
            it[preset] = "720P"
            it[dpi] = 999
        }
        val before = store.data.first()
        assertEquals(VirtualDisplayConfigRepository.Display(720, 1280, 480), repository.display())
        assertEquals(before, store.data.first())
        store.edit {
            it[intPreferencesKey("virtual_display_width")] = 800
            it[intPreferencesKey("virtual_display_height")] = 1408
            it[dpi] = 320
        }
        assertEquals(VirtualDisplayConfigRepository.Display(800, 1408, 320), repository.display())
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
