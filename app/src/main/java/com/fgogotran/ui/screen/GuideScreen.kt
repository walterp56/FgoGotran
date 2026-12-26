package com.fgogotran.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import com.fgogotran.R
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                colors = FgoUiColors.topAppBarColors(),
                title = { Text(stringResource(R.string.guide_auto_30)) },
                navigationIcon = {
                    TextButton(colors = FgoUiColors.textButtonColors(), onClick = onBack) {
                        Text(stringResource(R.string.guide_auto_38), color = FgoUiColors.blueText)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            GuideSectionCard(
                number = "1",
                title = stringResource(R.string.guide_quick_start),
                body = stringResource(R.string.guide_start_server)
            ) {
                Text(stringResource(R.string.guide_start_source), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.guide_start_service), style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider()
                Text(
                    stringResource(R.string.guide_auto_7),
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoUiColors.text(darkAlpha = 0.65f, secondary = true)
                )
            }

            GuideSectionCard(
                number = "2",
                title = stringResource(R.string.guide_auto_24),
                body = stringResource(R.string.guide_auto_12)
            ) {
                GuideSettingRow(label = stringResource(R.string.guide_auto_25), value = "MAX")
                GuideSettingRow(label = stringResource(R.string.guide_auto_21), value = "MAX")
                GuideSettingRow(label = stringResource(R.string.guide_auto_18), value = "0")
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                )
                GuideInfoRow(
                    label = stringResource(R.string.guide_auto_31),
                    text = stringResource(R.string.guide_auto_1)
                )
            }

            GuideSectionCard(
                number = "3",
                title = stringResource(R.string.guide_auto_27),
                body = stringResource(R.string.guide_auto_15)
            ) {
                GuideModeRow(
                    mode = stringResource(R.string.guide_auto_39),
                    text = stringResource(R.string.guide_auto_10)
                )
                GuideModeRow(
                    mode = stringResource(R.string.guide_auto_35),
                    text = stringResource(R.string.guide_auto_6)
                )
                GuideModeRow(
                    mode = stringResource(R.string.guide_auto_36),
                    text = stringResource(R.string.guide_auto_11)
                )
                GuideModeRow(
                    mode = stringResource(R.string.guide_mode_battle_label),
                    text = stringResource(R.string.guide_mode_battle_text)
                )
                GuideModeRow(
                    mode = stringResource(R.string.menu_dialogue_subtitles),
                    text = stringResource(R.string.guide_mode_dialogue_text)
                )
                GuideModeRow(
                    mode = stringResource(R.string.menu_live),
                    text = stringResource(R.string.guide_mode_live_text)
                )
                GuideModeRow(
                    mode = stringResource(R.string.guide_auto_40),
                    text = stringResource(R.string.guide_auto_13)
                )
            }

            GuideSectionCard(
                number = "4",
                title = stringResource(R.string.guide_auto_28),
                body = stringResource(R.string.guide_auto_14)
            ) {
                GuideBadgeRow(label = "GO", text = stringResource(R.string.guide_auto_26))
                GuideBadgeRow(label = stringResource(R.string.guide_auto_42), text = stringResource(R.string.guide_auto_19))
                GuideBadgeRow(label = stringResource(R.string.guide_auto_43), text = stringResource(R.string.guide_auto_16))
                GuideBadgeRow(label = stringResource(R.string.guide_auto_44), text = stringResource(R.string.guide_auto_3))
                GuideBadgeRow(label = stringResource(R.string.mode_glyph_dialogue), text = stringResource(R.string.guide_mode_dialogue_button))
                GuideBadgeRow(label = stringResource(R.string.guide_auto_32), text = stringResource(R.string.guide_auto_9))
                GuideBadgeRow(label = "LOG", text = stringResource(R.string.guide_auto_22))
            }

            GuideSectionCard(
                number = "5",
                title = stringResource(R.string.home_story_library_title),
                body = stringResource(R.string.guide_story_library_usage)
            ) {
                Text(
                    text = stringResource(R.string.guide_story_library_api_fallback),
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoUiColors.text(darkAlpha = 0.65f, secondary = true)
                )
            }

            GuideTroubleshootingCard()
            GuideWebsiteCard(onOpenWebsite = { openFgoGotranWebsite(context) })

            GuideSectionCard(
                number = null,
                title = stringResource(R.string.guide_auto_29),
                body = stringResource(R.string.guide_auto_2)
            ) {
                GuideInfoRow(
                    label = stringResource(R.string.guide_auto_33),
                    text = stringResource(R.string.guide_auto_4)
                )
            }
        }
    }
}

@Composable
private fun GuideTroubleshootingCard() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.guide_faq), modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium)
                Text(if (expanded) "▴" else "▾")
            }
            if (expanded) {
                Text(stringResource(R.string.guide_auto_34), style = MaterialTheme.typography.titleMedium)
                GuideInfoRow(label = stringResource(R.string.guide_auto_41), text = stringResource(R.string.guide_auto_5))
                GuideInfoRow(label = stringResource(R.string.guide_auto_37), text = stringResource(R.string.guide_auto_8))
                Text(
                    stringResource(R.string.guide_capture_recovery),
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoUiColors.text(darkAlpha = 0.65f, secondary = true)
                )
            }
        }
    }
}

@Composable
private fun GuideWebsiteCard(onOpenWebsite: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.highlightCardBorder,
        colors = FgoUiColors.cardColors(
            darkContainerColor = MaterialTheme.colorScheme.primaryContainer,
            lightContainerColor = FgoUiColors.lightHighlightCardContainer,
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.guide_auto_23),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                stringResource(R.string.guide_auto_17),
                style = MaterialTheme.typography.bodySmall,
                color = FgoUiColors.text(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f), secondary = true)
            )
            Button(
                shape = FgoUiStyle.buttonShape,
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenWebsite
            ) {
                Text(stringResource(R.string.guide_auto_20))
            }
        }
    }
}

@Composable
private fun GuideSectionCard(
    number: String?,
    title: String,
    body: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (number != null) StepBadge(number)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = FgoUiColors.text(darkAlpha = 0.65f, secondary = true)
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun StepBadge(number: String) {
    Surface(
        color = FgoUiColors.informationContainer(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            number,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            color = FgoUiColors.blueText
        )
    }
}

@Composable
private fun GuideModeRow(mode: String, text: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ModeChip(mode)
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.text(darkAlpha = 0.82f)
        )
    }
}

@Composable
private fun ModeChip(text: String) {
    Surface(
        color = FgoUiColors.secondaryBadgeContainer(MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)),
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = FgoUiColors.secondaryBadgeContent(MaterialTheme.colorScheme.secondary)
        )
    }
}

@Composable
private fun GuideBadgeRow(label: String, text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            color = FgoUiColors.informationContainer(Color(0xFF23405F), filled = true),
            shape = MaterialTheme.shapes.small
        ) {
            Text(
                label,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White
            )
        }
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.text(darkAlpha = 0.82f)
        )
    }
}

@Composable
private fun GuideSettingRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.text(darkAlpha = 0.75f, secondary = true)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.blueText
        )
    }
}

@Composable
private fun GuideInfoRow(label: String, text: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = FgoUiColors.text(darkAlpha = 0.75f, secondary = true)
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.blueText
        )
    }
}

private fun openFgoGotranWebsite(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(FGOGOTRAN_WEBSITE_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

private const val FGOGOTRAN_WEBSITE_URL = "https://fgogotran.com/"



