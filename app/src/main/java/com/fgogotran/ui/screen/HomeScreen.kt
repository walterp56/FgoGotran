package com.fgogotran.ui.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.accessibility.FgoAccessibilityService
import com.fgogotran.data.SettingsRepository
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.runner.FgoRunnerService
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.ui.component.TranslationLanguagePicker
import com.fgogotran.ui.component.storyCategoryColors
import com.fgogotran.ui.component.storyCategoryEmblemLabel
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import com.fgogotran.ui.theme.LocalFgoDarkTheme
import com.fgogotran.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Home screen with service status, "Start Service" flow, and navigation.
 *
 * ## Startup flow
 * 1. Tap the bottom service action
 * 2. Check overlay permission → show dialog if not granted
 * 3. Check accessibility service → show dialog if not running
 * 4. Start FgoRunnerService → floating button appears on FGO
 *
 * Tap "停止服务" → stop service → floating button disappears
 */

@Composable
fun HomeScreen(
    settingsRepository: SettingsRepository,
    storyChapterRepository: StoryChapterRepository,
    diagnosticEventStore: DiagnosticEventStore,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
    onApiSettings: () -> Unit,
    onVoiceSettings: () -> Unit,
    onStoryLibrary: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dialogTheme = if (LocalFgoDarkTheme.current) {
        R.style.Theme_FgoGotran_Dialog
    } else {
        R.style.Theme_FgoGotran_Dialog_Light
    }
    val audioCapturePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_SETUP,
                eventId = "playback_audio_permission_missing",
                title = "播放声音捕获权限未授权",
                message = "OCR 翻译仍会启动，实时语音翻译不会启动",
                detail = "Android 使用 RECORD_AUDIO 权限保护其他应用的播放声音捕获"
            )
        }
        if (ensureAccessibilityConnected(context, diagnosticEventStore, "audio_permission_result", dialogTheme)) {
            FgoRunnerService.startService(context)
        }
    }
    val selectedServer by settingsRepository.gameServer.collectAsState(initial = null)
    val aiVoiceEnabled by settingsRepository.aiVoiceEnabled.collectAsState(initial = null)
    val apiReady by settingsRepository.translationApiReady.collectAsState(initial = null)
    val liveVoiceReady by settingsRepository.liveVoiceReady.collectAsState(
        initial = false
    )
    val storyCatalog by storyChapterRepository.catalogState.collectAsState()
    val storyChapterId by settingsRepository.storyChapterId.collectAsState(initial = null)
    val storyChapterVersion by settingsRepository.storyChapterVersion.collectAsState(initial = null)
    val storyChapterEnabled by settingsRepository.storyChapterDbEnabled.collectAsState(initial = null)
    val targetLocale by settingsRepository.targetLanguage.collectAsState(initial = null)
    val serviceRunning = FgoRunnerService.serviceStarted.value
    val accessibilityState = FgoAccessibilityService.connectionState.value
    val accessibilityRunningStatusColor = when (accessibilityState) {
        AccessibilityConnectionState.CONNECTED -> FgoUiColors.success
        else -> FgoUiColors.warning
    }
    val accessibilityRunningStatusText = when (accessibilityState) {
        AccessibilityConnectionState.CONNECTED -> stringResource(R.string.home_accessibility_connected)
        AccessibilityConnectionState.ENABLED_NOT_CONNECTED -> stringResource(R.string.home_accessibility_enabled_not_connected)
        AccessibilityConnectionState.DISABLED -> stringResource(R.string.home_accessibility_disabled)
        AccessibilityConnectionState.UNKNOWN -> stringResource(R.string.home_accessibility_unknown)
    }

    // Reactive state for permissions that change via system settings
    // (refreshed on Activity resume via LifecycleEventObserver)
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var isIgnoringBatteryOptimizations by remember {
        val pm = context.getSystemService(PowerManager::class.java)
        mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName))
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    var homeResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    // Keep the accessibility card honest while it is on screen: the binding can die or come
    // back without any lifecycle callback reaching the app.
    LaunchedEffect(homeResumed) {
        while (homeResumed) {
            FgoAccessibilityService.refreshConnectionState(context, "home_poll")
            delay(2_000L)
        }
    }

    // The story card should say which chapter is applied before the user opens the library.
    // Only fetch when a chapter is actually applied; the library refreshes on its own page.
    LaunchedEffect(selectedServer, storyChapterId) {
        if (selectedServer == SettingsRepository.GAME_SERVER_JP && !storyChapterId.isNullOrBlank()) {
            storyChapterRepository.refreshCatalog(force = false)
        }
    }

    // update permissions state
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    homeResumed = true
                    FgoAccessibilityService.refreshConnectionState(context, "activity_resumed")
                    canDrawOverlays = Settings.canDrawOverlays(context)
                    isIgnoringBatteryOptimizations = context
                        .getSystemService(PowerManager::class.java)
                        .isIgnoringBatteryOptimizations(context.packageName)
                }
                Lifecycle.Event.ON_PAUSE -> homeResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    /**
     * Permission-gated service toggle.
     * Checks overlay → accessibility → start service.
     */
    fun toggleService() {
        if (serviceRunning) {
            FgoRunnerService.stopService(context)
            return
        }

        // Check 1: Overlay permission
        if (!Settings.canDrawOverlays(context)) {
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_SETUP,
                eventId = "overlay_permission_missing",
                title = "悬浮窗权限未授权",
                message = "启动服务被阻止",
                detail = "显示在其他应用上层权限未开启"
            )
            showOverlayPermissionDisclosure(context, dialogTheme)
            return
        }

        // The system switch alone does not mean Android has bound our service.
        if (!ensureAccessibilityConnected(context, diagnosticEventStore, "toggle_service", dialogTheme)) return

        // All permissions granted → start service
        if (!isIgnoringBatteryOptimizations) {
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_SETUP,
                eventId = "battery_optimization_active",
                title = "电池优化可能限制后台服务",
                message = "服务仍会尝试启动，但部分手机或模拟器可能会中断悬浮窗",
                detail = "battery_optimization=active"
            )
        }
        // Plain OCR no longer needs a MediaProjection consent at startup; the live voice feature
        // asks for screen capture itself when the user switches it on.
        if (
            liveVoiceReady &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            audioCapturePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            FgoRunnerService.startService(context)
        }
    }

    // Wait for the user's saved settings before showing any first-run hints.
    val gameServer = selectedServer ?: return
    val chapterId = storyChapterId ?: return
    HomeContent(
        state = HomeUiState(
            gameServer = gameServer,
            targetLocale = targetLocale ?: return,
            storyChapterId = chapterId,
            storyChapterVersion = storyChapterVersion,
            storyChapterEnabled = storyChapterEnabled ?: return,
            activeChapter = storyCatalog.chapters.firstOrNull { it.chapterId == chapterId },
            apiReady = apiReady ?: return,
            aiVoiceEnabled = aiVoiceEnabled ?: return,
            serviceRunning = serviceRunning,
            canDrawOverlays = canDrawOverlays,
            accessibilityState = accessibilityState
        ),
        onToggleService = ::toggleService,
        onServer = { server -> scope.launch { settingsRepository.setGameServer(server) } },
        onLanguage = { locale -> scope.launch { settingsRepository.setTargetLanguage(locale) } },
        onGuide = onGuide,
        onSettings = onSettings,
        onApiSettings = onApiSettings,
        onVoiceSettings = onVoiceSettings,
        onStoryLibrary = onStoryLibrary
    ) {
        StatusActionCard(
            label = stringResource(R.string.home_accessibility_label),
            statusText = accessibilityRunningStatusText,
            statusColor = accessibilityRunningStatusColor,
            enabled = accessibilityState == AccessibilityConnectionState.CONNECTED,
            actionText = stringResource(R.string.home_action_settings),
            onClick = {
                when (accessibilityState) {
                    AccessibilityConnectionState.DISABLED,
                    AccessibilityConnectionState.CONNECTED -> showAccessibilityDisclosure(context, dialogTheme)
                    AccessibilityConnectionState.ENABLED_NOT_CONNECTED,
                    AccessibilityConnectionState.UNKNOWN -> showAccessibilityNotConnectedDialog(context, dialogTheme)
                }
            }
        )

        StatusActionCard(
            label = stringResource(R.string.home_overlay_label),
            statusText = if (canDrawOverlays) stringResource(R.string.home_granted) else stringResource(R.string.home_not_granted),
            statusColor = if (canDrawOverlays) FgoUiColors.success else FgoUiColors.warning,
            enabled = canDrawOverlays,
            actionText = stringResource(
                if (canDrawOverlays) R.string.home_action_manage else R.string.home_action_grant
            ),
            onClick = { showOverlayPermissionDisclosure(context, dialogTheme) }
        )

        val batteryColor = if (isIgnoringBatteryOptimizations) FgoUiColors.success else FgoUiColors.warning
        val batteryText = if (isIgnoringBatteryOptimizations) stringResource(R.string.home_battery_optimization_off) else stringResource(R.string.home_battery_optimization_on)
        StatusActionCard(
            label = stringResource(R.string.home_battery_optimization),
            statusText = batteryText,
            secondary = stringResource(R.string.home_optional_stability),
            statusColor = batteryColor,
            enabled = isIgnoringBatteryOptimizations,
            actionText = stringResource(R.string.home_action_settings),
            onClick = { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        )
    }
}

