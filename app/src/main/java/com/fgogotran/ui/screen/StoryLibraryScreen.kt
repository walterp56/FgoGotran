package com.fgogotran.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryChapterCategory
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.ui.component.StoryActiveChapterHero
import com.fgogotran.ui.component.StoryAnnouncementStrip
import com.fgogotran.ui.component.StoryChapterCard
import com.fgogotran.ui.component.StoryChapterDetailSheet
import com.fgogotran.ui.component.StorySettingsSheet
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private enum class StoryFilter(val labelRes: Int) {
    NEWEST(R.string.story_library_category_newest),
    MAIN_STORY(R.string.story_library_category_main_story),
    EVENTS(R.string.story_library_category_events),
    INTERLUDES(R.string.story_library_category_interludes),
    VALENTINE(R.string.story_library_category_valentine),
    DOWNLOADED(R.string.story_library_filter_downloaded);

    fun matches(chapter: StoryCatalogChapter, installedIds: Set<String>): Boolean = when (this) {
        NEWEST -> StoryCatalogRules.isNewest(chapter)
        MAIN_STORY -> StoryCatalogRules.category(chapter) == StoryChapterCategory.MAIN_STORY
        EVENTS -> StoryCatalogRules.category(chapter) == StoryChapterCategory.EVENTS
        INTERLUDES -> StoryCatalogRules.category(chapter) == StoryChapterCategory.INTERLUDES
        VALENTINE -> StoryCatalogRules.category(chapter) == StoryChapterCategory.VALENTINE
        DOWNLOADED -> chapter.chapterId in installedIds
    }
}

