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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryChapterCategory
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.storylibrary.StoryPackProgress
import com.fgogotran.storylibrary.StoryTranslationStatus
import com.fgogotran.ui.component.StoryActiveChapterHero
import com.fgogotran.ui.component.StoryAnnouncementStrip
import com.fgogotran.ui.component.StoryChapterCard
import com.fgogotran.ui.component.StoryChapterDetailSheet
import com.fgogotran.ui.component.StorySettingsSheet
import com.fgogotran.ui.component.displayState
import com.fgogotran.ui.component.libraryBorder
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import com.fgogotran.ui.theme.LocalFgoDarkTheme
import kotlinx.coroutines.launch

private enum class StoryFilter(val labelRes: Int) {
    NEWEST(R.string.story_library_category_newest),
    DOWNLOADED(R.string.story_library_filter_downloaded),
    MAIN_STORY(R.string.story_library_category_main_story),
    EVENTS(R.string.story_library_category_events),
    INTERLUDES(R.string.story_library_category_interludes),
    VALENTINE(R.string.story_library_category_valentine);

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
    var installedPacks by remember { mutableStateOf(emptyMap<String, StoryPackProgress?>()) }
    val installedIds = installedPacks.keys
    var installedRefresh by remember { mutableStateOf(0) }

    val snackbar = remember { SnackbarHostState() }
    val staleMessage = stringResource(R.string.story_library_refresh_stale)
    val boardError = stringResource(R.string.story_library_refresh_board_failed)
    var refreshRequest by remember { mutableStateOf(0) }
    val refreshing = catalog.loading || announcements.loading
    val refresh: () -> Unit = { if (!refreshing) refreshRequest++ }
    LaunchedEffect(refreshRequest) {
        repository.refreshCatalog(force = true)
        val result = repository.catalogState.value
        if (result.loaded && result.error.isNotBlank()) {
            launch { snackbar.showSnackbar(staleMessage) }
        }
        repository.refreshAnnouncements(force = true)
        if (result.error.isBlank() && repository.announcementsState.value.error.isNotBlank()) {
            snackbar.showSnackbar(boardError)
        }
    }
    fun download(chapter: StoryCatalogChapter) {
        scope.launch {
            repository.downloadAndApply(chapter)
            installedRefresh++
        }
    }
    fun applyLocal(chapter: StoryCatalogChapter) {
        scope.launch {
            repository.applyInstalled(chapter)
            installedRefresh++
        }
    }
    fun stateFor(chapter: StoryCatalogChapter) = chapter.displayState(
        selected = chapter.chapterId == activeChapterId,
        enabled = enabled,
        installed = chapter.chapterId in installedIds,
        localVersion = if (chapter.chapterId == activeChapterId) activeVersion
            else installedPacks[chapter.chapterId]?.contentVersion
    )
    LaunchedEffect(catalog.chapters, activeChapterId, install.chapterId, install.phase, installedRefresh) {
        installedPacks = repository.installedChapters(catalog.chapters, activeChapterId)
    }

