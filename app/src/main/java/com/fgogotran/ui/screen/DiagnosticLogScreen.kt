package com.fgogotran.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.fgogotran.R
import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.data.SettingsRepository
import com.fgogotran.diagnostic.DiagnosticEvent
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.diagnostic.DiagnosticHealthSnapshot
import com.fgogotran.diagnostic.DiagnosticReportBuilder
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.localization.LocalizedText as Text
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class DiagnosticLevelFilter(@StringRes val labelRes: Int) {
    ALL(R.string.diagnostic_filter_all),
    ERROR(R.string.diagnostic_error),
    WARNING(R.string.diagnostic_note),
    INFO(R.string.diagnostic_record)
}

internal enum class DiagnosticCategoryGroup(@StringRes val labelRes: Int) {
    ALL(R.string.diagnostic_cat_all),
    APP_ERROR(R.string.diagnostic_cat_app_error),
    SETUP(R.string.diagnostic_cat_setup),
    OCR(R.string.diagnostic_cat_ocr),
    STORY(R.string.diagnostic_cat_story),
    DATA_UPDATE(R.string.diagnostic_cat_data_update),
    VOICE(R.string.diagnostic_cat_voice),
    CRASH(R.string.diagnostic_cat_crash)
}

internal fun categoryGroupFor(category: String): DiagnosticCategoryGroup = when (category) {
    DiagnosticEventStore.CATEGORY_CRASH -> DiagnosticCategoryGroup.CRASH
    DiagnosticEventStore.CATEGORY_SETUP -> DiagnosticCategoryGroup.SETUP
    DiagnosticEventStore.CATEGORY_OCR -> DiagnosticCategoryGroup.OCR
    DiagnosticEventStore.CATEGORY_STORY -> DiagnosticCategoryGroup.STORY
    DiagnosticEventStore.CATEGORY_DATA_UPDATE -> DiagnosticCategoryGroup.DATA_UPDATE
    DiagnosticEventStore.CATEGORY_MISSING_VOICE,
    DiagnosticEventStore.CATEGORY_TEMP_VOICE_API,
    DiagnosticEventStore.CATEGORY_VOICE_HINT_API,
    DiagnosticEventStore.CATEGORY_LIVE_VOICE_TRANSLATION -> DiagnosticCategoryGroup.VOICE
    else -> DiagnosticCategoryGroup.APP_ERROR
}

