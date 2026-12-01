package com.fgogotran.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fgogotran.R
import com.fgogotran.storylibrary.StoryAnnouncement
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryInstallPhase
import com.fgogotran.storylibrary.StoryInstallUiState
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import com.fgogotran.ui.theme.LocalFgoDarkTheme

/**
 * "Current chapter" summary at the top of the story library.
 *
 * With no active chapter it turns into the onboarding card that points at the catalogue.
 */
@Composable
fun StoryActiveChapterHero(
    chapter: StoryCatalogChapter?,
    title: String,
    statusText: String,
    statusColor: Color,
    enabled: Boolean,
    onChangeChapter: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val dark = LocalFgoDarkTheme.current
    val shape = RoundedCornerShape(18.dp)
    val background = if (dark) {
        Brush.linearGradient(
            listOf(Color(0xFF1D2A38), Color(0xFF1E1E1E), Color(0xFF241D2C))
        )
    } else {
        Brush.linearGradient(
            listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.surface)
        )
    }
    val borderColor = if (dark) Color(0x2E90CAF9) else MaterialTheme.colorScheme.outlineVariant

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .padding(14.dp)
    ) {
        if (chapter == null && title.isBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.story_library_no_chapter),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = stringResource(R.string.story_library_no_chapter_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onChangeChapter,
                    shape = FgoUiStyle.buttonShape
                ) { Text(stringResource(R.string.story_library_browse_chapters)) }
            }
            return@Box
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (enabled) FgoUiColors.success else MaterialTheme.colorScheme.onSurfaceVariant)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = stringResource(R.string.story_library_active_chapter_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                HeroPill(
                    text = stringResource(
                        if (enabled) R.string.story_library_enabled_badge
                        else R.string.story_library_disabled_badge
                    ),
                    color = if (enabled) FgoUiColors.success else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val japaneseTitle = chapter?.titles?.jp.orEmpty()
            if (japaneseTitle.isNotBlank() && japaneseTitle != title) {
                Text(
                    text = japaneseTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.story_library_switch_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Switch(checked = enabled, onCheckedChange = onToggleEnabled)
            }
        }
    }
}

@Composable
private fun HeroPill(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = CircleShape,
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

/**
 * One-line announcement strip; tapping expands the full board inline.
 */
@Composable
fun StoryAnnouncementStrip(
    announcements: List<StoryAnnouncement>,
    languageTag: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (announcements.isEmpty()) return
    val latest = announcements.first()

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = FgoUiColors.cardColors(),
        border = FgoUiStyle.cardBorder
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.primary)
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    text = stringResource(R.string.story_library_announcements),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = latest.title.forLanguage(languageTag),
                    style = MaterialTheme.typography.bodySmall,
                    color = announcementColor(latest.level),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = latest.displayDate,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (expanded) "▴" else "▾",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    announcements.forEachIndexed { index, item ->
                        if (index > 0) HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = item.title.forLanguage(languageTag),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = announcementColor(item.level),
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = item.displayDate,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = item.body.forLanguage(languageTag),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun announcementColor(level: String): Color = when (level) {
    "warning" -> MaterialTheme.colorScheme.error
    "success" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurface
}

/**
 * Catalogue card: emblem, title, status and the one primary action for that chapter.
 */
@Composable
fun StoryChapterCard(
    chapter: StoryCatalogChapter,
    title: String,
    categoryLabel: String,
    statusText: String,
    statusColor: Color,
    installed: Boolean,
    active: Boolean,
    upToDate: Boolean,
    install: StoryInstallUiState,
    onOpenDetail: () -> Unit,
    onDownload: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val busy = install.chapterId == chapter.chapterId && when (install.phase) {
        StoryInstallPhase.DOWNLOADING,
        StoryInstallPhase.VERIFYING,
        StoryInstallPhase.INSTALLING -> true
        else -> false
    }
    val failed = install.chapterId == chapter.chapterId &&
        install.phase == StoryInstallPhase.FAILED
    val downloadable = StoryCatalogRules.isDownloadable(chapter)
    val newest = StoryCatalogRules.isNewest(chapter)
    var menuOpen by remember { mutableStateOf(false) }

    val meta = buildAnnotatedString {
        append(categoryLabel)
        append(" · ")
        withStyle(SpanStyle(color = statusColor)) { append(statusText) }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(16.dp),
        colors = FgoUiColors.cardColors(),
        border = if (active) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
        } else {
            FgoUiStyle.cardBorder
        }
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StoryEmblem(chapter = chapter, title = title)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (newest) {
                            StoryBadge(
                                text = stringResource(R.string.story_library_badge_newest),
                                color = MaterialTheme.colorScheme.onTertiary,
                                container = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        if (installed && !active) {
                            StoryBadge(
                                text = stringResource(R.string.story_library_downloaded_badge),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                container = Color.Transparent,
                                border = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                        }
                    }
                    if (chapter.titles.jp.isNotBlank() && chapter.titles.jp != title) {
                        Text(
                            text = chapter.titles.jp,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                        Text(
                            text = "⋮",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 15.sp
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.story_library_detail)) },
                            onClick = {
                                menuOpen = false
                                onOpenDetail()
                            }
                        )
                        if (installed) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.story_library_download)) },
                                onClick = {
                                    menuOpen = false
                                    onDownload()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.story_library_remove),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }
            }

            if (busy) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    StoryProgressBar(installFraction(install))
                    Text(
                        text = installPhaseText(install),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (failed) {
                Text(
                    text = stringResource(R.string.story_library_error, install.error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    busy -> {
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            colors = FgoUiColors.textButtonColors(),
                            onClick = onCancel
                        ) { Text(stringResource(R.string.story_library_cancel)) }
                    }
                    failed -> {
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = onDownload,
                            shape = FgoUiStyle.buttonShape
                        ) { Text(stringResource(R.string.story_library_retry)) }
                    }
                    active && upToDate -> {
                        Text(
                            text = "✓ " + stringResource(R.string.story_library_applied_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = FgoUiColors.success
                        )
                        Spacer(Modifier.weight(1f))
                    }
                    installed && !active -> {
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = onApply,
                            shape = FgoUiStyle.buttonShape
                        ) { Text(stringResource(R.string.story_library_apply)) }
                    }
                    active -> {
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = onDownload,
                            shape = FgoUiStyle.buttonShape
                        ) { Text(stringResource(R.string.story_library_update)) }
                    }
                    downloadable -> {
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = onDownload,
                            shape = FgoUiStyle.buttonShape
                        ) { Text(stringResource(R.string.story_library_download)) }
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.story_library_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryBadge(
    text: String,
    color: Color,
    container: Color,
    border: Color? = null
) {
    Surface(
        color = container,
        shape = RoundedCornerShape(4.dp),
        border = border?.let { BorderStroke(1.dp, it) }
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
internal fun StoryProgressBar(progress: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}

internal fun installFraction(install: StoryInstallUiState): Float {
    if (install.totalBytes <= 0L) return 0f
    return (install.bytesRead.toDouble() / install.totalBytes.toDouble()).toFloat()
}

@Composable
internal fun installPhaseText(install: StoryInstallUiState): String = when (install.phase) {
    StoryInstallPhase.DOWNLOADING ->
        stringResource(R.string.story_library_downloading, (installFraction(install) * 100).toInt())
    StoryInstallPhase.VERIFYING -> stringResource(R.string.story_library_verifying)
    StoryInstallPhase.INSTALLING -> stringResource(R.string.story_library_installing)
    else -> ""
}
