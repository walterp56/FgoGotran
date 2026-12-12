package com.fgogotran.ui.screen

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.localization.LocalizedText as Text
import com.fgogotran.overlay.DialoguePlaybackSettings
import com.fgogotran.ui.component.DialoguePlaybackPreferences
import com.fgogotran.ui.component.FgoSettingsSlider
import com.fgogotran.ui.theme.FgoUiColors
import com.fgogotran.ui.theme.FgoSettingsColors
import com.fgogotran.ui.theme.FgoUiStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

private enum class MasterProfileSaveState { IDLE, SAVING, SAVED, FAILED }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslationPreferencesScreen(
    settingsRepository: SettingsRepository,
    masterOnly: Boolean = false,
    saveProfile: suspend (String, String) -> Unit = settingsRepository::setPlayerProfile,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val targetLanguage by settingsRepository.targetLanguage.collectAsState(
        initial = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    )
    val showOriginalGameText by settingsRepository.showOriginalGameText.collectAsState(initial = false)
    val dialoguePlayback by settingsRepository.dialoguePlaybackSettings.collectAsState(initial = DialoguePlaybackSettings())
    val translationContextEnabled by settingsRepository.translationContextEnabled.collectAsState(
        initial = SettingsRepository.DEFAULT_TRANSLATION_CONTEXT_ENABLED
    )
    val translationContextSceneCount by settingsRepository.translationContextSceneCount.collectAsState(
        initial = SettingsRepository.DEFAULT_TRANSLATION_CONTEXT_SCENE_COUNT
    )
    var playerName by rememberSaveable { mutableStateOf("") }
    var playerGender by rememberSaveable {
        mutableStateOf(SettingsRepository.DEFAULT_PLAYER_GENDER)
    }
    var playerProfileLoaded by rememberSaveable { mutableStateOf(false) }
    var savedPlayerName by rememberSaveable { mutableStateOf("") }
    var savedPlayerGender by rememberSaveable { mutableStateOf(SettingsRepository.DEFAULT_PLAYER_GENDER) }
    var profileSaveState by remember { mutableStateOf(MasterProfileSaveState.IDLE) }
    var showDiscardConfirmation by rememberSaveable { mutableStateOf(false) }
    val profileDirty = playerProfileLoaded &&
        (playerName.trim() != savedPlayerName || playerGender != savedPlayerGender)
    val profileSaving = profileSaveState == MasterProfileSaveState.SAVING
    val contextTitle = stringResource(R.string.settings_auto_11)

    LaunchedEffect(Unit) {
        // A configuration change must not replace an unsaved Master-profile draft.
        if (!playerProfileLoaded) {
            val profile = settingsRepository.playerProfile.first()
            playerName = profile.name
            playerGender = profile.gender
            savedPlayerName = profile.name.trim()
            savedPlayerGender = profile.gender
            playerProfileLoaded = true
        }
    }

    fun savePlayerProfile(returnAfterSave: Boolean = false) {
        if (!playerProfileLoaded || profileSaveState == MasterProfileSaveState.SAVING) return
        val nameToSave = playerName.trim()
        val genderToSave = playerGender
        profileSaveState = MasterProfileSaveState.SAVING
        scope.launch {
            try {
                saveProfile(nameToSave, genderToSave)
                savedPlayerName = nameToSave
                savedPlayerGender = genderToSave
                playerName = nameToSave
                profileSaveState = MasterProfileSaveState.SAVED
                if (returnAfterSave) onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                profileSaveState = MasterProfileSaveState.FAILED
            }
        }
    }

    fun requestBack() {
        if (profileSaveState == MasterProfileSaveState.SAVING) return
        if (profileDirty) showDiscardConfirmation = true else onBack()
    }

    // Registered inside the page, after the host's navigation handler, for system back too.
    BackHandler { requestBack() }
    if (showDiscardConfirmation) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirmation = false },
            title = { Text(stringResource(R.string.settings_master_profile_unsaved_title)) },
            text = { Text(stringResource(R.string.settings_master_profile_unsaved_message)) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { showDiscardConfirmation = false }) {
                        Text(stringResource(R.string.settings_master_profile_keep_editing))
                    }
                    TextButton(onClick = { showDiscardConfirmation = false; onBack() }) {
                        Text(stringResource(R.string.settings_master_profile_discard), color = MaterialTheme.colorScheme.error)
                    }
                    Button(onClick = {
                        showDiscardConfirmation = false
                        savePlayerProfile(returnAfterSave = true)
                    }) {
                        Text(stringResource(R.string.settings_master_save_return))
                    }
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = FgoUiColors.topAppBarColors(),
                title = {
                    Text(stringResource(if (masterOnly) R.string.settings_master_profile_title else R.string.settings_auto_27))
                },
                navigationIcon = {
                    TextButton(colors = FgoUiColors.textButtonColors(), enabled = !profileSaving, onClick = ::requestBack) {
                        Text(stringResource(R.string.settings_auto_49), color = FgoUiColors.blueText)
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
            if (!masterOnly) {
                TranslationPreferenceCard(title = stringResource(R.string.settings_translation_language_display)) {
                    PreferenceSwitchRow(
                        title = stringResource(R.string.settings_auto_29),
                        subtitle = stringResource(R.string.settings_auto_12),
                        checked = showOriginalGameText,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.setShowOriginalGameText(enabled) }
                        }
                    )
                }

                TranslationPreferenceCard(title = stringResource(R.string.dialogue_playback_title), headerAction = {
                    TextButton(onClick = { scope.launch { settingsRepository.resetDialoguePlayback() } }) {
                        Text(stringResource(R.string.dialogue_playback_reset))
                    }
                }) {
                    DialoguePlaybackPreferences(dialoguePlayback, targetLanguage, showOriginalGameText,
                        onSpeed = { scope.launch { settingsRepository.setDialogueTextSpeed(it) } },
                        onPause = { scope.launch { settingsRepository.setDialoguePunctuationPause(it) } })
                }

                TranslationPreferenceCard(title = contextTitle, headerAction = {
                    Switch(
                        modifier = Modifier.semantics { contentDescription = contextTitle },
                        checked = translationContextEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.setTranslationContextEnabled(enabled) }
                        }
                    )
                }) {
                    Text(stringResource(R.string.settings_auto_1), style = MaterialTheme.typography.bodySmall,
                        color = FgoSettingsColors.supporting)
                    TranslationContextSceneCountSelector(
                        sceneCount = translationContextSceneCount,
                        enabled = translationContextEnabled,
                        onSceneCountChange = { count ->
                            scope.launch { settingsRepository.setTranslationContextSceneCount(count) }
                        }
                    )
                    if (!translationContextEnabled) {
                        Text(
                            stringResource(R.string.settings_translation_context_disabled_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = FgoUiColors.text(darkAlpha = 0.6f, secondary = true)
                        )
                    }
                }
            }

            TranslationPreferenceCard(title = if (masterOnly) null else stringResource(R.string.settings_master_profile_title)) {
                if (!masterOnly) {
                    Text(stringResource(R.string.settings_master_profile_save_hint),
                        style = MaterialTheme.typography.bodySmall, color = FgoSettingsColors.supporting)
                }
                OutlinedTextField(
                    colors = FgoUiColors.outlinedTextFieldColors(),
                    value = playerName,
                    onValueChange = {
                        playerName = it
                        profileSaveState = MasterProfileSaveState.IDLE
                    },
                    label = { Text(stringResource(R.string.settings_auto_28)) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.settings_auto_19)) },
                    singleLine = true,
                    enabled = playerProfileLoaded && !profileSaving
                )
                if (playerProfileLoaded) {
                    PlayerGenderSelector(
                        selectedGender = playerGender,
                        enabled = !profileSaving,
                        onSelect = { gender ->
                            playerGender = gender
                            profileSaveState = MasterProfileSaveState.IDLE
                        }
                    )
                }
                val profileStatus = when {
                    profileSaving -> R.string.settings_master_profile_saving
                    profileSaveState == MasterProfileSaveState.FAILED -> R.string.settings_master_profile_save_failed
                    profileDirty -> R.string.settings_master_profile_unsaved
                    profileSaveState == MasterProfileSaveState.SAVED -> R.string.settings_auto_42
                    else -> null
                }
                if (profileStatus != null) {
                    Text(
                        stringResource(profileStatus),
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            profileSaveState == MasterProfileSaveState.FAILED -> MaterialTheme.colorScheme.error
                            profileDirty && !profileSaving -> FgoUiColors.warning
                            else -> FgoSettingsColors.value
                        },
                        modifier = Modifier.align(Alignment.End)
                    )
                }
                Button(
                    shape = FgoUiStyle.buttonShape,
                    enabled = playerProfileLoaded && !profileSaving,
                    onClick = { savePlayerProfile() },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(stringResource(R.string.settings_auto_51))
                }
            }
        }
    }
}

