package com.fgogotran.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fgogotran.R
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryInstallPhase
import com.fgogotran.storylibrary.StoryInstallUiState
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle

/**
 * Chapter details as a bottom sheet: status, size/version/entries, and the install action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoryChapterDetailSheet(
    chapter: StoryCatalogChapter,
    title: String,
    categoryLabel: String,
    statusText: String,
    statusColor: Color,
    done: Boolean,
    installed: Boolean,
    active: Boolean,
    upToDate: Boolean,
    install: StoryInstallUiState,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val busy = install.chapterId == chapter.chapterId && when (install.phase) {
        StoryInstallPhase.DOWNLOADING,
        StoryInstallPhase.VERIFYING,
        StoryInstallPhase.INSTALLING -> true
        else -> false
    }
    val failed = install.chapterId == chapter.chapterId &&
        install.phase == StoryInstallPhase.FAILED
    val downloadable = StoryCatalogRules.isDownloadable(chapter)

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
                colors = FgoUiColors.cardColors(),
                border = FgoUiStyle.cardBorder
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.story_library_translation_status),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = (if (done) "✓ " else "") + statusText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor
                    )
                    Text(
                        text = if (done) {
                            stringResource(R.string.story_library_translation_finished_note)
                        } else {
                            stringResource(R.string.story_library_translation_progressing_note)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            InfoCell(
                label = stringResource(R.string.story_library_current_status),
                value = when {
                    active -> stringResource(R.string.story_library_status_applied)
                    installed -> stringResource(R.string.story_library_status_downloaded)
                    else -> stringResource(R.string.story_library_status_not_downloaded)
                }
            )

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
            } else if (failed) {
                Text(
                    text = stringResource(R.string.story_library_error, install.error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Button(
                    onClick = onDownload,
                    shape = FgoUiStyle.buttonShape
                ) { Text(stringResource(R.string.story_library_retry)) }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when {
                        active && upToDate -> {
                            Text(
                                text = "✓ " + stringResource(R.string.story_library_applied_badge),
                                style = MaterialTheme.typography.labelLarge,
                                color = FgoUiColors.success
                            )
                            Spacer(Modifier.weight(1f))
                        }
                        active -> {
                            Button(
                                onClick = onDownload,
                                shape = FgoUiStyle.buttonShape,
                                modifier = Modifier.weight(1f)
                            ) { Text(stringResource(R.string.story_library_update)) }
                        }
                        installed -> {
                            Button(
                                onClick = onApply,
                                shape = FgoUiStyle.buttonShape,
                                modifier = Modifier.weight(1f)
                            ) { Text(stringResource(R.string.story_library_apply)) }
                        }
                        downloadable -> {
                            Button(
                                onClick = onDownload,
                                shape = FgoUiStyle.buttonShape,
                                modifier = Modifier.weight(1f)
                            ) { Text(stringResource(R.string.story_library_download_apply)) }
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
                    if (installed) {
                        OutlinedButton(
                            onClick = onDelete,
                            shape = FgoUiStyle.buttonShape,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
                            ),
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) { Text(stringResource(R.string.story_library_remove)) }
                    }
                }
                if (installed && downloadable && (!active || upToDate)) {
                    TextButton(
                        modifier = Modifier.align(Alignment.End),
                        colors = FgoUiColors.textButtonColors(),
                        onClick = onDownload
                    ) { Text(stringResource(R.string.story_library_redownload_apply)) }
                }
            }
        }
    }
}

@Composable
private fun InfoCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