internal fun matchesDiagnosticSearch(event: DiagnosticEvent, query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return event.title.contains(needle, ignoreCase = true) ||
        event.message.contains(needle, ignoreCase = true) ||
        event.detail.contains(needle, ignoreCase = true) ||
        event.eventId.contains(needle, ignoreCase = true) ||
        event.category.contains(needle, ignoreCase = true) ||
        event.errorCode.contains(needle, ignoreCase = true) ||
        event.apiBackend.contains(needle, ignoreCase = true) ||
        event.speaker.contains(needle, ignoreCase = true) ||
        event.mode.contains(needle, ignoreCase = true) ||
        event.server.contains(needle, ignoreCase = true) ||
        event.voiceName.contains(needle, ignoreCase = true) ||
        event.stackTrace.contains(needle, ignoreCase = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticLogScreen(
    diagnosticEventStore: DiagnosticEventStore,
    diagnosticReportBuilder: DiagnosticReportBuilder,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val events by diagnosticEventStore.events.collectAsState()

    var healthSnapshot by remember { mutableStateOf<DiagnosticHealthSnapshot?>(null) }
    var levelFilter by remember { mutableStateOf(DiagnosticLevelFilter.ALL) }
    var categoryFilter by remember { mutableStateOf(DiagnosticCategoryGroup.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var expandedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    var showExportSheet by remember { mutableStateOf(false) }
    var includeTextPreviews by remember { mutableStateOf(false) }
    var exportFilteredOnly by remember { mutableStateOf(false) }
    var pendingSaveReportText by remember { mutableStateOf<String?>(null) }

    fun showFeedback(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    fun refreshHealth() {
        scope.launch {
            healthSnapshot = runCatching { diagnosticReportBuilder.captureHealthSnapshot() }.getOrNull()
        }
    }

    LaunchedEffect(Unit) {
        diagnosticEventStore.awaitLoaded()
        refreshHealth()
    }

    val sortedEvents = remember(events) {
        events.sortedByDescending { it.effectiveTimestampMs }
    }

    val errorCount = remember(sortedEvents) {
        sortedEvents.count { it.level == DiagnosticEventStore.LEVEL_ERROR }
    }
    val warningCount = remember(sortedEvents) {
        sortedEvents.count { it.level == DiagnosticEventStore.LEVEL_WARNING }
    }
    val infoCount = remember(sortedEvents) {
        sortedEvents.count {
            it.level != DiagnosticEventStore.LEVEL_ERROR && it.level != DiagnosticEventStore.LEVEL_WARNING
        }
    }

    val presentCategories = remember(sortedEvents) {
        val present = sortedEvents.mapTo(mutableSetOf()) { categoryGroupFor(it.category) }
        DiagnosticCategoryGroup.entries.filter { it == DiagnosticCategoryGroup.ALL || it in present }
    }

    val hasActiveFilter = levelFilter != DiagnosticLevelFilter.ALL ||
        categoryFilter != DiagnosticCategoryGroup.ALL ||
        searchQuery.isNotBlank()

    val filteredEvents = remember(sortedEvents, levelFilter, categoryFilter, searchQuery) {
        sortedEvents.filter { event ->
            val matchesLevel = when (levelFilter) {
                DiagnosticLevelFilter.ALL -> true
                DiagnosticLevelFilter.ERROR -> event.level == DiagnosticEventStore.LEVEL_ERROR
                DiagnosticLevelFilter.WARNING -> event.level == DiagnosticEventStore.LEVEL_WARNING
                DiagnosticLevelFilter.INFO ->
                    event.level != DiagnosticEventStore.LEVEL_ERROR &&
                        event.level != DiagnosticEventStore.LEVEL_WARNING
            }
            val matchesCategory = categoryFilter == DiagnosticCategoryGroup.ALL ||
                categoryGroupFor(event.category) == categoryFilter
            matchesLevel && matchesCategory && matchesDiagnosticSearch(event, searchQuery)
        }
    }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val content = pendingSaveReportText
        pendingSaveReportText = null
        if (uri == null || content == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("Output stream unavailable")
                }
            }.onSuccess {
                showFeedback(context.getString(R.string.diagnostic_saved))
            }.onFailure { err ->
                showFeedback(
                    context.getString(
                        R.string.diagnostic_save_failed,
                        err.message.orEmpty().ifBlank { err::class.java.simpleName }
                    )
                )
            }
        }
    }

    fun eventsForExport(): List<DiagnosticEvent> =
        if (hasActiveFilter && exportFilteredOnly) filteredEvents else sortedEvents

    fun shareTxtReport(eventsToUse: List<DiagnosticEvent>, includePreviews: Boolean) {
        scope.launch {
            runCatching {
                val file = diagnosticReportBuilder.exportTextReport(
                    eventsToExport = eventsToUse,
                    includeTextPreview = includePreviews,
                    snapshot = healthSnapshot
                )
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diagnostic_subject))
                    clipData = ClipData.newRawUri(file.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(shareIntent, context.getString(R.string.diagnostic_share_title))
                )
            }.onFailure { err ->
                showFeedback(
                    context.getString(
                        R.string.diagnostic_export_failed_reason,
                        err.message.orEmpty().ifBlank { err::class.java.simpleName }
                    )
                )
            }
        }
    }

    fun copyFullReport(eventsToUse: List<DiagnosticEvent>, includePreviews: Boolean) {
        scope.launch {
            runCatching {
                val report = diagnosticReportBuilder.buildPlainTextReport(
                    eventsToExport = eventsToUse,
                    includeTextPreview = includePreviews,
                    snapshot = healthSnapshot
                )
                copyToClipboard(context, "FgoGotran Diagnostic Report", report)
            }.onSuccess {
                showFeedback(context.getString(R.string.diagnostic_copied))
            }.onFailure { err ->
                showFeedback(
                    context.getString(
                        R.string.diagnostic_export_failed_reason,
                        err.message.orEmpty().ifBlank { err::class.java.simpleName }
                    )
                )
            }
        }
    }

    fun startSaveTxtReport(eventsToUse: List<DiagnosticEvent>, includePreviews: Boolean) {
        scope.launch {
            runCatching {
                diagnosticReportBuilder.buildPlainTextReport(
                    eventsToExport = eventsToUse,
                    includeTextPreview = includePreviews,
                    snapshot = healthSnapshot
                )
            }.onSuccess { report ->
                pendingSaveReportText = report
                saveDocumentLauncher.launch("fgogotran_diagnostic_${System.currentTimeMillis()}.txt")
            }.onFailure { err ->
                showFeedback(
                    context.getString(
                        R.string.diagnostic_save_failed,
                        err.message.orEmpty().ifBlank { err::class.java.simpleName }
                    )
                )
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = FgoUiColors.topAppBarColors(),
                title = { Text(stringResource(R.string.diagnostic_title)) },
                navigationIcon = {
                    TextButton(colors = FgoUiColors.textButtonColors(), onClick = onBack) {
                        Text(stringResource(R.string.diagnostic_back), color = FgoUiColors.blueText)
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "description") {
                Text(
                    stringResource(R.string.diagnostic_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoUiColors.text(darkAlpha = 0.66f, secondary = true)
                )
            }

            item(key = "health") {
                DiagnosticHealthCard(
                    snapshot = healthSnapshot,
                    totalCount = sortedEvents.size,
                    errorCount = errorCount,
                    warningCount = warningCount,
                    infoCount = infoCount,
                    onRefresh = ::refreshHealth
                )
            }

            item(key = "actions") {
                DiagnosticActions(
                    count = sortedEvents.size,
                    exportEnabled = true,
                    onExport = {
                        exportFilteredOnly = false
                        showExportSheet = true
                    },
                    onCopy = {
                        copyFullReport(sortedEvents, includePreviews = false)
                    },
                    onClear = {
                        diagnosticEventStore.clear()
                        expandedKeys = emptySet()
                        showFeedback(context.getString(R.string.diagnostic_cleared))
                    }
                )
            }

            if (sortedEvents.isNotEmpty()) {
                item(key = "search") {
                    val clearSearchDesc = stringResource(R.string.diagnostic_clear_search)
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = FgoUiColors.searchFieldColors(),
                        placeholder = {
                            Text(
                                stringResource(R.string.diagnostic_search_hint),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = { DiagnosticSearchLens() },
                        trailingIcon = if (searchQuery.isEmpty()) null else {
                            {
                                IconButton(onClick = { searchQuery = "" }) {
                                    RawText(
                                        text = "×",
                                        modifier = Modifier.semantics { contentDescription = clearSearchDesc },
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                }
                            }
                        }
                    )
                }

                item(key = "level_filters") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DiagnosticLevelFilter.entries) { option ->
                            val optionCount = when (option) {
                                DiagnosticLevelFilter.ALL -> sortedEvents.size
                                DiagnosticLevelFilter.ERROR -> errorCount
                                DiagnosticLevelFilter.WARNING -> warningCount
                                DiagnosticLevelFilter.INFO -> infoCount
                            }
                            FilterChip(
                                selected = levelFilter == option,
                                colors = FgoUiColors.filterChipColors(),
                                onClick = { levelFilter = option },
                                label = {
                                    Text("${stringResource(option.labelRes)} ($optionCount)")
                                }
                            )
                        }
                    }
                }

                if (presentCategories.size > 2) {
                    item(key = "category_filters") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(presentCategories) { group ->
                                FilterChip(
                                    selected = categoryFilter == group,
                                    colors = FgoUiColors.filterChipColors(),
                                    onClick = { categoryFilter = group },
                                    label = { Text(stringResource(group.labelRes)) }
                                )
                            }
                        }
                    }
                }
            }

            if (sortedEvents.isEmpty()) {
                item(key = "empty") {
                    EmptyDiagnosticState()
                }
            } else if (filteredEvents.isEmpty()) {
                item(key = "no_matches") {
                    NoMatchingDiagnosticState(
                        onReset = {
                            levelFilter = DiagnosticLevelFilter.ALL
                            categoryFilter = DiagnosticCategoryGroup.ALL
                            searchQuery = ""
                        }
                    )
                }
            } else {
                items(
                    items = filteredEvents,
                    key = { event ->
                        "${event.timestampMs}_${event.lastTimestampMs}_${event.eventId}_${event.hashCode()}"
                    }
                ) { event ->
                    val itemKey = "${event.timestampMs}_${event.eventId}_${event.hashCode()}"
                    val expanded = itemKey in expandedKeys
                    DiagnosticEventRow(
                        event = event,
                        expanded = expanded,
                        onToggleExpand = {
                            expandedKeys = if (expanded) expandedKeys - itemKey else expandedKeys + itemKey
                        },
                        onCopyEntry = {
                            val singleEntryText = diagnosticEventStore.buildReport(
                                eventsToExport = listOf(event),
                                includeTextPreview = false
                            )
                            copyToClipboard(context, "FgoGotran Diagnostic Entry", singleEntryText)
                            showFeedback(context.getString(R.string.diagnostic_copied))
                        }
                    )
                }
            }
        }
    }

    if (showExportSheet) {
        DiagnosticExportSheet(
            allCount = sortedEvents.size,
            filteredCount = filteredEvents.size,
            hasActiveFilter = hasActiveFilter,
            exportFilteredOnly = exportFilteredOnly,
            onExportFilteredChange = { exportFilteredOnly = it },
            includeTextPreviews = includeTextPreviews,
            onIncludeTextPreviewsChange = { includeTextPreviews = it },
            onShareTxt = {
                showExportSheet = false
                shareTxtReport(eventsForExport(), includeTextPreviews)
            },
            onSaveTxt = {
                showExportSheet = false
                startSaveTxtReport(eventsForExport(), includeTextPreviews)
            },
            onCopyReport = {
                showExportSheet = false
                copyFullReport(eventsForExport(), includeTextPreviews)
            },
            onDismiss = { showExportSheet = false }
        )
    }
}