internal data class HomeUiState(
    val gameServer: String,
    val targetLocale: String,
    val storyChapterId: String,
    val storyChapterVersion: String?,
    val storyChapterEnabled: Boolean,
    val activeChapter: StoryCatalogChapter?,
    val apiReady: Boolean,
    val aiVoiceEnabled: Boolean,
    val serviceRunning: Boolean,
    val canDrawOverlays: Boolean,
    val accessibilityState: AccessibilityConnectionState
) {
    val serviceAction get() = homeServiceAction(serviceRunning, canDrawOverlays, accessibilityState)

    // A running runner can still lose its accessibility binding. Keep Stop available.
    val permissionNotice get() = homeServiceAction(false, canDrawOverlays, accessibilityState).noticeRes

    val needsSource get() = gameServer == SettingsRepository.GAME_SERVER_JP &&
        !apiReady && (!storyChapterEnabled || storyChapterId.isBlank())
}

@Composable
internal fun HomeContent(
    state: HomeUiState,
    onToggleService: () -> Unit,
    onServer: (String) -> Unit,
    onLanguage: (String) -> Unit,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
    onApiSettings: () -> Unit,
    onVoiceSettings: () -> Unit,
    onStoryLibrary: () -> Unit,
    permissionDetails: @Composable () -> Unit
) {
    val gameServer = state.gameServer
    val targetLocale = state.targetLocale
    val scrollState = rememberScrollState()
    var showPermissionDetails by rememberSaveable { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }

    Scaffold(
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth()) {
                    if (!LocalFgoDarkTheme.current) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Box(
                        Modifier.fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                    ) {
                        Button(
                            onClick = onToggleService,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = FgoUiStyle.buttonShape,
                            colors = if (state.serviceRunning) {
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            } else {
                                ButtonDefaults.buttonColors()
                            }
                        ) {
                            if (state.serviceAction == HomeServiceAction.START) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(stringResource(state.serviceAction.labelRes), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HomeHeader(state, onSettings)
            ServerPreference(selectedServer = gameServer, onClick = { showServerDialog = true })

            if (gameServer == SettingsRepository.GAME_SERVER_JP) {
                TranslationLanguagePicker(selectedLocale = targetLocale) { onLanguage(it) }
                if (state.needsSource) {
                    TranslationSourceHint(onApiSettings, onStoryLibrary)
                }
                HomeStoryCard(state, onClick = onStoryLibrary)
            } else {
                VoicePreference(state.aiVoiceEnabled, onVoiceSettings)
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                border = FgoUiStyle.cardBorder,
                colors = FgoUiColors.cardColors()
            ) {
                HomeNavigationRow(R.drawable.ic_home_guide, stringResource(R.string.home_guide), onClick = onGuide)
                HorizontalDivider(modifier = Modifier.padding(start = 52.dp, end = 16.dp))
                HomeNavigationRow(
                    R.drawable.ic_home_permissions,
                    stringResource(R.string.home_permissions_and_battery),
                    expanded = showPermissionDetails,
                    onClick = { showPermissionDetails = !showPermissionDetails }
                )
            }
            if (showPermissionDetails) permissionDetails()
        }

        if (showServerDialog) {
            ServerChoiceDialog(
                selectedServer = gameServer,
                onDismiss = { showServerDialog = false },
                onSelect = { server ->
                    showServerDialog = false
                    onServer(server)
                }
            )
        }
    }
}

@Composable
private fun HomeHeader(state: HomeUiState, onSettings: () -> Unit) {
    val notice = state.permissionNotice
    val label = notice ?: if (state.serviceRunning) R.string.home_status_running_label else R.string.home_status_ready_label
    val statusColor = if (notice == null) FgoUiColors.success else FgoUiColors.warning
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("FgoGotran", style = MaterialTheme.typography.headlineSmall, color = FgoUiColors.blueText)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = statusColor)
            }
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.home_settings), tint = FgoUiColors.blueText)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranslationSourceHint(onApiSettings: () -> Unit, onStoryLibrary: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
        border = FgoUiStyle.highlightCardBorder
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.home_missing_source), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.home_source_options), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onApiSettings, colors = FgoUiColors.textButtonColors()) {
                    Text(stringResource(R.string.home_configure_api))
                }
                TextButton(onClick = onStoryLibrary, colors = FgoUiColors.textButtonColors()) {
                    Text(stringResource(R.string.home_open_library))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeStoryCard(state: HomeUiState, onClick: () -> Unit) {
    val chapter = state.activeChapter
    val category = chapter?.let(StoryCatalogRules::category) ?: StoryCatalogRules.categoryForId(state.storyChapterId)
    val hasChapter = state.storyChapterId.isNotBlank()
    val title = if (hasChapter) {
        chapter?.let { StoryCatalogRules.title(it, state.targetLocale) } ?: state.storyChapterId
    } else {
        stringResource(R.string.home_story_library_choose)
    }
    val updateAvailable = !chapter?.contentVersion.isNullOrBlank() &&
        chapter?.contentVersion != state.storyChapterVersion.orEmpty()
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = storyCategoryColors(category).first(),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = storyCategoryEmblemLabel(category),
                        color = Color(0xFFEAF2FB),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        stringResource(R.string.home_story_library_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp)
                    )
                    if (hasChapter) {
                        val status = stringResource(
                            if (state.storyChapterEnabled) R.string.home_story_library_applied
                            else R.string.home_story_library_disabled_short
                        )
                        val statusColor = if (state.storyChapterEnabled) FgoUiColors.success
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = statusColor)) { append(status) }
                                if (updateAvailable) {
                                    append(" · ")
                                    append(stringResource(R.string.home_story_library_update_badge))
                                }
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                }
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HomeChevron()
        }
    }
}