/**
 * Story Library page: the active chapter, the catalogue, and the settings sheet.
 *
 * The warning/fallback behaviour itself lives in the resolver and the accessibility
 * service; this screen only manages which chapter database is downloaded and active.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoryLibraryScreen(
    settingsRepository: SettingsRepository,
    repository: StoryChapterRepository,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val catalog by repository.catalogState.collectAsStateWithLifecycle()
    val announcements by repository.announcementsState.collectAsStateWithLifecycle()
    val install by repository.installState.collectAsStateWithLifecycle()
    val enabled by settingsRepository.storyChapterDbEnabled.collectAsStateWithLifecycle(initialValue = false)
    val fastOcr by settingsRepository.storyChapterFastOcr.collectAsStateWithLifecycle(initialValue = true)
    val apiFallback by settingsRepository.storyChapterApiFallback.collectAsStateWithLifecycle(initialValue = false)
    val apiReady by settingsRepository.translationApiReady.collectAsStateWithLifecycle(initialValue = false)
    val activeChapterId by settingsRepository.storyChapterId.collectAsStateWithLifecycle(initialValue = "")
    val activeVersion by settingsRepository.storyChapterVersion.collectAsStateWithLifecycle(initialValue = "")
    val targetLocale by settingsRepository.targetLanguage.collectAsStateWithLifecycle(
        initialValue = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    )

    var filter by rememberSaveable { mutableStateOf(StoryFilter.NEWEST) }
    var query by rememberSaveable { mutableStateOf("") }
    var announcementsExpanded by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var detailChapterId by rememberSaveable { mutableStateOf("") }
    var deleteChapterId by rememberSaveable { mutableStateOf("") }
    var installedIds by remember { mutableStateOf(emptySet<String>()) }
    var installedRefresh by remember { mutableStateOf(0) }

    // Opening the page is the refresh signal: a new announcement or chapter should
    // not wait for the 10-minute catalogue TTL.
    LaunchedEffect(Unit) {
        repository.refreshCatalog(force = true)
        repository.refreshAnnouncements(force = true)
    }
    LaunchedEffect(catalog.chapters, install.chapterId, install.phase, installedRefresh) {
        installedIds = repository.installedChapterIds(catalog.chapters)
    }

    val hasChapter = activeChapterId.isNotBlank()
    val activeChapter = catalog.chapters.firstOrNull { it.chapterId == activeChapterId }
    val activeTitle = activeChapter
        ?.let { StoryCatalogRules.title(it, targetLocale) }
        ?.ifBlank { activeChapterId }
        ?: activeChapterId

    val firstCardIndex = 4 + if (announcements.announcements.isNotEmpty()) 1 else 0
    val scrollToCatalogue: () -> Unit = {
        scope.launch {
            if (listState.layoutInfo.totalItemsCount > firstCardIndex) {
                listState.animateScrollToItem(firstCardIndex)
            }
        }
    }

    val queryText = query.trim()
    val visibleChapters = remember(catalog.chapters, queryText, filter, installedIds) {
        if (queryText.isNotBlank()) {
            catalog.chapters.filter { it.matchesQuery(queryText) }
        } else {
            catalog.chapters.filter { filter.matches(it, installedIds) }
        }
    }
    val detailChapter = catalog.chapters.firstOrNull { it.chapterId == detailChapterId }
    val deleteChapter = catalog.chapters.firstOrNull { it.chapterId == deleteChapterId }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = FgoUiColors.topAppBarColors(),
                title = {
                    Text(
                        text = stringResource(R.string.story_library_title),
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    TextButton(colors = FgoUiColors.textButtonColors(), onClick = onBack) {
                        Text(
                            text = "‹ " + stringResource(R.string.story_library_back),
                            color = FgoUiColors.blueText
                        )
                    }
                },
                actions = {
                    TextButton(
                        colors = FgoUiColors.textButtonColors(),
                        onClick = { showSettings = true }
                    ) {
                        Text(
                            text = stringResource(R.string.story_library_settings_button),
                            color = FgoUiColors.blueText
                        )
                    }
                    TextButton(
                        colors = FgoUiColors.textButtonColors(),
                        onClick = {
                            scope.launch {
                                repository.refreshCatalog(force = true)
                                repository.refreshAnnouncements(force = true)
                            }
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.story_library_refresh_short),
                            color = FgoUiColors.blueText
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "hero") {
                StoryActiveChapterHero(
                    chapter = activeChapter,
                    title = activeTitle,
                    statusText = if (activeChapter != null) {
                        chapterStatusText(activeChapter)
                    } else {
                        ""
                    },
                    statusColor = if (activeChapter != null) chapterStatusColor(activeChapter) else MaterialTheme.colorScheme.onSurfaceVariant,
                    enabled = enabled,
                    onChangeChapter = scrollToCatalogue,
                    onToggleEnabled = { checked -> scope.launch { repository.setEnabled(checked) } }
                )
            }

            if (announcements.announcements.isNotEmpty()) {
                item(key = "announcements") {
                    StoryAnnouncementStrip(
                        announcements = announcements.announcements,
                        languageTag = targetLocale,
                        expanded = announcementsExpanded,
                        onToggleExpanded = { announcementsExpanded = !announcementsExpanded }
                    )
                }
            }

            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.story_library_search_hint),
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    leadingIcon = { SearchLens() },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodyMedium
                )
            }

            item(key = "filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(StoryFilter.entries) { option ->
                        FilterChip(
                            selected = filter == option && queryText.isBlank(),
                            onClick = {
                                query = ""
                                filter = option
                            },
                            label = { Text(stringResource(option.labelRes)) }
                        )
                    }
                }
            }

            item(key = "section") {
                Text(
                    text = if (queryText.isNotBlank()) {
                        stringResource(R.string.story_library_search_results)
                    } else {
                        stringResource(filter.labelRes)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 1.sp
                )
            }

            if (catalog.error.isNotBlank() && !catalog.loaded) {
                item(key = "error") {
                    StatusCard(
                        text = stringResource(R.string.story_library_error, catalog.error),
                        isError = true,
                        action = stringResource(R.string.story_library_retry),
                        onAction = {
                            scope.launch {
                                repository.refreshCatalog(force = true)
                                repository.refreshAnnouncements(force = true)
                            }
                        }
                    )
                }
            } else if (!catalog.loaded && catalog.loading) {
                item(key = "loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.story_library_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (visibleChapters.isEmpty()) {
                item(key = "empty") {
                    StatusCard(
                        text = stringResource(R.string.story_library_empty),
                        action = if (queryText.isNotBlank() || filter != StoryFilter.NEWEST) {
                            stringResource(R.string.story_library_browse_chapters)
                        } else {
                            null
                        },
                        onAction = {
                            query = ""
                            filter = StoryFilter.NEWEST
                        }
                    )
                }
            }

            items(visibleChapters, key = { it.chapterId }) { chapter ->
                val chapterTitle = StoryCatalogRules.title(chapter, targetLocale)
                val installed = chapter.chapterId in installedIds
                val active = chapter.chapterId == activeChapterId
                val upToDate = active && activeVersion == chapter.contentVersion.orEmpty()
                StoryChapterCard(
                    chapter = chapter,
                    title = chapterTitle,
                    categoryLabel = chapterCategoryLabel(chapter),
                    statusText = chapterStatusText(chapter),
                    statusColor = chapterStatusColor(chapter),
                    installed = installed,
                    active = active,
                    upToDate = upToDate,
                    install = install,
                    onOpenDetail = { detailChapterId = chapter.chapterId },
                    onDownload = {
                        scope.launch {
                            repository.downloadAndApply(chapter)
                            installedRefresh++
                        }
                    },
                    onApply = {
                        scope.launch {
                            repository.applyInstalled(chapter)
                            installedRefresh++
                        }
                    },
                    onCancel = { repository.cancelInstall() },
                    onDelete = { deleteChapterId = chapter.chapterId }
                )
            }

            item(key = "footer") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TextButton(
                        colors = FgoUiColors.textButtonColors(),
                        onClick = {
                            scope.launch {
                                repository.refreshCatalog(force = true)
                                repository.refreshAnnouncements(force = true)
                            }
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.story_library_refresh),
                            color = FgoUiColors.blueText
                        )
                    }
                    catalogGeneratedAt(catalog.generatedAt)?.let { updated ->
                        Text(
                            text = stringResource(R.string.story_library_last_updated, updated),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        StorySettingsSheet(
            enabled = enabled,
            ocrEnabled = fastOcr,
            apiFallback = apiFallback,
            apiReady = apiReady,
            hasChapter = hasChapter,
            onEnabledChange = { checked -> scope.launch { repository.setEnabled(checked) } },
            onOcrChange = { checked ->
                scope.launch {
                    // One switch owns both story-only OCR features: the region-based
                    // reader and the tolerant pack matcher.
                    settingsRepository.setStoryChapterFastOcr(checked)
                    settingsRepository.setStoryChapterFuzzyMatch(checked)
                }
            },
            onApiFallbackChange = { checked -> scope.launch { settingsRepository.setStoryChapterApiFallback(checked) } },
            onDismiss = { showSettings = false }
        )
    }

    if (detailChapter != null) {
        StoryChapterDetailSheet(
            chapter = detailChapter,
            title = StoryCatalogRules.title(detailChapter, targetLocale),
            categoryLabel = chapterCategoryLabel(detailChapter),
            statusText = chapterStatusText(detailChapter),
            statusColor = chapterStatusColor(detailChapter),
            done = StoryCatalogRules.isFinished(detailChapter),
            installed = detailChapter.chapterId in installedIds,
            active = detailChapter.chapterId == activeChapterId,
            upToDate = detailChapter.chapterId == activeChapterId &&
                activeVersion == detailChapter.contentVersion.orEmpty(),
            install = install,
            onDismiss = { detailChapterId = "" },
            onDownload = {
                scope.launch {
                    repository.downloadAndApply(detailChapter)
                    installedRefresh++
                }
            },
            onApply = {
                scope.launch {
                    repository.applyInstalled(detailChapter)
                    installedRefresh++
                }
            },
            onCancel = { repository.cancelInstall() },
            onDelete = {
                detailChapterId = ""
                deleteChapterId = detailChapter.chapterId
            }
        )
    }

    val chapterToDelete = deleteChapter
    if (chapterToDelete != null) {
        val title = StoryCatalogRules.title(chapterToDelete, targetLocale)
        AlertDialog(
            onDismissRequest = { deleteChapterId = "" },
            title = { Text(stringResource(R.string.story_library_delete_title)) },
            text = { Text(stringResource(R.string.story_library_delete_message, title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = chapterToDelete.chapterId
                        deleteChapterId = ""
                        scope.launch {
                            repository.removeChapter(id)
                            installedRefresh++
                        }
                    }
                ) {
                    Text(
                        text = stringResource(R.string.story_library_remove),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteChapterId = "" }) {
                    Text(stringResource(R.string.story_library_cancel))
                }
            }
        )
    }
}

@Composable
private fun SearchLens() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier = Modifier.size(16.dp)) {
        val stroke = 1.6.dp.toPx()
        drawCircle(
            color = color,
            radius = size.minDimension * 0.30f,
            center = Offset(size.width * 0.42f, size.height * 0.42f),
            style = Stroke(width = stroke)
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.64f, size.height * 0.64f),
            end = Offset(size.width * 0.88f, size.height * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun StatusCard(
    text: String,
    isError: Boolean = false,
    action: String? = null,
    onAction: () -> Unit = {}
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = FgoUiColors.cardColors(),
        border = FgoUiStyle.cardBorder
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (action != null) {
                Button(onClick = onAction, shape = FgoUiStyle.buttonShape) {
                    Text(action)
                }
            }
        }
    }
}

@Composable
private fun chapterCategoryLabel(chapter: StoryCatalogChapter): String = when (StoryCatalogRules.category(chapter)) {
    StoryChapterCategory.MAIN_STORY -> stringResource(R.string.story_library_category_main_story)
    StoryChapterCategory.EVENTS -> stringResource(R.string.story_library_category_events)
    StoryChapterCategory.INTERLUDES -> stringResource(R.string.story_library_category_interludes)
    StoryChapterCategory.VALENTINE -> stringResource(R.string.story_library_category_valentine)
    null -> ""
}

@Composable
private fun chapterStatusText(chapter: StoryCatalogChapter): String = stringResource(
    if (StoryCatalogRules.isFinished(chapter)) {
        R.string.story_library_status_finished
    } else {
        R.string.story_library_status_progressing
    }
)

@Composable
private fun chapterStatusColor(chapter: StoryCatalogChapter) =
    if (StoryCatalogRules.isFinished(chapter)) FgoUiColors.success else FgoUiColors.warning

private fun StoryCatalogChapter.matchesQuery(query: String): Boolean {
    if (chapterId.contains(query, ignoreCase = true)) return true
    return listOf(titles.jp, titles.cn, titles.tw, titles.en)
        .any { it.contains(query, ignoreCase = true) }
}

private fun catalogGeneratedAt(iso: String): String? {
    if (iso.isBlank()) return null
    return runCatching {
        val instant = Instant.parse(iso)
        DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(instant)
    }.getOrNull()
}