@Composable
private fun DiagnosticHealthCard(
    snapshot: DiagnosticHealthSnapshot?,
    totalCount: Int,
    errorCount: Int,
    warningCount: Int,
    infoCount: Int,
    onRefresh: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.diagnostic_health_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (snapshot != null) {
                        RawText(
                            text = "v${snapshot.versionName} (${snapshot.versionCode}) · ${snapshot.deviceLabel} · Android ${snapshot.androidRelease}",
                            style = MaterialTheme.typography.labelSmall,
                            color = FgoUiColors.text(darkAlpha = 0.6f, secondary = true),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                TextButton(colors = FgoUiColors.textButtonColors(), onClick = onRefresh) {
                    Text(stringResource(R.string.diagnostic_refresh_health), color = FgoUiColors.blueText)
                }
            }

            if (snapshot != null) {
                val (accText, accColor) = when {
                    snapshot.accessibilityState == AccessibilityConnectionState.CONNECTED &&
                        snapshot.canTakeScreenshots == false ->
                        stringResource(R.string.diagnostic_status_no_screenshot) to MaterialTheme.colorScheme.error
                    snapshot.accessibilityState == AccessibilityConnectionState.CONNECTED ->
                        stringResource(R.string.diagnostic_status_connected) to FgoUiColors.success
                    snapshot.accessibilityState == AccessibilityConnectionState.ENABLED_NOT_CONNECTED ->
                        stringResource(R.string.diagnostic_status_enabled_disconnected) to MaterialTheme.colorScheme.error
                    snapshot.accessibilityState == AccessibilityConnectionState.DISABLED ->
                        stringResource(R.string.diagnostic_status_disabled) to FgoUiColors.warning
                    else ->
                        stringResource(R.string.diagnostic_status_unknown) to FgoUiColors.warning
                }
                HealthStatusRow(
                    label = stringResource(R.string.diagnostic_health_accessibility),
                    value = accText,
                    valueColor = accColor
                )

                HealthStatusRow(
                    label = stringResource(R.string.diagnostic_health_overlay),
                    value = stringResource(
                        if (snapshot.overlayGranted) R.string.diagnostic_status_granted
                        else R.string.diagnostic_status_missing
                    ),
                    valueColor = if (snapshot.overlayGranted) FgoUiColors.success else MaterialTheme.colorScheme.error
                )

                HealthStatusRow(
                    label = stringResource(R.string.diagnostic_health_battery),
                    value = stringResource(
                        if (snapshot.batteryOptimizationExempt) R.string.diagnostic_status_exempt
                        else R.string.diagnostic_status_restricted
                    ),
                    valueColor = if (snapshot.batteryOptimizationExempt) FgoUiColors.success else FgoUiColors.warning
                )

                val backendName = localizedBackendName(snapshot.backend)
                val apiStatusLabel = stringResource(
                    if (snapshot.apiReady) R.string.diagnostic_status_ready
                    else R.string.diagnostic_status_key_missing
                )
                HealthStatusRow(
                    label = stringResource(R.string.diagnostic_health_api),
                    value = "$backendName · ${snapshot.apiModel} ($apiStatusLabel)",
                    valueColor = if (snapshot.apiReady) FgoUiColors.success else FgoUiColors.warning,
                    localizeValue = false
                )

                val storyText = when {
                    !snapshot.storyPackEnabled -> stringResource(R.string.diagnostic_status_story_off)
                    snapshot.storyChapterId.isNotBlank() -> stringResource(
                        R.string.diagnostic_status_story_on,
                        snapshot.storyChapterId
                    )
                    else -> stringResource(R.string.diagnostic_status_story_on_simple)
                }
                HealthStatusRow(
                    label = stringResource(R.string.diagnostic_health_story),
                    value = storyText,
                    valueColor = FgoUiColors.text(darkAlpha = 0.78f)
                )
            }

            HorizontalDivider()
            Text(
                stringResource(
                    R.string.diagnostic_summary_counts,
                    totalCount,
                    errorCount,
                    warningCount,
                    infoCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (errorCount > 0) {
                    MaterialTheme.colorScheme.error
                } else {
                    FgoUiColors.text(darkAlpha = 0.68f, secondary = true)
                }
            )
        }
    }
}