@Composable
private fun VoicePreference(enabled: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(painterResource(R.drawable.ic_settings_voice), contentDescription = null, tint = FgoUiColors.blueText)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.settings_auto_31), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(if (enabled) R.string.settings_auto_44 else R.string.settings_auto_45),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) FgoUiColors.success else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HomeChevron()
        }
    }
}

@Composable
private fun ServerPreference(selectedServer: String, onClick: () -> Unit) {
    val context = LocalContext.current
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(painterResource(R.drawable.ic_home_globe), contentDescription = null, tint = FgoUiColors.blueText)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_server_title), style = MaterialTheme.typography.titleMedium)
                if (selectedServer != SettingsRepository.GAME_SERVER_JP) {
                    Text(
                        stringResource(R.string.home_mode_voice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                gameServerLabel(context, selectedServer),
                style = MaterialTheme.typography.bodyMedium,
                color = FgoUiColors.blueText
            )
            HomeChevron()
        }
    }
}

@Composable
private fun HomeNavigationRow(
    @DrawableRes icon: Int,
    label: String,
    expanded: Boolean? = null,
    onClick: () -> Unit
) {
    val expansionState = expanded?.let {
        stringResource(if (it) R.string.home_details_expanded else R.string.home_details_collapsed)
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(onClick = onClick, role = Role.Button)
            .semantics { if (expansionState != null) stateDescription = expansionState }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = FgoUiColors.blueText)
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        HomeChevron(when (expanded) {
            true -> -90f
            false -> 90f
            null -> 0f
        })
    }
}

