package com.fgogotran.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fgogotran.BuildConfig
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.localization.LocalizedText as Text
import com.fgogotran.ui.about.APACHE_2_0_TEXT
import com.fgogotran.ui.about.AboutLinks
import com.fgogotran.ui.about.OPEN_SOURCE_NOTICES
import com.fgogotran.ui.about.buildSupportInfo
import com.fgogotran.ui.about.formatDeviceLabel
import com.fgogotran.ui.about.openEmailClient
import com.fgogotran.ui.about.openExternalUrl
import com.fgogotran.ui.component.AppUpdateDialog
import com.fgogotran.ui.component.openAppDownloadPage
import com.fgogotran.ui.theme.FgoSettingsColors
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoUiStyle
import com.fgogotran.update.AppVersionCheckResult
import com.fgogotran.update.AppVersionInfo
import com.fgogotran.update.AppVersionManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val HIDDEN_TOGGLE_TAP_THRESHOLD = 10
private const val HIDDEN_TOGGLE_TAP_WINDOW_MS = 5_000L

private enum class AboutSheet { CONTACT, PRIVACY, APP_LICENSE, DISCLAIMER }

/**
 * Concise About screen: version & update checks, safe support-info copy,
 * essential project links, and offline privacy, license, and disclaimer sheets.
 *
 * Preserves both hidden 10-tap diagnostic toggles on Version (debug logging)
 * and Status (foreground test override).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    settingsRepository: SettingsRepository,
    appVersionManager: AppVersionManager,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val appVersionStatus by appVersionManager.status.collectAsState()
    val foregroundTestOverrideEnabled by settingsRepository.foregroundTestOverrideEnabled.collectAsState(
        initial = SettingsRepository.DEFAULT_FOREGROUND_TEST_OVERRIDE_ENABLED
    )
    val translationBackend by settingsRepository.translationBackend.collectAsState(
        initial = SettingsRepository.BACKEND_DEEPSEEK
    )
    val apiModel by settingsRepository.apiModel.collectAsState(
        initial = SettingsRepository.DEFAULT_DEEPSEEK_MODEL
    )
    val targetLanguage by settingsRepository.targetLanguage.collectAsState(
        initial = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    )
    val gameServer by settingsRepository.gameServer.collectAsState(
        initial = SettingsRepository.GAME_SERVER_JP
    )

    val currentVersionName = remember(appVersionManager) { appVersionManager.currentVersionName() }
    val currentVersionCode = remember(appVersionManager) { appVersionManager.currentVersionCode() }
    val effectiveUiLanguage = remember(context) { AppLanguageManager.effectiveLanguageTag(context) }

    var debugLoggingEnabled by remember { mutableStateOf(false) }
    var debugLogTapCount by remember { mutableIntStateOf(0) }
    var debugLogTapWindowStartedAt by remember { mutableLongStateOf(0L) }
    var debugLogMessage by remember { mutableStateOf("") }

    var foregroundTestTapCount by remember { mutableIntStateOf(0) }
    var foregroundTestTapWindowStartedAt by remember { mutableLongStateOf(0L) }
    var foregroundTestMessage by remember { mutableStateOf("") }

    var pendingUpdate by remember { mutableStateOf<AppVersionInfo?>(null) }
    var activeSheet by remember { mutableStateOf<AboutSheet?>(null) }

    LaunchedEffect(Unit) {
        debugLoggingEnabled = settingsRepository.debugLoggingEnabled.first()
    }

    fun copyToClipboard(label: String, text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun showFeedback(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    fun checkAppVersion() {
        scope.launch {
            when (val result = appVersionManager.checkNow()) {
                is AppVersionCheckResult.UpdateAvailable -> pendingUpdate = result.info
                AppVersionCheckResult.UpToDate -> Unit
                is AppVersionCheckResult.Failed -> Unit
            }
        }
    }

    fun handleVersionRowTap() {
        val now = SystemClock.elapsedRealtime()
        val nextCount = if (
            debugLogTapWindowStartedAt == 0L ||
            now - debugLogTapWindowStartedAt > HIDDEN_TOGGLE_TAP_WINDOW_MS
        ) {
            debugLogTapWindowStartedAt = now
            1
        } else {
            debugLogTapCount + 1
        }

        if (nextCount >= HIDDEN_TOGGLE_TAP_THRESHOLD) {
            val enabled = !debugLoggingEnabled
            debugLoggingEnabled = enabled
            debugLogTapCount = 0
            debugLogTapWindowStartedAt = 0L
            debugLogMessage = if (enabled) {
                AppLanguageManager.localizedString(context, R.string.settings_auto_13)
            } else {
                AppLanguageManager.localizedString(context, R.string.settings_auto_14)
            }
            scope.launch { settingsRepository.setDebugLoggingEnabled(enabled) }
        } else {
            debugLogTapCount = nextCount
            debugLogMessage = ""
        }
    }

    fun handleStatusRowTap() {
        val now = SystemClock.elapsedRealtime()
        val nextCount = if (
            foregroundTestTapWindowStartedAt == 0L ||
            now - foregroundTestTapWindowStartedAt > HIDDEN_TOGGLE_TAP_WINDOW_MS
        ) {
            foregroundTestTapWindowStartedAt = now
            1
        } else {
            foregroundTestTapCount + 1
        }

        if (nextCount >= HIDDEN_TOGGLE_TAP_THRESHOLD) {
            val enabled = !foregroundTestOverrideEnabled
            foregroundTestTapCount = 0
            foregroundTestTapWindowStartedAt = 0L
            foregroundTestMessage = if (enabled) {
                AppLanguageManager.localizedString(context, R.string.settings_auto_15)
            } else {
                AppLanguageManager.localizedString(context, R.string.settings_auto_10)
            }
            scope.launch { settingsRepository.setForegroundTestOverrideEnabled(enabled) }
        } else {
            foregroundTestTapCount = nextCount
            foregroundTestMessage = ""
        }
    }

    fun openDownloadPage() {
        openAppDownloadPage(context)
    }

    fun copySupportInfo() {
        val info = buildSupportInfo(
            versionName = currentVersionName,
            versionCode = currentVersionCode,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceLabel = formatDeviceLabel(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty()),
            uiLanguage = effectiveUiLanguage,
            targetLanguage = targetLanguage,
            gameServer = gameServer,
            translationBackend = SettingsRepository.backendDisplayName(translationBackend),
            apiModel = apiModel.ifBlank { SettingsRepository.defaultApiModel(translationBackend) },
            analyticsEnabled = BuildConfig.AWS_USAGE_ANALYTICS_ENABLED,
            isDebugBuild = BuildConfig.DEBUG
        )
        copyToClipboard("FgoGotran Support Info", info)
        showFeedback(context.getString(R.string.about_support_info_copied))
    }

    pendingUpdate?.let { update ->
        AppUpdateDialog(
            currentVersionName = currentVersionName,
            update = update,
            onDismiss = { pendingUpdate = null },
            onUpdateNow = {
                pendingUpdate = null
                openDownloadPage()
            }
        )
    }

    when (activeSheet) {
        AboutSheet.CONTACT -> ContactDeveloperSheet(
            onCopyEmail = {
                copyToClipboard("FgoGotran Contact", AboutLinks.CONTACT_EMAIL)
                activeSheet = null
                showFeedback(context.getString(R.string.about_email_copied))
            },
            onSendEmail = {
                val subject = "FgoGotran v$currentVersionName (Build $currentVersionCode)"
                val opened = openEmailClient(context, AboutLinks.CONTACT_EMAIL, subject)
                activeSheet = null
                if (!opened) {
                    copyToClipboard("FgoGotran Contact", AboutLinks.CONTACT_EMAIL)
                    showFeedback(context.getString(R.string.about_no_email_app))
                }
            },
            onDismiss = { activeSheet = null }
        )

        AboutSheet.PRIVACY -> PrivacySummarySheet(
            onOpenFullPolicy = { openExternalUrl(context, AboutLinks.PRIVACY_POLICY_URL) },
            onDismiss = { activeSheet = null }
        )

        AboutSheet.APP_LICENSE -> AppLicenseSheet(
            onDismiss = { activeSheet = null }
        )

        AboutSheet.DISCLAIMER -> UnofficialDisclaimerSheet(
            onDismiss = { activeSheet = null }
        )

        null -> Unit
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = FgoUiColors.topAppBarColors(),
                title = { Text(stringResource(R.string.settings_about_title)) },
                navigationIcon = {
                    TextButton(colors = FgoUiColors.textButtonColors(), onClick = onBack) {
                        Text(stringResource(R.string.settings_auto_49), color = FgoUiColors.blueText)
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Version & Update Card (text-first, no in-app icon)
            Card(
                modifier = Modifier.fillMaxWidth(),
                border = FgoUiStyle.cardBorder,
                colors = FgoUiColors.cardColors()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    androidx.compose.material3.Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    HorizontalDivider()

                    AboutInfoRow(
                        label = stringResource(R.string.settings_auto_39),
                        value = stringResource(
                            R.string.about_version_build,
                            currentVersionName,
                            currentVersionCode
                        ),
                        onClick = { handleVersionRowTap() }
                    )
                    AboutHiddenToggleNotice(debugLogMessage)

                    val statusDisplay = appVersionStatus.message
                        .takeIf { it.isNotBlank() && !it.startsWith("当前版本 ") }
                        ?: stringResource(R.string.about_status_unchecked)
                    AboutInfoRow(
                        label = stringResource(R.string.settings_auto_57),
                        value = statusDisplay,
                        valueError = appVersionStatus.isError,
                        onClick = { handleStatusRowTap() }
                    )
                    AboutHiddenToggleNotice(foregroundTestMessage)

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            colors = FgoUiColors.outlinedButtonColors(),
                            shape = FgoUiStyle.buttonShape,
                            onClick = { copySupportInfo() }
                        ) {
                            Text(stringResource(R.string.about_copy_support_info))
                        }
                        Button(
                            onClick = { checkAppVersion() },
                            enabled = !appVersionStatus.isChecking,
                            shape = FgoUiStyle.buttonShape
                        ) {
                            if (appVersionStatus.isChecking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                if (appVersionStatus.isChecking) {
                                    stringResource(R.string.settings_auto_47)
                                } else {
                                    stringResource(R.string.settings_auto_40)
                                }
                            )
                        }
                    }
                }
            }

            // Project & Contact
            AboutSectionCard(title = stringResource(R.string.about_section_project)) {
                AboutRow(
                    iconRes = R.drawable.ic_home_globe,
                    title = stringResource(R.string.about_website_title),
                    trailingValue = stringResource(R.string.about_website_subtitle),
                    external = true,
                    onClick = { openExternalUrl(context, AboutLinks.websiteUrl(effectiveUiLanguage)) }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                AboutRow(
                    iconRes = R.drawable.ic_about_code,
                    title = stringResource(R.string.about_github_title),
                    external = true,
                    onClick = { openExternalUrl(context, AboutLinks.GITHUB_URL) }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                AboutRow(
                    iconRes = R.drawable.ic_about_mail,
                    title = stringResource(R.string.about_contact_title),
                    trailingValue = AboutLinks.CONTACT_EMAIL,
                    external = false,
                    onClick = { activeSheet = AboutSheet.CONTACT }
                )
            }

            // Privacy & Legal
            AboutSectionCard(title = stringResource(R.string.about_section_legal)) {
                AboutRow(
                    iconRes = R.drawable.ic_home_permissions,
                    title = stringResource(R.string.about_privacy_title),
                    external = false,
                    onClick = { activeSheet = AboutSheet.PRIVACY }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                AboutRow(
                    iconRes = R.drawable.ic_about_license,
                    title = stringResource(R.string.about_oss_licenses_title),
                    trailingValue = stringResource(R.string.about_oss_count, OPEN_SOURCE_NOTICES.size),
                    external = false,
                    onClick = onOpenLicenses
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                AboutRow(
                    iconRes = R.drawable.ic_about_balance,
                    title = stringResource(R.string.about_app_license_title),
                    trailingValue = "Apache 2.0",
                    external = false,
                    onClick = { activeSheet = AboutSheet.APP_LICENSE }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                AboutRow(
                    iconRes = R.drawable.ic_about_info,
                    title = stringResource(R.string.about_disclaimer_title),
                    external = false,
                    onClick = { activeSheet = AboutSheet.DISCLAIMER }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_footer_credits),
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoSettingsColors.supporting,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = stringResource(R.string.about_footer_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = FgoSettingsColors.supporting,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun AboutInfoRow(
    label: String,
    value: String,
    valueError: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.text(darkAlpha = 0.7f, secondary = true)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (valueError) MaterialTheme.colorScheme.error else FgoSettingsColors.value,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun AboutSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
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
            content()
        }
    }
}

@Composable
private fun AboutRow(
    @DrawableRes iconRes: Int,
    title: String,
    trailingValue: String? = null,
    external: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = FgoUiColors.accentContent(MaterialTheme.colorScheme.primary)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (!trailingValue.isNullOrBlank()) {
            androidx.compose.material3.Text(
                text = trailingValue,
                style = MaterialTheme.typography.bodySmall,
                color = FgoSettingsColors.supporting,
                textAlign = TextAlign.End
            )
        }
        Icon(
            painter = painterResource(
                if (external) R.drawable.ic_about_open_external else R.drawable.ic_settings_chevron_right
            ),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = FgoUiColors.chevron
        )
    }
}

@Composable
private fun AboutHiddenToggleNotice(text: String) {
    if (text.isBlank()) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = FgoSettingsColors.value
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ContactDeveloperSheet(
    onCopyEmail: () -> Unit,
    onSendEmail: () -> Unit,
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
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.about_contact_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.about_contact_body),
                style = MaterialTheme.typography.bodyMedium,
                color = FgoUiColors.text(darkAlpha = 0.8f, secondary = true)
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                androidx.compose.material3.Text(
                    text = AboutLinks.CONTACT_EMAIL,
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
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
                    onClick = onCopyEmail
                ) {
                    Text(stringResource(R.string.about_contact_copy_email))
                }
                Button(
                    shape = FgoUiStyle.buttonShape,
                    onClick = onSendEmail
                ) {
                    Text(stringResource(R.string.about_contact_send_email))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PrivacySummarySheet(
    onOpenFullPolicy: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val analyticsEnabled = BuildConfig.AWS_USAGE_ANALYTICS_ENABLED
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
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.about_privacy_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )

            PrivacyInfoBlock(
                title = stringResource(R.string.privacy_flow_local_title),
                body = stringResource(R.string.privacy_flow_local_body)
            )
            PrivacyInfoBlock(
                title = stringResource(R.string.privacy_flow_api_title),
                body = stringResource(R.string.privacy_flow_api_body)
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.privacy_flow_analytics_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Surface(
                            shape = CircleShape,
                            color = if (analyticsEnabled) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            contentColor = if (analyticsEnabled) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                FgoSettingsColors.supporting
                            }
                        ) {
                            Text(
                                text = stringResource(
                                    if (analyticsEnabled) {
                                        R.string.privacy_analytics_badge_on
                                    } else {
                                        R.string.privacy_analytics_badge_off
                                    }
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            if (analyticsEnabled) {
                                R.string.privacy_analytics_body_on
                            } else {
                                R.string.privacy_analytics_body_off
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = FgoUiColors.text(darkAlpha = 0.8f, secondary = true)
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    colors = FgoUiColors.outlinedButtonColors(),
                    shape = FgoUiStyle.buttonShape,
                    onClick = onOpenFullPolicy
                ) {
                    Text(stringResource(R.string.privacy_open_full_policy))
                }
                TextButton(colors = FgoUiColors.textButtonColors(), onClick = onDismiss) {
                    Text(stringResource(R.string.about_close))
                }
            }
        }
    }
}

@Composable
private fun PrivacyInfoBlock(title: String, body: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = FgoUiColors.text(darkAlpha = 0.8f, secondary = true)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppLicenseSheet(onDismiss: () -> Unit) {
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.about_app_license_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.about_app_license_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = FgoUiColors.text(darkAlpha = 0.8f, secondary = true)
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                androidx.compose.material3.Text(
                    text = APACHE_2_0_TEXT,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(colors = FgoUiColors.textButtonColors(), onClick = onDismiss) {
                    Text(stringResource(R.string.about_close))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnofficialDisclaimerSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val items = listOf(
        R.string.about_disclaimer_item_1_title to R.string.about_disclaimer_item_1_body,
        R.string.about_disclaimer_item_2_title to R.string.about_disclaimer_item_2_body,
        R.string.about_disclaimer_item_3_title to R.string.about_disclaimer_item_3_body,
        R.string.about_disclaimer_item_4_title to R.string.about_disclaimer_item_4_body
    )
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
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.about_disclaimer_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            items.forEach { (titleRes, bodyRes) ->
                PrivacyInfoBlock(
                    title = stringResource(titleRes),
                    body = stringResource(bodyRes)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(colors = FgoUiColors.textButtonColors(), onClick = onDismiss) {
                    Text(stringResource(R.string.about_close))
                }
            }
        }
    }
}
