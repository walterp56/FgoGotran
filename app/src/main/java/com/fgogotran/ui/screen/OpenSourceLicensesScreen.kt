package com.fgogotran.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fgogotran.R
import com.fgogotran.localization.LocalizedText as Text
import com.fgogotran.ui.about.OPEN_SOURCE_NOTICES
import com.fgogotran.ui.about.OpenSourceNotice
import com.fgogotran.ui.about.openExternalUrl
import com.fgogotran.ui.about.openSourceNoticesByCategory
import com.fgogotran.ui.theme.FgoSettingsColors
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle

/**
 * Clean grouped offline directory of bundled open-source libraries,
 * SIL OFL 1.1 story fonts, and third-party SDK notices.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val sections = remember { openSourceNoticesByCategory() }
    var selectedNoticeId by rememberSaveable { mutableStateOf("") }
    val selectedNotice = remember(selectedNoticeId) {
        OPEN_SOURCE_NOTICES.firstOrNull { it.id == selectedNoticeId }
    }

    selectedNotice?.let { notice ->
        OpenSourceLicenseDetailSheet(
            notice = notice,
            onOpenProject = { openExternalUrl(context, notice.projectUrl) },
            onDismiss = { selectedNoticeId = "" }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = FgoUiColors.topAppBarColors(),
                title = { Text(stringResource(R.string.licenses_title)) },
                navigationIcon = {
                    TextButton(colors = FgoUiColors.textButtonColors(), onClick = onBack) {
                        Text(stringResource(R.string.settings_auto_49), color = FgoUiColors.blueText)
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(sections, key = { it.first.name }) { (category, notices) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(category.labelRes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FgoUiColors.blueText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        border = FgoUiStyle.cardBorder,
                        colors = FgoUiColors.cardColors()
                    ) {
                        notices.forEachIndexed { index, notice ->
                            if (index > 0) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            }
                            OpenSourceNoticeRow(
                                notice = notice,
                                onClick = { selectedNoticeId = notice.id }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OpenSourceNoticeRow(
    notice: OpenSourceNotice,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            androidx.compose.material3.Text(
                text = notice.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            androidx.compose.material3.Text(
                text = "${notice.licenseName} · ${notice.version}",
                style = MaterialTheme.typography.bodySmall,
                color = FgoSettingsColors.supporting
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_settings_chevron_right),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = FgoUiColors.chevron
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OpenSourceLicenseDetailSheet(
    notice: OpenSourceNotice,
    onOpenProject: () -> Unit,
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            androidx.compose.material3.Text(
                text = notice.name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            androidx.compose.material3.Text(
                text = "${notice.licenseName} · ${notice.version} · ${notice.copyright}",
                style = MaterialTheme.typography.bodySmall,
                color = FgoSettingsColors.supporting
            )
            Text(
                text = stringResource(notice.summaryRes),
                style = MaterialTheme.typography.bodySmall,
                color = FgoUiColors.text(darkAlpha = 0.82f, secondary = true)
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                androidx.compose.material3.Text(
                    text = notice.licenseText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp)
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    colors = FgoUiColors.outlinedButtonColors(),
                    shape = FgoUiStyle.buttonShape,
                    onClick = onOpenProject
                ) {
                    Text(stringResource(R.string.about_open_project_page))
                }
                TextButton(colors = FgoUiColors.textButtonColors(), onClick = onDismiss) {
                    Text(stringResource(R.string.about_close))
                }
            }
        }
    }
}