@Composable
private fun HomeChevron(rotation: Float = 0f) {
    Icon(
        painter = painterResource(R.drawable.ic_settings_chevron_right),
        contentDescription = null,
        tint = FgoUiColors.chevron,
        modifier = Modifier.size(20.dp).rotate(rotation)
    )
}

private fun gameServerLabel(context: Context, server: String): String =
    when (SettingsRepository.normalizeGameServer(server)) {
        SettingsRepository.GAME_SERVER_CN -> context.getString(R.string.home_server_cn)
        SettingsRepository.GAME_SERVER_TW -> context.getString(R.string.home_server_tw)
        SettingsRepository.GAME_SERVER_EN -> context.getString(R.string.home_server_en)
        else -> context.getString(R.string.home_server_jp)
    }

@Composable
private fun ServerChoiceDialog(
    selectedServer: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val normalizedServer = SettingsRepository.normalizeGameServer(selectedServer)

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier.padding(vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    stringResource(R.string.home_server_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val serverOptions = listOf(
                        SettingsRepository.GAME_SERVER_JP to stringResource(R.string.home_server_jp),
                        SettingsRepository.GAME_SERVER_CN to stringResource(R.string.home_server_cn),
                        SettingsRepository.GAME_SERVER_TW to stringResource(R.string.home_server_tw),
                        SettingsRepository.GAME_SERVER_EN to stringResource(R.string.home_server_en)
                    )
                    serverOptions.forEach { (server, label) ->
                        LanguageDialogOption(
                            label = label,
                            selected = server == normalizedServer,
                            onClick = { onSelect(server) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusActionCard(
    label: String,
    statusText: String,
    statusColor: Color,
    enabled: Boolean,
    actionText: String,
    onClick: () -> Unit,
    secondary: String? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = FgoUiStyle.cardBorder,
        colors = FgoUiColors.cardColors()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusDot(enabled)
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = statusColor,
                    modifier = Modifier.padding(start = 18.dp)
                )
                if (secondary != null) {
                    Text(
                        text = secondary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 18.dp)
                    )
                }
            }
            TextButton(
                modifier = Modifier.widthIn(max = 160.dp),
                colors = FgoUiColors.textButtonColors(),
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(actionText)
            }
        }
    }
}

@Composable
private fun StatusDot(enabled: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = if (enabled) FgoUiColors.success else FgoUiColors.warning,
        modifier = Modifier.size(10.dp)
    ) {}
}