@Composable
private fun TranslationPreferenceCard(
    title: String?, headerAction: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit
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
            if (title != null) {
                if (headerAction == null) Text(title, style = MaterialTheme.typography.titleMedium)
                else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    headerAction()
                }
            }
            content()
        }
    }
}

private val playerGenderOptions = listOf(
    PlayerGenderOption(
        gender = SettingsRepository.PLAYER_GENDER_MALE,
        labelRes = R.string.settings_gender_male
    ),
    PlayerGenderOption(
        gender = SettingsRepository.PLAYER_GENDER_FEMALE,
        labelRes = R.string.settings_gender_female
    )
)

private data class PlayerGenderOption(
    val gender: String,
    @StringRes val labelRes: Int
)

@Composable
private fun PlayerGenderSelector(
    selectedGender: String,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    val normalizedGender = SettingsRepository.normalizePlayerGender(selectedGender)
    val selectedOption = playerGenderOptions.first { it.gender == normalizedGender }
    var showPicker by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.Button) { showPicker = true },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.settings_auto_41),
            style = MaterialTheme.typography.bodyMedium,
            color = FgoUiColors.text(darkAlpha = 0.7f, secondary = true)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            Surface(
                modifier = Modifier.widthIn(min = 96.dp).heightIn(min = 48.dp),
                shape = MaterialTheme.shapes.small,
                color = FgoUiColors.optionContainer(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)),
                border = BorderStroke(
                    width = 1.dp,
                    color = FgoUiColors.controlOutline(MaterialTheme.colorScheme.outline.copy(alpha = 0.34f))
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = stringResource(selectedOption.labelRes),
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Icon(
                        painter = painterResource(R.drawable.ic_settings_chevron_right),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showPicker) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text(stringResource(R.string.settings_auto_41)) },
            text = {
                Column(
                    modifier = Modifier
                        .selectableGroup()
                        .verticalScroll(rememberScrollState())
                ) {
                    playerGenderOptions.forEach { option ->
                        val selected = option.gender == normalizedGender
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected = selected, role = Role.RadioButton) {
                                    showPicker = false
                                    onSelect(option.gender)
                                }
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(
                                text = stringResource(option.labelRes),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    colors = FgoUiColors.textButtonColors(),
                    onClick = { showPicker = false }
                ) {
                    Text(stringResource(R.string.home_cancel))
                }
            }
        )
    }
}

