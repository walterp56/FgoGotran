package com.fgogotran.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fgogotran.R
import com.fgogotran.ui.theme.FgoUiColors

/**
 * Story-library settings as a bottom sheet: the switches live here instead of
 * pushing the chapter catalogue down the page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorySettingsSheet(
    apiFallback: Boolean,
    apiReady: Boolean,
    hasChapter: Boolean,
    libraryEnabled: Boolean,
    onApiFallbackChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = stringResource(R.string.story_library_settings),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            val hint = when {
                !hasChapter -> R.string.story_library_api_needs_chapter
                !apiReady -> R.string.story_library_api_needs_config
                !libraryEnabled -> R.string.story_library_api_paused
                else -> null
            }
            SettingRow(
                checked = apiFallback,
                switchEnabled = hasChapter && apiReady,
                hint = hint?.let { stringResource(it) },
                apiReady = apiReady,
                onChange = onApiFallbackChange
            )
        }
    }
}

@Composable
private fun SettingRow(
    checked: Boolean,
    switchEnabled: Boolean,
    hint: String?,
    apiReady: Boolean,
    onChange: (Boolean) -> Unit
) {
    val title = stringResource(R.string.story_library_api_fallback_title)
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                enabled = switchEnabled,
                modifier = Modifier.semantics { contentDescription = title }
            )
        }
        Text(
            text = stringResource(if (apiReady) R.string.story_library_api_ready else R.string.story_library_api_not_ready),
            color = if (apiReady) FgoUiColors.success else FgoUiColors.warning,
            style = MaterialTheme.typography.labelLarge
        )
        if (hint != null) {
            Text(text = hint, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = stringResource(R.string.story_library_api_fallback_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