@Composable
private fun LanguageDialogOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick, role = Role.RadioButton)
            .semantics { this.selected = selected },
        shape = FgoUiStyle.controlShape(CircleShape),
        border = if (LocalFgoDarkTheme.current) null else BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Text(
                    "✓",
                    style = MaterialTheme.typography.titleMedium,
                    color = FgoUiColors.blueText
                )
            }
        }
    }
}

internal enum class HomeServiceAction(@StringRes val labelRes: Int, @StringRes val noticeRes: Int? = null) {
    ALLOW_OVERLAYS(R.string.home_setup_allow_overlays, R.string.home_setup_overlay_needed),
    SET_UP_ACCESSIBILITY(R.string.home_setup_accessibility, R.string.home_setup_accessibility_needed),
    CHECK_ACCESSIBILITY(R.string.home_check_accessibility, R.string.home_setup_accessibility_check_needed),
    START(R.string.home_start_service),
    STOP(R.string.home_stop_service)
}

internal fun homeServiceAction(
    serviceRunning: Boolean,
    canDrawOverlays: Boolean,
    accessibilityState: AccessibilityConnectionState
): HomeServiceAction = when {
    serviceRunning -> HomeServiceAction.STOP
    !canDrawOverlays -> HomeServiceAction.ALLOW_OVERLAYS
    accessibilityState == AccessibilityConnectionState.DISABLED -> HomeServiceAction.SET_UP_ACCESSIBILITY
    accessibilityState == AccessibilityConnectionState.CONNECTED -> HomeServiceAction.START
    else -> HomeServiceAction.CHECK_ACCESSIBILITY
}

