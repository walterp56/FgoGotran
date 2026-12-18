package com.fgogotran.ui.overlay

import androidx.annotation.StringRes
import com.fgogotran.R
import com.fgogotran.translation.TranslationMode

internal enum class ArcMenuAction(
    @StringRes val label: Int,
    val icon: FloatingActionIcon?,
    val storyMode: TranslationMode? = null
) {
    LOG(R.string.menu_log, FloatingActionIcon.HISTORY_LIST),
    CROP(R.string.menu_area, FloatingActionIcon.CROP),
    MANUAL(R.string.menu_manual, FloatingActionIcon.GO, TranslationMode.MANUAL),
    SEMI(R.string.menu_semi, FloatingActionIcon.SEMI, TranslationMode.SEMI_AUTO),
    AUTO(R.string.menu_auto, FloatingActionIcon.AUTO, TranslationMode.AUTO),
    BATTLE(R.string.menu_battle, FloatingActionIcon.BATTLE),
    SUMMON(R.string.menu_dialogue_subtitles, FloatingActionIcon.DIALOGUE),
    LIVE(R.string.menu_live, null),
    STOP(R.string.menu_close, FloatingActionIcon.CLOSE_CIRCLE);

    val isMode get() = storyMode != null || this == BATTLE || this == SUMMON

    companion object {
        fun story(mode: TranslationMode) = entries.single { it.storyMode == mode }

        fun pages(capacity: Int, mode: TranslationMode, japaneseServer: Boolean): List<List<ArcMenuAction>> {
            val recent = story(mode)
            val alternatives = entries.filter { it.storyMode != null && it != recent }
            // Keep the story return and both subtitle choices together before fitting tools.
            val first: List<ArcMenuAction>
            val more: List<ArcMenuAction>
            if (japaneseServer) {
                val modes = listOf(recent, BATTLE, SUMMON)
                val tools = listOf(LOG, CROP)
                val toolCount = (capacity - modes.size).coerceIn(0, tools.size)
                first = tools.take(toolCount) + modes.take(capacity)
                more = modes.drop(capacity) + alternatives + LIVE + tools.drop(toolCount) + STOP
            } else {
                first = listOf(recent, LIVE)
                more = alternatives + STOP
            }
            val actions = first + more
            return ArcMenuGeometry.pageIndices(capacity, listOf(first.size, more.size))
                .map { page -> page.map(actions::get) }
        }
    }
}
