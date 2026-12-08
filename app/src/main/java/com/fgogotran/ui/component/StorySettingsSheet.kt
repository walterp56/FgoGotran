package com.fgogotran.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fgogotran.R
import com.fgogotran.ui.theme.FgoUiColors

/**
 * Story-library settings as a bottom sheet: the four switches live here instead of
 * pushing the chapter catalogue down the page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorySettingsSheet(
    enabled: Boolean,
    fuzzyEnabled: Boolean,
    apiFallback: Boolean,
    apiReady: Boolean,
    hasChapter: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onFuzzyChange: (Boolean) -> Unit,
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
            Text(
                text = stringResource(R.string.story_library_settings_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 3.dp, bottom = 6.dp)
            )

            SettingRow(
                symbol = "◉",
                title = stringResource(R.string.story_library_switch_title),
                summary = stringResource(R.string.story_library_switch_summary),
                checked = enabled,
                switchEnabled = hasChapter,
                onChange = onEnabledChange
            )
            HorizontalDivider()
            SettingRow(
                symbol = "⌕",
                title = stringResource(R.string.story_library_ocr_title),
                summary = stringResource(R.string.story_library_ocr_summary),
                checked = fuzzyEnabled,
                switchEnabled = hasChapter,
                onChange = onFuzzyChange
            )
            HorizontalDivider()
            SettingRow(
                symbol = "↺",
                title = stringResource(R.string.story_library_api_fallback_title),
                summary = stringResource(R.string.story_library_api_fallback_summary),
                checked = apiFallback,
                switchEnabled = hasChapter && apiReady,
                status = if (apiReady) {
                    stringResource(R.string.story_library_api_ready) to FgoUiColors.success
                } else {
                    stringResource(R.string.story_library_api_not_ready) to FgoUiColors.warning
                },
                onChange = onApiFallbackChange
            )
        }
    }
}

@Composable
private fun SettingRow(
    symbol: String,
    title: String,
    summary: String,
    checked: Boolean,
    switchEnabled: Boolean,
    status: Pair<String, Color>? = null,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .border(
                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                    RoundedCornerShape(9.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 12.8.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f, fill = false)
                )
                status?.let { (text, color) ->
                    Surface(
                        color = color.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(99.dp),
                        border = BorderStroke(1.dp, color.copy(alpha = 0.3f))
                    ) {
                        Text(
                            text = text,
                            color = color,
                            fontSize = 9.5.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 15.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(2.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = switchEnabled
        )
    }
}