/** Both start paths must check the live binding immediately before launching the runner. */
private fun ensureAccessibilityConnected(
    context: Context,
    diagnosticEventStore: DiagnosticEventStore,
    reason: String,
    @StyleRes dialogTheme: Int
): Boolean {
    return when (FgoAccessibilityService.refreshConnectionState(context, reason)) {
        AccessibilityConnectionState.CONNECTED -> true
        AccessibilityConnectionState.DISABLED -> {
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_SETUP,
                eventId = "accessibility_service_missing",
                title = "无障碍服务未启用",
                message = "启动服务被阻止",
                detail = "若 Android 已显示开启，请关闭 FgoGotran 无障碍服务后重新开启"
            )
            showAccessibilityDisclosure(context, dialogTheme)
            false
        }
        AccessibilityConnectionState.ENABLED_NOT_CONNECTED,
        AccessibilityConnectionState.UNKNOWN -> {
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_SETUP,
                eventId = "accessibility_service_not_connected",
                title = "无障碍服务未连接",
                message = "启动服务被阻止：FgoGotran 没有收到无障碍服务连接",
                detail = "请先停止翻译，关闭 FgoGotran 无障碍服务，等待 2–3 秒后重新开启，再返回 FGO 启动翻译。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）。"
            )
            showAccessibilityNotConnectedDialog(context, dialogTheme)
            false
        }
    }
}

private fun showAccessibilityDisclosure(context: Context, @StyleRes dialogTheme: Int) {
    AlertDialog.Builder(context, dialogTheme)
        .setTitle(context.getString(R.string.accessibility_disclosure_title))
        .setMessage(context.getString(R.string.accessibility_disclosure_message))
        .setPositiveButton(context.getString(R.string.home_agree_open_settings)) { _, _ ->
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        .setNegativeButton(context.getString(R.string.home_cancel), null)
        .show()
}

/**
 * Shown when no live binding exists even though Android may show the service as enabled.
 */
private fun showAccessibilityNotConnectedDialog(context: Context, @StyleRes dialogTheme: Int) {
    AlertDialog.Builder(context, dialogTheme)
        .setTitle(context.getString(R.string.accessibility_not_connected_title))
        .setMessage(context.getString(R.string.accessibility_not_connected_message))
        .setPositiveButton(context.getString(R.string.home_go_settings)) { _, _ ->
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        .setNegativeButton(context.getString(R.string.home_close), null)
        .show()
}

private fun showOverlayPermissionDisclosure(context: Context, @StyleRes dialogTheme: Int) {
    AlertDialog.Builder(context, dialogTheme)
        .setTitle(context.getString(R.string.overlay_permission_title))
        .setMessage(context.getString(R.string.overlay_permission_message))
        .setPositiveButton(context.getString(R.string.home_agree_open_settings)) { _, _ ->
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            context.startActivity(intent)
        }
        .setNegativeButton(context.getString(R.string.home_cancel), null)
        .show()
}
