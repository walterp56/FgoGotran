package com.fgogotran.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fgogotran.R
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryInstallPhase
import com.fgogotran.storylibrary.StoryInstallUiState
import com.fgogotran.storylibrary.StoryTranslationStatus
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import com.fgogotran.ui.theme.LocalFgoDarkTheme

/** Translation coverage, local installation state and actions for one chapter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryChapterDetailSheet(
    chapter: StoryCatalogChapter,
    title: String,
    categoryLabel: String,
    statusText: String,
    statusColor: Color,
    status: StoryTranslationStatus,
    installedStatus: String?,
    state: StoryChapterState,
    install: StoryInstallUiState,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val busy = install.chapterId == chapter.chapterId && install.busy
    val failed = install.chapterId == chapter.chapterId &&
        install.phase == StoryInstallPhase.FAILED
    val compareVersions = state.updateAvailable
    val dark = LocalFgoDarkTheme.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StoryEmblem(chapter = chapter, size = 54.dp)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (chapter.titles.jp.isNotBlank() && chapter.titles.jp != title) {
                        Text(
                            text = chapter.titles.jp,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = categoryLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (dark) Color(0xFF292929) else MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                border = libraryBorder()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (compareVersions) {
                        StatusRow(
                            stringResource(R.string.story_library_installed_version),
                            installedStatus ?: stringResource(R.string.story_library_local_unknown)
                        )
                    }
                    StatusRow(
                        label = stringResource(
                            if (compareVersions) R.string.story_library_latest_version
                            else R.string.story_library_translation_status
                        ),
                        value = (if (status == StoryTranslationStatus.Finished) "✓ " else "") + statusText,
                        valueColor = statusColor,
                        note = when (status) {
                            StoryTranslationStatus.Finished -> stringResource(R.string.story_library_translation_finished_note)
                            StoryTranslationStatus.Translating -> stringResource(R.string.story_library_translation_progressing_note)
                            is StoryTranslationStatus.Through -> null
                        }
                    )
                    HorizontalDivider(
                        color = if (dark) Color(0xFF424242) else MaterialTheme.colorScheme.outlineVariant
                    )
                    StatusRow(
                        label = stringResource(R.string.story_library_current_status),
                        value = when {
                            state.selected -> selectedChapterLabel(state, compact = false)
                            state.installed -> stringResource(R.string.story_library_status_downloaded)
                            else -> stringResource(R.string.story_library_status_not_downloaded)
                        },
                        valueColor = if (state.applied) FgoUiColors.success else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (busy) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StoryProgressBar(installFraction(install))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = installPhaseText(install),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            colors = FgoUiColors.textButtonColors(),
                            onClick = onCancel
                        ) { Text(stringResource(R.string.story_library_cancel)) }
                    }
                }
            } else {
                if (failed) {
                    Text(
                        text = stringResource(R.string.story_library_error, install.error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                ChapterActionButton(
                    state, failed, !install.busy, onApply, onDownload, Modifier.fillMaxWidth()
                )
                if (state.offerLocalCopy) {
                    LocalCopyButton(!install.busy, onApply, Modifier.align(Alignment.CenterHorizontally))
                }
                if (!state.downloadable && !state.installed && !state.selected) {
                    Text(
                        text = stringResource(R.string.story_library_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!failed && state.offerRedownload) {
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        colors = FgoUiColors.outlinedButtonColors(),
                        shape = FgoUiStyle.buttonShape,
                        enabled = !install.busy,
                        onClick = onDownload
                    ) {
                        Text(stringResource(R.string.story_library_redownload_apply), textAlign = TextAlign.Center)
                    }
                }
                if (!failed && state.installed) {
                    TextButton(
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        onClick = onDelete
                    ) { Text(stringResource(R.string.story_library_remove)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatusRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    note: String? = null
) {
    Column(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Measure both texts at their natural width. Wrap the value below the label when needed.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                modifier = Modifier.align(Alignment.CenterVertically).padding(end = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                modifier = Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = valueColor
            )
        }
        if (note != null) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
