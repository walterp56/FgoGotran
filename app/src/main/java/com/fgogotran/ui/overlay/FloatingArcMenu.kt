package com.fgogotran.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.fgogotran.localization.LocalizedText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.translation.TranslationMode

private const val SCRIM_ALPHA = 0.08f
private val MenuSurface = Color(0xFF182335).copy(alpha = 0.92f)
private val MenuBorder = Color(0xFFA8B8CE).copy(alpha = 0.42f)
private val MenuAccent = Color(0xFF1D63A8)
private val MenuAccentBorder = Color(0xFF90CAF9).copy(alpha = 0.72f)
private val MenuText = Color(0xFFE7EBF0)
private val MenuStopSurface = Color(0xFF3B1B20).copy(alpha = 0.94f)
private val MenuStopBorder = Color(0xFFFF9494).copy(alpha = 0.45f)
private val MenuStopText = Color(0xFFFF9494)
private val MenuToggleOff = Color(0xFF4D5A6E)

@Composable
fun FloatingArcMenu(
    translationMode: TranslationMode,
    battleModeActive: Boolean,
    dialogueModeActive: Boolean,
    gameServer: String,
    liveVoiceTranslationEnabled: Boolean,
    buttonCenterX: Int,
    buttonCenterY: Int,
    onDismiss: () -> Unit,
    onTranslationModeChange: (TranslationMode) -> Unit,
    onBattleModeSelect: () -> Unit,
    onDialogueModeSelect: () -> Unit,
    onLiveVoiceTranslationToggle: (Boolean) -> Unit,
    onCropTranslateClick: () -> Unit,
    onHistoryClick: () -> Unit,
    onCloseClick: () -> Unit
) {
    val density = LocalDensity.current
    val isJapaneseServer =
        SettingsRepository.normalizeGameServer(gameServer) == SettingsRepository.GAME_SERVER_JP
    val labels = ArcMenuAction.entries.associateWith { stringResource(it.label) }
    val more = stringResource(R.string.menu_more)
    val back = stringResource(R.string.menu_back)
    val selected = when {
        battleModeActive -> ArcMenuAction.BATTLE
        dialogueModeActive -> ArcMenuAction.SUMMON
        else -> ArcMenuAction.story(translationMode)
    }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = LocalTextStyle.current.copy(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
    val navigationStyle = labelStyle.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val insets = WindowInsets.safeDrawing
    val layoutDirection = LocalLayoutDirection.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = SCRIM_ALPHA))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.TopStart
    ) {
        val bounds = with(density) {
            ArcMenuRect(
                insets.getLeft(this, layoutDirection).toDp().value + 8f,
                insets.getTop(this).toDp().value + 8f,
                maxWidth.value - insets.getRight(this, layoutDirection).toDp().value - 8f,
                maxHeight.value - insets.getBottom(this).toDp().value - 8f
            )
        }
        val labelSize = remember(labels, labelStyle, textMeasurer, density, bounds.width) {
            // Measure actual localized captions at the current Android font setting, with at most two lines.
            val widths = (listOf(64f, 80f, 96f, 112f, 128f, 144f) + bounds.width)
                .map { it.coerceAtMost(bounds.width).coerceAtLeast(1f) }.distinct()
            fun measureLabels(width: Float) =
                width to labels.values.map { label ->
                    textMeasurer.measure(
                        text = label,
                        style = labelStyle,
                        maxLines = 2,
                        constraints = Constraints(maxWidth = with(density) { (width - 8f).dp.roundToPx().coerceAtLeast(1) })
                    )
                }
            val (width, measured) = widths.asSequence().map(::measureLabels)
                .firstOrNull { (_, results) -> results.none { it.hasVisualOverflow } }
                ?: measureLabels(widths.last())
            val labelHeight = with(density) { measured.maxOf { it.size.height }.toDp().value }
            width to labelHeight
        }
        // Use an arrow when the translated caption would crowd out an action.
        val navCaptionSize = with(density) {
            listOf(more, back).maxOf {
                val size = textMeasurer.measure(it, navigationStyle, maxLines = 1).size
                maxOf(size.width, size.height)
            }.toDp().value + 12f
        }
        val useCaption = navCaptionSize <= 56f
        val navSize = if (useCaption) maxOf(48f, navCaptionSize) else 48f
        val anchorX = with(density) { buttonCenterX.toDp().value }
        val anchorY = with(density) { buttonCenterY.toDp().value }
        val standardLayout = ArcMenuGeometry.layout(
            bounds, anchorX, anchorY, labelSize.first, ArcMenuItemStyle.STANDARD.heightDp(labelSize.second), navSize)
        // Preserve the normal arc when all features fit; compact before adding overflow pages.
        val itemStyle = if (standardLayout?.capacity == 5)
            ArcMenuItemStyle.STANDARD else ArcMenuItemStyle.COMPACT
        val layout = if (itemStyle == ArcMenuItemStyle.STANDARD) standardLayout else ArcMenuGeometry.layout(
            bounds, anchorX, anchorY, labelSize.first, itemStyle.heightDp(labelSize.second), navSize,
            allowFlattening = true
        )
        if (layout == null) return@BoxWithConstraints // Even one action plus navigation cannot fit.
        val pages = remember(layout.capacity, translationMode, isJapaneseServer) {
            ArcMenuAction.pages(layout.capacity, translationMode, isJapaneseServer)
        }
        var page by remember(pages) { mutableStateOf(0) }
        pages[page].forEachIndexed { index, action ->
            val rect = layout.actions[index]
            ArcSector(
                action = action,
                label = labels.getValue(action),
                selected = action == selected,
                liveEnabled = liveVoiceTranslationEnabled,
                onClick = {
                    when (action) {
                        ArcMenuAction.LOG -> onHistoryClick()
                        ArcMenuAction.CROP -> onCropTranslateClick()
                        ArcMenuAction.BATTLE -> onBattleModeSelect()
                        ArcMenuAction.SUMMON -> onDialogueModeSelect()
                        ArcMenuAction.LIVE -> onLiveVoiceTranslationToggle(!liveVoiceTranslationEnabled)
                        ArcMenuAction.STOP -> onCloseClick()
                        ArcMenuAction.MANUAL, ArcMenuAction.SEMI, ArcMenuAction.AUTO ->
                            onTranslationModeChange(checkNotNull(action.storyMode))
                    }
                },
                labelStyle = labelStyle,
                itemStyle = itemStyle,
                modifier = Modifier
                    .offset(x = rect.left.dp, y = rect.top.dp)
                    .size(rect.width.dp, rect.height.dp)
            )
        }

        val nav = layout.navigation
        NavButton(
            label = when {
                page == pages.lastIndex -> if (useCaption) back else "‹"
                else -> if (useCaption) more else "›"
            },
            description = stringResource(R.string.menu_page, page + 1, pages.size),
            textStyle = navigationStyle,
            onClick = { page = (page + 1) % pages.size },
            modifier = Modifier
                .offset(x = nav.left.dp, y = nav.top.dp)
                .size(nav.width.dp, nav.height.dp)
        )
    }
}