@Composable
private fun localizedBackendName(backend: String): String = when (SettingsRepository.normalizeBackend(backend)) {
    SettingsRepository.BACKEND_ZHIPU -> stringResource(R.string.api_backend_zhipu)
    SettingsRepository.BACKEND_QWEN -> stringResource(R.string.api_backend_qwen)
    SettingsRepository.BACKEND_CUSTOM_OPENAI -> stringResource(R.string.api_backend_custom)
    else -> SettingsRepository.backendDisplayName(backend)
}

@Composable
private fun HealthStatusRow(
    label: String,
    value: String,
    valueColor: Color,
    localizeValue: Boolean = true
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = FgoUiColors.text(darkAlpha = 0.66f, secondary = true)
        )
        if (localizeValue) {
            Text(
                value,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = valueColor,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            RawText(
                text = value,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = valueColor,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiagnosticActions(
    count: Int,
    onExport: () -> Unit,
    onClear: () -> Unit,
    onCopy: (() -> Unit)? = null,
    exportEnabled: Boolean = count > 0
) {
    var confirmClear by remember { mutableStateOf(false) }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        TextButton(onClick = { confirmClear = true }, enabled = count > 0) {
            Text(
                stringResource(R.string.diagnostic_clear),
                color = if (count > 0) MaterialTheme.colorScheme.error else Color.Unspecified
            )
        }
        if (onCopy != null) {
            OutlinedButton(
                onClick = onCopy,
                enabled = exportEnabled,
                colors = FgoUiColors.outlinedButtonColors(),
                shape = FgoUiStyle.buttonShape
            ) {
                Text(stringResource(R.string.diagnostic_copy_report))
            }
        }
        Button(onClick = onExport, enabled = exportEnabled, shape = FgoUiStyle.buttonShape) {
            Text(stringResource(R.string.diagnostic_export_txt))
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.diagnostic_clear_confirm, count)) },
            text = { Text(stringResource(R.string.diagnostic_clear_warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClear()
                    },
                    enabled = count > 0
                ) {
                    Text(stringResource(R.string.diagnostic_clear), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticExportSheet(
    allCount: Int,
    filteredCount: Int,
    hasActiveFilter: Boolean,
    exportFilteredOnly: Boolean,
    onExportFilteredChange: (Boolean) -> Unit,
    includeTextPreviews: Boolean,
    onIncludeTextPreviewsChange: (Boolean) -> Unit,
    onShareTxt: () -> Unit,
    onSaveTxt: () -> Unit,
    onCopyReport: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.diagnostic_export_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.diagnostic_export_privacy_note),
                style = MaterialTheme.typography.bodySmall,
                color = FgoUiColors.text(darkAlpha = 0.68f, secondary = true)
            )

            if (hasActiveFilter) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = !exportFilteredOnly,
                        colors = FgoUiColors.filterChipColors(),
                        onClick = { onExportFilteredChange(false) },
                        label = { Text(stringResource(R.string.diagnostic_export_scope_all, allCount)) }
                    )
                    FilterChip(
                        selected = exportFilteredOnly,
                        colors = FgoUiColors.filterChipColors(),
                        onClick = { onExportFilteredChange(true) },
                        label = { Text(stringResource(R.string.diagnostic_export_scope_filtered, filteredCount)) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        stringResource(R.string.diagnostic_include_previews),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        stringResource(R.string.diagnostic_include_previews_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = FgoUiColors.text(darkAlpha = 0.62f, secondary = true)
                    )
                }
                Switch(
                    checked = includeTextPreviews,
                    onCheckedChange = onIncludeTextPreviewsChange
                )
            }

            HorizontalDivider()

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onShareTxt,
                    modifier = Modifier.fillMaxWidth(),
                    shape = FgoUiStyle.buttonShape
                ) {
                    Text(stringResource(R.string.diagnostic_share_txt))
                }
                OutlinedButton(
                    onClick = onSaveTxt,
                    modifier = Modifier.fillMaxWidth(),
                    colors = FgoUiColors.outlinedButtonColors(),
                    shape = FgoUiStyle.buttonShape
                ) {
                    Text(stringResource(R.string.diagnostic_save_txt))
                }
                OutlinedButton(
                    onClick = onCopyReport,
                    modifier = Modifier.fillMaxWidth(),
                    colors = FgoUiColors.outlinedButtonColors(),
                    shape = FgoUiStyle.buttonShape
                ) {
                    Text(stringResource(R.string.diagnostic_copy_report))
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun EmptyDiagnosticState() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Text(
            stringResource(R.string.diagnostic_empty),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.text(darkAlpha = 0.68f, secondary = true)
        )
    }
}

@Composable
private fun NoMatchingDiagnosticState(onReset: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(R.string.diagnostic_no_matches),
                style = MaterialTheme.typography.bodyMedium,
                color = FgoUiColors.text(darkAlpha = 0.68f, secondary = true)
            )
            TextButton(colors = FgoUiColors.textButtonColors(), onClick = onReset) {
                Text(stringResource(R.string.diagnostic_reset_filters), color = FgoUiColors.blueText)
            }
        }
    }
}