@Composable
private fun TranslationContextSceneCountSelector(
    sceneCount: Int,
    enabled: Boolean,
    onSceneCountChange: (Int) -> Unit
) {
    val safeCount = SettingsRepository.normalizeTranslationContextSceneCount(sceneCount)
    val contentColor = FgoUiColors.text(
        MaterialTheme.colorScheme.onSurface.copy(
            alpha = if (enabled) 0.82f else 0.38f
        ),
        enabled = enabled
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.settings_auto_25),
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor
            )
            Text(
                stringResource(R.string.settings_context_scenes, safeCount),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) FgoUiColors.blueText else FgoSettingsColors.value(enabled = false)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                SettingsRepository.MIN_TRANSLATION_CONTEXT_SCENE_COUNT.toString(),
                style = MaterialTheme.typography.bodySmall,
                color = contentColor
            )
            FgoSettingsSlider(
                value = safeCount.toFloat(),
                onValueChange = { rawValue ->
                    val normalizedCount = SettingsRepository.normalizeTranslationContextSceneCount(
                        rawValue.roundToInt()
                    )
                    if (normalizedCount != safeCount) {
                        onSceneCountChange(normalizedCount)
                    }
                },
                enabled = enabled,
                valueRange = SettingsRepository.MIN_TRANSLATION_CONTEXT_SCENE_COUNT.toFloat()..
                    SettingsRepository.MAX_TRANSLATION_CONTEXT_SCENE_COUNT.toFloat(),
                steps = SettingsRepository.MAX_TRANSLATION_CONTEXT_SCENE_COUNT -
                    SettingsRepository.MIN_TRANSLATION_CONTEXT_SCENE_COUNT - 1,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            )
            Text(
                SettingsRepository.MAX_TRANSLATION_CONTEXT_SCENE_COUNT.toString(),
                style = MaterialTheme.typography.bodySmall,
                color = contentColor
            )
        }
    }
}

@Composable
private fun PreferenceSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = FgoUiColors.text(darkAlpha = 0.82f)
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = FgoUiColors.text(darkAlpha = 0.6f, secondary = true)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            modifier = Modifier.semantics { contentDescription = title },
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
