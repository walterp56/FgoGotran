package com.fgogotran.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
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
internal fun StoryActiveChapterHero(
    chapter: StoryCatalogChapter?,
    title: String,
    statusText: String,
    statusColor: Color,
    latestText: String?,
    latestColor: Color,
    enabled: Boolean,
    install: StoryInstallUiState,
    onChangeChapter: () -> Unit,
    onOpenDetail: () -> Unit,
    onUpdate: () -> Unit,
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
    val details = stringResource(R.string.story_library_details)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .then(if (chapter != null) Modifier.clickable(onClickLabel = details, onClick = onOpenDetail) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (chapter == null && title.isBlank()) {
            Text(stringResource(R.string.story_library_no_chapter), style = MaterialTheme.typography.titleMedium)
            Text(
                text = stringResource(R.string.story_library_no_chapter_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onChangeChapter, shape = FgoUiStyle.buttonShape) {
                Text(stringResource(R.string.story_library_browse_chapters))
            }
            return@Column
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(7.dp).clip(CircleShape)
                    .background(if (enabled) FgoUiColors.success else MaterialTheme.colorScheme.onSurfaceVariant)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(
                    if (enabled) R.string.story_library_active_chapter_label else R.string.story_library_paused
                ),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val switchLabel = stringResource(R.string.story_library_switch_title)
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.semantics { contentDescription = switchLabel }
            )
        }
        Text(text = title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        val japaneseTitle = chapter?.titles?.jp.orEmpty()
        if (japaneseTitle.isNotBlank() && japaneseTitle != title) {
            Text(
                text = japaneseTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (latestText != null && chapter != null) {
            if (statusText == latestText && statusText.isNotBlank()) {
                StatusRow(stringResource(R.string.story_library_updated_badge), statusText, statusColor)
            } else {
                StatusRow(
                    stringResource(R.string.story_library_installed_version),
                    statusText.ifBlank { stringResource(R.string.story_library_local_unknown) },
                    statusColor
                )
                StatusRow(stringResource(R.string.story_library_latest_version), latestText, latestColor)
            }
            if (install.busy && install.chapterId == chapter.chapterId) {
                StoryProgressBar(installFraction(install))
                Text(installPhaseText(install), style = MaterialTheme.typography.bodySmall)
            } else {
                val failed = install.chapterId == chapter.chapterId && install.phase == StoryInstallPhase.FAILED
                if (failed) InstallError(install)
                Button(
                    onClick = onUpdate,
                    enabled = !install.busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = FgoUiStyle.buttonShape
                ) {
                    Text(stringResource(if (failed) R.string.story_library_retry else R.string.story_library_update_apply))
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = statusText,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = statusColor
                )
                if (chapter != null) {
                    Text(
                        text = "$details ›",
                        style = MaterialTheme.typography.labelLarge,
                        color = FgoUiColors.blueText,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }
    }
}

/**
 * Announcement summary; tapping expands the full board inline.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val toggleLabel = stringResource(
        if (expanded) R.string.story_library_collapse_announcements else R.string.story_library_expand_announcements
    )
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = FgoUiColors.cardColors(),
        border = libraryBorder()
    ) {
        Column {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .clickable(onClickLabel = toggleLabel, onClick = onToggleExpanded)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.align(Alignment.CenterVertically),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.width(3.dp).height(16.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Text(
                            text = stringResource(R.string.story_library_announcements),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                    Text(
                        text = latest.displayDate + if (expanded) "  ▴" else "  ▾",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                if (!expanded) {
                    Text(
                        text = latest.title.forLanguage(languageTag),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineBreak = LineBreak.Heading),
                        color = announcementColor(latest.level),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    announcements.forEachIndexed { index, item ->
                        if (index > 0) HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (index > 0) {
                                Text(
                                    text = item.displayDate,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = item.title.forLanguage(languageTag),
                                style = MaterialTheme.typography.titleSmall.copy(lineBreak = LineBreak.Heading),
                                color = announcementColor(item.level)
                            )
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryChapterCard(
    chapter: StoryCatalogChapter,
    title: String,
    categoryLabel: String,
    statusText: String,
    statusColor: Color,
    state: StoryChapterState,
    install: StoryInstallUiState,
    onOpenDetail: () -> Unit,
    onDownload: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val busy = install.chapterId == chapter.chapterId && install.busy
    val failed = install.chapterId == chapter.chapterId && install.phase == StoryInstallPhase.FAILED
    val meta = buildAnnotatedString {
        if (categoryLabel.isNotBlank()) append("$categoryLabel · ")
        withStyle(SpanStyle(color = statusColor)) { append(statusText) }
    }
    Card(
        modifier = modifier.fillMaxWidth().clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(16.dp),
        colors = FgoUiColors.cardColors(),
        border = if (state.selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
        } else {
            libraryBorder()
        }
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StoryEmblem(chapter = chapter)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(text = title, style = MaterialTheme.typography.titleSmall.copy(lineBreak = LineBreak.Heading), fontWeight = FontWeight.SemiBold)
                    if (chapter.titles.jp.isNotBlank() && chapter.titles.jp != title) {
                        Text(
                            text = chapter.titles.jp,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (busy) {
                StoryProgressBar(installFraction(install))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = installPhaseText(install),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = FgoUiColors.blueText
                    )
                    TextButton(colors = FgoUiColors.textButtonColors(), onClick = onCancel) {
                        Text(stringResource(R.string.story_library_cancel))
                    }
                }
            } else {
                if (failed) InstallError(install)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (StoryCatalogRules.isNewest(chapter)) {
                            StoryBadge(
                                text = stringResource(R.string.story_library_badge_newest),
                                color = MaterialTheme.colorScheme.onTertiary,
                                container = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        if (state.installed && !state.selected) {
                            StoryBadge(
                                text = stringResource(R.string.story_library_downloaded_badge),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                container = Color.Transparent,
                                border = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    when {
                        state.primary != null || failed -> ChapterActionButton(
                            state, failed, !install.busy, onApply, onDownload
                        )
                        state.selected -> Text(
                            text = selectedChapterLabel(state, compact = true),
                            color = if (state.applied) FgoUiColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge
                        )
                        else -> Text(
                            text = stringResource(R.string.story_library_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (state.offerLocalCopy) {
                    LocalCopyButton(!install.busy, onApply, Modifier.align(Alignment.End))
                }
            }
        }
    }
}

@Composable
internal fun selectedChapterLabel(state: StoryChapterState, compact: Boolean): String =
    if (state.applied) {
        "✓ " + stringResource(if (compact) R.string.story_library_applied_badge else R.string.story_library_status_applied)
    } else {
        stringResource(R.string.story_library_selected_off)
    }

@Composable
internal fun ChapterActionButton(
    state: StoryChapterState,
    failed: Boolean,
    enabled: Boolean,
    onApply: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val action = state.primary
    val label = when {
        failed -> R.string.story_library_retry
        action == StoryAction.UPDATE -> R.string.story_library_update_apply
        action == StoryAction.DOWNLOAD -> R.string.story_library_download_apply
        action == StoryAction.APPLY -> R.string.story_library_apply
        else -> return
    }
    Button(
        modifier = modifier,
        enabled = enabled,
        onClick = if (!failed && action == StoryAction.APPLY) onApply else onDownload,
        shape = FgoUiStyle.buttonShape
    ) {
        Text(stringResource(label), textAlign = TextAlign.Center)
    }
}

@Composable
internal fun LocalCopyButton(enabled: Boolean, onApply: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        modifier = modifier,
        enabled = enabled,
        onClick = onApply,
        colors = FgoUiColors.textButtonColors()
    ) {
        Text(stringResource(R.string.story_library_apply_local), textAlign = TextAlign.Center)
    }
}

@Composable
internal fun InstallError(install: StoryInstallUiState) {
    Text(
        text = stringResource(R.string.story_library_error, install.error),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun libraryBorder() = BorderStroke(
    1.dp, if (LocalFgoDarkTheme.current) Color(0xFF505050) else MaterialTheme.colorScheme.outlineVariant
)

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
            style = MaterialTheme.typography.labelSmall,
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
