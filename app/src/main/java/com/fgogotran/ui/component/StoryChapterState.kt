package com.fgogotran.ui.component

import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryInstallPhase
import com.fgogotran.storylibrary.StoryInstallUiState

internal enum class StoryAction { DOWNLOAD, UPDATE, APPLY }

/** Selection persists while the library is off. A download always applies the new pack. */
internal data class StoryChapterState(
    val selected: Boolean,
    val enabled: Boolean,
    val installed: Boolean,
    val upToDate: Boolean,
    val downloadable: Boolean
) {
    val applied get() = selected && enabled
    val updateAvailable get() = (installed || selected) && !upToDate && downloadable
    val primary: StoryAction? get() = when {
        updateAvailable -> StoryAction.UPDATE
        selected -> null
        installed -> StoryAction.APPLY
        downloadable -> StoryAction.DOWNLOAD
        else -> null
    }
    val offerLocalCopy get() = installed && !selected && updateAvailable
    val offerRedownload get() = installed && downloadable && upToDate
}

internal fun StoryCatalogChapter.displayState(
    selected: Boolean,
    enabled: Boolean,
    installed: Boolean,
    localVersion: String?
) = StoryChapterState(
    selected = selected,
    enabled = enabled,
    installed = installed,
    upToDate = !localVersion.isNullOrBlank() && localVersion == contentVersion,
    downloadable = StoryCatalogRules.isDownloadable(this)
)

internal val StoryInstallUiState.busy: Boolean
    get() = when (phase) {
        StoryInstallPhase.DOWNLOADING, StoryInstallPhase.VERIFYING, StoryInstallPhase.INSTALLING -> true
        else -> false
    }
