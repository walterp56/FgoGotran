package com.fgogotran.storylibrary

import com.fgogotran.ui.component.StoryAction
import com.fgogotran.ui.component.busy
import com.fgogotran.ui.component.displayState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoryChapterStateTest {
    private val chapter = StoryCatalogChapter(
        chapterId = "event-80646", available = true, dbUrl = "fixture", dbSha256 = "a".repeat(64),
        dbSize = 42, contentVersion = "2026.12.19.1", status = "progressing",
        translatedThrough = StoryChapterTitles(tw = "第三節")
    )
    private val saved = StoryPackProgress("2026.12.18.1", "progressing", StoryChapterTitles(tw = "第二節"))

    @Test fun newerVersionKeepsLocalRangeAndOffersUpdate() {
        val state = chapter.displayState(true, true, true, saved.contentVersion)
        assertTrue(state.applied)
        assertEquals(StoryAction.UPDATE, state.primary)
        assertFalse(state.offerRedownload)
        assertEquals(saved, StoryCatalogRules.activeProgress(chapter, saved.contentVersion, saved))
        assertTrue(chapter.copy(translatedThrough = saved.translatedThrough)
            .displayState(true, true, true, saved.contentVersion).updateAvailable)
    }

    @Test fun disabledSelectionDoesNotClaimItIsApplied() {
        val state = chapter.displayState(true, false, true, chapter.contentVersion)
        assertTrue(state.selected)
        assertFalse(state.applied)
        assertNull(state.primary)
        assertTrue(state.offerRedownload)
        assertFalse(state.updateAvailable)
    }

    @Test fun olderUnselectedPackOffersBothActionsEvenWithoutSavedRange() {
        for (local in listOf(saved.contentVersion, null, "")) {
            val state = chapter.displayState(false, true, true, local)
            assertTrue(state.offerLocalCopy)
            assertEquals(StoryAction.UPDATE, state.primary)
            assertFalse(state.applied)
        }
    }

    @Test fun currentDownloadIsAppliedLocallyWithoutForcingAnUpdate() {
        val state = chapter.displayState(false, true, true, chapter.contentVersion)
        assertEquals(StoryAction.APPLY, state.primary)
        assertFalse(state.offerLocalCopy)
        assertFalse(state.updateAvailable)
        assertTrue(state.offerRedownload)
    }

    @Test fun downloadableAndUnavailablePacksHaveDistinctActions() {
        assertEquals(StoryAction.DOWNLOAD, chapter.displayState(false, false, false, null).primary)
        val unavailable = chapter.copy(available = false)
        assertNull(unavailable.displayState(false, false, false, null).primary)
        assertNull(unavailable.displayState(true, true, true, saved.contentVersion).primary)
        assertEquals(StoryAction.APPLY, unavailable.displayState(false, false, true, saved.contentVersion).primary)
    }

    @Test fun blockOtherDownloadsDuringAllThreeInstallPhases() {
        val busy = StoryInstallPhase.entries.filter { StoryInstallUiState(phase = it).busy }
        assertEquals(listOf(StoryInstallPhase.DOWNLOADING, StoryInstallPhase.VERIFYING, StoryInstallPhase.INSTALLING), busy)
    }
}