@Composable
private fun DiagnosticEventRow(
    event: DiagnosticEvent,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopyEntry: () -> Unit
) {
    val context = LocalContext.current
    val colors = eventColors(event)
    val categoryLabel = stringResource(categoryGroupFor(event.category).labelRes)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        event.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    // Render metadata with RawText so Japanese speaker names are never transliterated.
                    val metaParts = buildList {
                        add(formatEventTime(event.effectiveTimestampMs))
                        add(categoryLabel)
                        if (event.server.isNotBlank()) add(event.server)
                        if (event.mode.isNotBlank()) add(event.mode)
                        if (event.speaker.isNotBlank()) add(event.speaker)
                    }
                    RawText(
                        text = metaParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = FgoUiColors.text(darkAlpha = 0.58f, secondary = true)
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (event.repeatCount > 1) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ) {
                            RawText(
                                text = stringResource(R.string.diagnostic_repeat_badge, event.repeatCount),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    SeverityBadge(event.level, colors)
                }
            }

            if (event.message.isNotBlank()) {
                val localizedMessage = remember(event.message, context) {
                    AppLanguageManager.localizeUiText(context, event.message)
                }
                RawText(
                    text = localizedMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoUiColors.text(darkAlpha = 0.84f)
                )
            }

            if (event.detail.isNotBlank()) {
                val localizedDetail = remember(event.detail, context) {
                    AppLanguageManager.localizeUiText(context, event.detail)
                }
                RawText(
                    text = localizedDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoUiColors.text(darkAlpha = 0.62f, secondary = true),
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (expanded) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val techLines = buildList {
                            add("event_id=${event.eventId} · category=${event.category}")
                            if (event.repeatCount > 1) {
                                add(
                                    context.getString(
                                        R.string.diagnostic_repeat_first,
                                        formatEventTime(event.timestampMs)
                                    )
                                )
                            }
                            if (event.apiBackend.isNotBlank()) add("api=${event.apiBackend}")
                            if (event.errorCode.isNotBlank()) add("code=${event.errorCode}")
                            if (event.voiceType.isNotBlank() || event.voiceName.isNotBlank()) {
                                add(
                                    listOfNotNull(
                                        event.voiceType.takeIf { it.isNotBlank() }?.let { "type=$it" },
                                        event.voiceName.takeIf { it.isNotBlank() }?.let { "voice=$it" }
                                    ).joinToString(" · ")
                                )
                            }
                            if (event.textPreview.isNotBlank()) {
                                add("text=${event.textPreview}")
                            }
                        }
                        techLines.forEach { line ->
                            RawText(
                                text = line,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = FgoUiColors.text(darkAlpha = 0.78f)
                            )
                        }
                        if (event.stackTrace.isNotBlank()) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            RawText(
                                text = event.stackTrace,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = FgoUiColors.text(darkAlpha = 0.72f, secondary = true)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(
                        if (expanded) R.string.diagnostic_details_collapse
                        else R.string.diagnostic_details_expand
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = FgoUiColors.blueText
                )
                if (expanded) {
                    TextButton(
                        colors = FgoUiColors.textButtonColors(),
                        onClick = onCopyEntry,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text(
                            stringResource(R.string.diagnostic_copy_entry),
                            style = MaterialTheme.typography.labelSmall,
                            color = FgoUiColors.blueText
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SeverityBadge(level: String, colors: DiagnosticColors) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = colors.container,
        contentColor = colors.content
    ) {
        Text(
            levelLabel(level),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun DiagnosticSearchLens() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier = Modifier.size(16.dp)) {
        val stroke = 1.6.dp.toPx()
        drawCircle(
            color = color,
            radius = size.minDimension * 0.34f,
            center = Offset(size.width * 0.42f, size.height * 0.42f),
            style = Stroke(width = stroke)
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.67f, size.height * 0.67f),
            end = Offset(size.width * 0.92f, size.height * 0.92f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun eventColors(event: DiagnosticEvent): DiagnosticColors {
    return when (event.level) {
        DiagnosticEventStore.LEVEL_ERROR -> DiagnosticColors(
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer
        )
        DiagnosticEventStore.LEVEL_WARNING -> DiagnosticColors(
            container = MaterialTheme.colorScheme.tertiaryContainer,
            content = MaterialTheme.colorScheme.onTertiaryContainer
        )
        else -> DiagnosticColors(
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

private data class DiagnosticColors(
    val container: Color,
    val content: Color
)

@Composable
private fun levelLabel(level: String): String {
    return when (level) {
        DiagnosticEventStore.LEVEL_ERROR -> stringResource(R.string.diagnostic_error)
        DiagnosticEventStore.LEVEL_WARNING -> stringResource(R.string.diagnostic_note)
        else -> stringResource(R.string.diagnostic_record)
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun formatEventTime(timestampMs: Long): String {
    return runCatching {
        Instant.ofEpochMilli(timestampMs)
            .atZone(ZoneId.systemDefault())
            .format(TIME_FORMATTER)
    }.getOrDefault("")
}

private val TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
