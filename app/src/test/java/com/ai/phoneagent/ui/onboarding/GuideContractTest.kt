package com.ai.phoneagent.ui.onboarding

import com.ai.phoneagent.automation.FeedbackPart
import com.ai.phoneagent.automation.GuideAction
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuideHistory
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.automation.GuideRelease
import com.ai.phoneagent.automation.TaskPalette
import com.ai.phoneagent.updates.ReleaseEntry
import com.ai.phoneagent.viewmodel.UpdateHistoryUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideContractTest {
    private val palette = TaskPalette(1, 2, 3, 4, 5, 6, 18.0, 20.0, 12.0)
    private fun frame(page: GuidePage, firstRun: Boolean = true) = GuideFrame(1, page, palette, firstRun)

    @Test fun consentAndFeedbackAreBoundToTheirOwnExplicitConfirmations() {
        val accept = GuideAction(GuideCommand.ACCEPT, flag = true)
        val export = GuideAction(GuideCommand.EXPORT_FEEDBACK, flag = true)
        for (page in GuidePage.entries) {
            assertEquals(page == GuidePage.AGREEMENT, frame(page).validArguments(accept))
            assertEquals(page == GuidePage.FEEDBACK, frame(page).validArguments(export))
            assertFalse(frame(page, firstRun = false).validArguments(accept))
            assertFalse(frame(page).validArguments(accept.copy(flag = false)))
            assertFalse(frame(page).validArguments(accept.copy(flag = null)))
            assertFalse(frame(page).validArguments(export.copy(flag = false)))
            assertFalse(frame(page).validArguments(export.copy(item = 0)))
            assertFalse(frame(page).validArguments(GuideAction(GuideCommand.BACK, flag = true)))
        }
    }

    @Test fun previewsHaveAClosedSetOfSectionsAndCannotAuthorizeAnExport() {
        val root = frame(GuidePage.FEEDBACK)
        val detail = frame(GuidePage.FEEDBACK_DETAIL)
        for (part in FeedbackPart.entries) {
            val action = GuideAction(GuideCommand.PREVIEW_FEEDBACK, part = part)
            assertTrue(root.validArguments(action))
            assertFalse(root.validArguments(action.copy(part = null)))
            assertFalse(root.validArguments(action.copy(flag = true)))
            assertFalse(root.validArguments(action.copy(source = 1)))
            assertFalse(root.validArguments(action.copy(item = 1)))
            assertFalse(root.validArguments(action.copy(command = GuideCommand.EXPORT_FEEDBACK, flag = true)))
            assertFalse(frame(GuidePage.ABOUT).validArguments(action))
            assertFalse(detail.validArguments(action))
            assertFalse(detail.validArguments(GuideAction(GuideCommand.EXPORT_FEEDBACK, flag = true)))
        }
    }

    @Test fun downloadsRejectOverflowingIndicesAndCannotGuessAnEntryOrMirror() {
        val release = GuideRelease("v1", "Aries", "2026", false, listOf("direct", "mirror"))
        val history = frame(GuidePage.HISTORY).copy(
            history = GuideHistory(listOf(release), loading = false, includePrerelease = false, hasMore = false),
        )
        val detail = frame(GuidePage.RELEASE).copy(release = release)
        val pick = GuideAction(GuideCommand.DOWNLOAD, item = 0, source = 1)
        assertTrue(history.validArguments(pick))
        assertFalse(detail.validArguments(pick))
        assertTrue(detail.validArguments(pick.copy(item = null)))
        assertTrue(history.validArguments(GuideAction(GuideCommand.NOTES, item = 0)))
        assertFalse(history.validArguments(GuideAction(GuideCommand.NOTES, item = 0, source = 0)))
        for (bad in listOf(null, -1L, 2L, 1L shl 32, Long.MAX_VALUE)) {
            assertFalse(history.validArguments(pick.copy(item = bad)))
            assertFalse(history.validArguments(pick.copy(source = bad)))
        }
        val oneSource = detail.copy(release = release.copy(sources = listOf("direct")))
        assertFalse(oneSource.validArguments(pick.copy(item = null, source = 0)))
        assertTrue(oneSource.validArguments(GuideAction(GuideCommand.DOWNLOAD)))
    }

    @Test fun aPageOfPreviewsCanBeFilteredWithoutLosingPaginationOrLoadedReleases() {
        val preview = ReleaseEntry("v1-rc", "1", "Aries", "2026", true, "", "", null, null)
        val initial = UpdateHistoryUiState(releases = listOf(preview))
        assertTrue(initial.visible.isEmpty())
        assertTrue(initial.hasMore)
        assertEquals(listOf(preview), initial.copy(includePrerelease = true).visible)
        val stable = preview.copy(versionTag = "v1", isPrerelease = false)
        val loaded = initial.copy(releases = initial.releases + stable)
        assertEquals(listOf(stable), loaded.visible)
        assertEquals(listOf(preview, stable), loaded.copy(includePrerelease = true).visible)
    }
}
