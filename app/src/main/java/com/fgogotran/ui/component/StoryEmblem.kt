package com.fgogotran.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fgogotran.R
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryChapterCategory

/**
 * The coloured chapter thumbnail used by the story library.
 *
 * It is generated from the catalog category: no artwork is shipped or downloaded.
 * Main story is blue, events purple, interludes gold; the glyph is localized.
 */
@Composable
fun StoryEmblem(
    chapter: StoryCatalogChapter,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp
) {
    val colors = storyCategoryColors(StoryCatalogRules.category(chapter))
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(Brush.linearGradient(colors)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = storyCategoryEmblemLabel(StoryCatalogRules.category(chapter)),
            color = Color(0xFFEAF2FB),
            fontSize = (size.value * 0.40f).sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
internal fun storyCategoryEmblemLabel(category: StoryChapterCategory?): String = when (category) {
    StoryChapterCategory.MAIN_STORY -> stringResource(R.string.story_library_emblem_main)
    StoryChapterCategory.EVENTS -> stringResource(R.string.story_library_emblem_event)
    StoryChapterCategory.INTERLUDES -> stringResource(R.string.story_library_emblem_interlude)
    StoryChapterCategory.VALENTINE -> stringResource(R.string.story_library_emblem_valentine)
    null -> stringResource(R.string.story_library_emblem_other)
}

internal fun storyCategoryColors(category: StoryChapterCategory?): List<Color> = when (category) {
    StoryChapterCategory.MAIN_STORY -> listOf(Color(0xFF27435F), Color(0xFF3A6A99))
    StoryChapterCategory.EVENTS -> listOf(Color(0xFF3D2C52), Color(0xFF6A4A8F))
    StoryChapterCategory.INTERLUDES -> listOf(Color(0xFF4A3A20), Color(0xFF8A6A2A))
    StoryChapterCategory.VALENTINE -> listOf(Color(0xFF5A2433), Color(0xFF9A3F57))
    null -> listOf(Color(0xFF2A2A2E), Color(0xFF45454C))
}