    val hasChapter = activeChapterId.isNotBlank()
    val activeChapter = catalog.chapters.firstOrNull { it.chapterId == activeChapterId }
    // The section name is part of a UI sentence. Keep it in the same language as the prefix.
    val language = AppLanguageManager.effectiveLanguageTag(LocalContext.current)
    val activeStatus = StoryCatalogRules.activeProgress(
        activeChapter, activeVersion, installedPacks[activeChapterId]
    )?.display(language)
    val updateStatus = activeChapter?.takeIf { stateFor(it).updateAvailable }?.progress()?.display(language)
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
        snackbarHost = { SnackbarHost(snackbar) },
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
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.story_library_back),
                            tint = FgoUiColors.blueText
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
                    IconButton(onClick = refresh, enabled = !refreshing) {
                        if (refreshing) {
                            val description = stringResource(R.string.story_library_refreshing)
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp).semantics { contentDescription = description },
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.story_library_refresh_short),
                                tint = FgoUiColors.blueText
                            )
                        }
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
                    statusText = activeStatus?.let { chapterStatusText(it) }.orEmpty(),
                    statusColor = activeStatus?.let { chapterStatusColor(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    latestText = updateStatus?.let { chapterStatusText(it) },
                    latestColor = updateStatus?.let { chapterStatusColor(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    enabled = enabled,
                    install = install,
                    onChangeChapter = scrollToCatalogue,
                    onOpenDetail = { detailChapterId = activeChapterId },
                    onUpdate = { activeChapter?.let { download(it) } },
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
                val clearSearch = stringResource(R.string.story_library_clear_search)
                OutlinedTextField(
                    colors = FgoUiColors.searchFieldColors(),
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
                    trailingIcon = if (query.isEmpty()) null else {
                        {
                            IconButton(onClick = { query = "" }) {
                                Text("×", modifier = Modifier.semantics { contentDescription = clearSearch },
                                    style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    },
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
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = if (LocalFgoDarkTheme.current) Color.Unspecified else MaterialTheme.colorScheme.surface,
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            ),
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(
                            if (queryText.isNotBlank()) R.string.story_library_search_results else filter.labelRes
                        ),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (catalog.loaded) {
                        Text(
                            text = stringResource(R.string.story_library_count, visibleChapters.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (catalog.error.isNotBlank() && !catalog.loaded) {
                item(key = "error") {
                    StatusCard(
                        text = stringResource(R.string.story_library_error, catalog.error),
                        isError = true,
                        action = stringResource(R.string.story_library_retry),
                        onAction = refresh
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
                        text = stringResource(
                            if (queryText.isNotBlank()) R.string.story_library_no_matches else R.string.story_library_empty
                        ),
                        action = when {
                            queryText.isNotBlank() -> stringResource(R.string.story_library_clear_search)
                            filter != StoryFilter.NEWEST -> stringResource(R.string.story_library_browse_chapters)
                            else -> null
                        },
                        onAction = {
                            if (queryText.isBlank()) filter = StoryFilter.NEWEST
                            query = ""
                        }
                    )
                }
            }

            items(visibleChapters, key = { it.chapterId }) { chapter ->
                val chapterTitle = StoryCatalogRules.title(chapter, targetLocale)
                val state = stateFor(chapter)
                val status = chapter.progress().display(language)
                val label = chapterStatusText(status)
                StoryChapterCard(
                    chapter = chapter,
                    title = chapterTitle,
                    categoryLabel = chapterCategoryLabel(chapter),
                    statusText = if (state.updateAvailable) stringResource(R.string.story_library_latest_status, label) else label,
                    statusColor = chapterStatusColor(status),
                    state = state,
                    install = install,
                    onOpenDetail = { detailChapterId = chapter.chapterId },
                    onDownload = { download(chapter) },
                    onApply = { applyLocal(chapter) },
                    onCancel = { repository.cancelInstall() }
                )
            }
        }
    }

    if (showSettings) {
        StorySettingsSheet(
            apiFallback = apiFallback,
            apiReady = apiReady,
            hasChapter = hasChapter,
            libraryEnabled = enabled,
            onApiFallbackChange = { checked -> scope.launch { settingsRepository.setStoryChapterApiFallback(checked) } },
            onDismiss = { showSettings = false }
        )
    }

    if (detailChapter != null) {
        val state = stateFor(detailChapter)
        val status = detailChapter.progress().display(language)
        val localStatus = if (state.selected) activeStatus else installedPacks[detailChapterId]?.display(language)
        StoryChapterDetailSheet(
            chapter = detailChapter,
            title = StoryCatalogRules.title(detailChapter, targetLocale),
            categoryLabel = chapterCategoryLabel(detailChapter),
            status = status,
            statusText = chapterStatusText(status),
            statusColor = chapterStatusColor(status),
            installedStatus = if (localStatus != null) chapterStatusText(localStatus) else null,
            state = state,
            install = install,
            onDismiss = { detailChapterId = "" },
            onDownload = { download(detailChapter) },
            onApply = { applyLocal(detailChapter) },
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
        border = libraryBorder()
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
private fun chapterStatusText(status: StoryTranslationStatus): String = when (status) {
    StoryTranslationStatus.Finished -> stringResource(R.string.story_library_status_finished)
    StoryTranslationStatus.Translating -> stringResource(R.string.story_library_status_progressing)
    is StoryTranslationStatus.Through -> stringResource(R.string.story_library_status_through, status.label)
}

@Composable
private fun chapterStatusColor(status: StoryTranslationStatus) = when (status) {
    StoryTranslationStatus.Finished -> FgoUiColors.success
    StoryTranslationStatus.Translating -> FgoUiColors.warning
    is StoryTranslationStatus.Through -> FgoUiColors.blueText
}

private fun StoryCatalogChapter.matchesQuery(query: String): Boolean =
    StoryCatalogRules.matchesQuery(this, query)