@Composable
private fun ArcSector(
    action: ArcMenuAction,
    label: String,
    selected: Boolean,
    liveEnabled: Boolean,
    onClick: () -> Unit,
    labelStyle: TextStyle,
    itemStyle: ArcMenuItemStyle,
    modifier: Modifier
) {
    val interaction = when {
        action == ArcMenuAction.LIVE ->
            Modifier.toggleable(value = liveEnabled, role = Role.Switch) { onClick() }
        action.isMode ->
            Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        else -> Modifier.clickable(role = Role.Button, onClick = onClick)
    }
    val tileShape = RoundedCornerShape(16.dp)
    val background = when {
        action == ArcMenuAction.STOP -> MenuStopSurface
        selected -> MenuAccent
        else -> MenuSurface
    }
    val borderColor = when {
        action == ArcMenuAction.STOP -> MenuStopBorder
        selected -> MenuAccentBorder
        else -> MenuBorder
    }
    val contentColor = when {
        action == ArcMenuAction.STOP -> MenuStopText
        selected -> Color.White
        else -> MenuText
    }
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(background)
            .border(1.dp, borderColor, tileShape)
            .then(interaction)
            .padding(horizontal = 4.dp, vertical = itemStyle.verticalPaddingDp.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (action == ArcMenuAction.LIVE) {
            ToggleDot(on = liveEnabled)
        } else {
            MenuGlyph(checkNotNull(action.icon), contentColor, Modifier.size(itemStyle.iconSizeDp.dp))
        }
        Spacer(modifier = Modifier.size(itemStyle.labelGapDp.dp))
        Text(
            text = label,
            color = contentColor,
            style = labelStyle,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Only the expanded menu replaces mode initials with symbols alongside the full captions. */
@Composable
private fun MenuGlyph(icon: FloatingActionIcon, color: Color, modifier: Modifier) {
    when (icon) {
        FloatingActionIcon.AUTO -> Canvas(modifier) {
            val d = size.minDimension
            drawCircle(color, d * 0.45f, style = Stroke(d * 0.075f))
            drawPath(Path().apply {
                moveTo(d * 0.4f, d * 0.27f)
                lineTo(d * 0.73f, center.y)
                lineTo(d * 0.4f, d * 0.73f)
                close()
            }, color)
        }
        FloatingActionIcon.BATTLE -> Canvas(modifier) {
            val d = size.minDimension
            for (angle in listOf(-45f, 45f)) rotate(angle) {
                drawPath(Path().apply {
                    moveTo(center.x, 0f)
                    lineTo(d * 0.58f, d * 0.16f)
                    lineTo(d * 0.55f, d * 0.75f)
                    lineTo(d * 0.45f, d * 0.75f)
                    lineTo(d * 0.42f, d * 0.16f)
                    close()
                }, color)
                drawLine(color, Offset(d * 0.33f, d * 0.75f), Offset(d * 0.67f, d * 0.75f),
                    d * 0.09f, StrokeCap.Round)
                drawLine(color, Offset(center.x, d * 0.75f), Offset(center.x, d), d * 0.1f, StrokeCap.Round)
            }
        }
        FloatingActionIcon.DIALOGUE -> Canvas(modifier) {
            val d = size.minDimension
            drawPath(Path().apply {
                moveTo(center.x, 0f)
                quadraticTo(d * 0.56f, d * 0.44f, d, center.y)
                quadraticTo(d * 0.56f, d * 0.56f, center.x, d)
                quadraticTo(d * 0.44f, d * 0.56f, 0f, center.y)
                quadraticTo(d * 0.44f, d * 0.44f, center.x, 0f)
                close()
            }, color)
        }
        else -> FloatingActionGlyph(icon, modifier = modifier, color = color, contentScale = 1f)
    }
}

@Composable
private fun ToggleDot(on: Boolean) {
    Box(
        modifier = Modifier
            .size(width = 32.dp, height = 18.dp)
            .clip(CircleShape)
            .background(if (on) MenuAccent else MenuToggleOff)
            .padding(2.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(Modifier.size(14.dp).background(Color.White, CircleShape))
    }
}

@Composable
private fun NavButton(
    label: String,
    description: String,
    textStyle: TextStyle,
    onClick: () -> Unit,
    modifier: Modifier
) {
    Box(
        modifier = modifier
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            // The visible capsule is shorter than its 48dp (or larger) touch target.
            modifier = Modifier
                .fillMaxWidth()
                .background(MenuSurface, CircleShape)
                .border(1.dp, MenuBorder, CircleShape)
                .padding(vertical = 7.dp)
                .clearAndSetSemantics { },
            maxLines = 1,
            color = MenuText,
            style = textStyle,
            fontWeight = FontWeight.Bold
        )
    }
}
