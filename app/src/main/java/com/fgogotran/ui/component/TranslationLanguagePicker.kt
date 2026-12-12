package com.fgogotran.ui.component

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle

private data class TargetLanguageOption(val locale: String, @StringRes val labelRes: Int)

private val targetLanguageOptions = listOf(
    TargetLanguageOption(SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED, R.string.settings_target_simplified),
    TargetLanguageOption(SettingsRepository.TARGET_LANGUAGE_TRADITIONAL, R.string.settings_target_traditional),
    TargetLanguageOption(SettingsRepository.TARGET_LANGUAGE_ENGLISH, R.string.settings_target_english)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationLanguagePicker(selectedLocale: String, onSelect: (String) -> Unit) {
    val normalizedLocale = SettingsRepository.normalizeTargetLanguage(selectedLocale)
    val currentOption = targetLanguageOptions.first { it.locale == normalizedLocale }
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            val density = LocalDensity.current
            val captionStyle = MaterialTheme.typography.labelMedium
            val captionColor = MaterialTheme.colorScheme.onSurfaceVariant
            val sourceStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.Medium)
            val sourceLabel = stringResource(R.string.settings_source_japanese)
            val arrowSize = 20.dp
            val targetStyle = sourceStyle.copy(fontWeight = FontWeight.SemiBold)
            val targetLabels = targetLanguageOptions.map { stringResource(it.labelRes) }
            val textMeasurer = rememberTextMeasurer(cacheSize = targetLanguageOptions.size * 2 + 2)
            val horizontalPadding = 6.dp
            val verticalPadding = 6.dp
            val iconSize = 18.dp
            val iconGap = 4.dp
            val buttonInsets = with(density) {
                horizontalPadding.roundToPx() * 2 + iconSize.roundToPx() + iconGap.roundToPx()
            }

            // Every selection gets the same button size, so it wraps at the same screen width.
            val widestLabel = targetLabels.maxOf { textMeasurer.measure(it, targetStyle).size.width }
            val targetWidth = with(density) { (widestLabel + buttonInsets).toDp() }
                .coerceAtLeast(48.dp)
                .coerceAtMost(maxWidth)
            // Use spare width around the arrow while keeping the compact spacing for long labels.
            val (languageGap, stacked) = with(density) {
                val sourceWidth = textMeasurer.measure(sourceLabel, sourceStyle).size.width
                val arrowWidth = arrowSize.roundToPx()
                val spareWidth = maxWidth.roundToPx() - sourceWidth - arrowWidth - targetWidth.roundToPx()
                val gap = ((spareWidth / 2).toDp() - 8.dp).coerceIn(6.dp, 28.dp)
                gap to (gap.roundToPx() * 2 > spareWidth)
            }
            val labelWidth = with(density) { (targetWidth.roundToPx() - buttonInsets).coerceAtLeast(1) }
            val targetTextHeight = with(density) {
                targetLabels.maxOf {
                    textMeasurer.measure(it, targetStyle, constraints = Constraints(maxWidth = labelWidth))
                        .size.height
                }.toDp()
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(languageGap, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                maxItemsInEachRow = if (stacked) 1 else 2
            ) {
                val sourceModifier = if (stacked) {
                    Modifier.width(targetWidth).padding(start = horizontalPadding)
                } else {
                    Modifier
                }
                Column(sourceModifier.align(Alignment.CenterVertically)) {
                    Text(
                        stringResource(R.string.home_translation_from),
                        style = captionStyle,
                        color = captionColor
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(languageGap),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            sourceLabel,
                            style = sourceStyle
                        )
                        if (!stacked) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(arrowSize),
                                tint = captionColor
                            )
                        }
                    }
                }
                Box(Modifier.align(Alignment.CenterVertically)) {
                    TextButton(
                        onClick = { expanded = true },
                        modifier = Modifier.width(targetWidth).heightIn(min = 48.dp),
                        // A pill clips the top-left caption when the target wraps to two lines.
                        shape = MaterialTheme.shapes.small,
                        colors = FgoUiColors.textButtonColors(),
                        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = verticalPadding)
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.home_translation_to),
                                style = captionStyle,
                                color = captionColor
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(currentOption.labelRes),
                                    modifier = Modifier.weight(1f).heightIn(min = targetTextHeight),
                                    style = targetStyle
                                )
                                Spacer(Modifier.width(iconGap))
                                Icon(
                                    painterResource(R.drawable.ic_settings_chevron_right),
                                    contentDescription = null,
                                    modifier = Modifier.size(iconSize).rotate(90f)
                                )
                            }
                        }
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        for (option in targetLanguageOptions) {
                            val isSelected = option == currentOption
                            DropdownMenuItem(
                                text = { Text(stringResource(option.labelRes)) },
                                trailingIcon = { if (isSelected) SegmentedButtonDefaults.ActiveIcon() },
                                modifier = Modifier.semantics { selected = isSelected },
                                onClick = {
                                    expanded = false
                                    if (!isSelected) onSelect(option.locale)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
