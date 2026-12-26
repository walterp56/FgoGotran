package com.fgogotran.ui.theme

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * Material 3 dark color scheme for FgoGotran.
 *
 * Colors:
 * - Primary: Light blue (#90CAF9) — used for buttons, highlights, JP labels
 * - Secondary: Purple (#CE93D8) — used for CN labels, secondary elements
 * - Tertiary: Amber (#FFD54F) — used sparingly for accent
 * - Surface: Dark gray (#1E1E1E) — card backgrounds
 * - Background: Near-black (#121212) — root background, matches FGO's dark UI
 */
internal val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF90CAF9),
    secondary = Color(0xFFCE93D8),
    tertiary = Color(0xFFFFD54F),
    background = Color(0xFF121212),
    surface = Color(0xFF1E1E1E),
    onPrimary = Color.Black,
    onSecondary = Color.Black,
    onBackground = Color.White,
    onSurface = Color.White,
)

/**
 * Chaldea Daylight light palette: airy cool-slate canvas (#F3F6FA), crisp white cards/dialogs,
 * and unified Chaldea blue (#1560A8) primary paired with violet secondary and gold tertiary
 * to mirror DarkColorScheme's visual hierarchy.
 */
internal val LightColorScheme = lightColorScheme(
    primary = Color(0xFF1560A8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDEBF8),
    onPrimaryContainer = Color(0xFF0B3560),
    secondary = Color(0xFF6E4F8E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE4EDF7),
    onSecondaryContainer = Color(0xFF143252),
    tertiary = Color(0xFFE6B422),
    onTertiary = Color(0xFF2B1D00),
    tertiaryContainer = Color(0xFFFEF3D0),
    onTertiaryContainer = Color(0xFF5C3D00),
    background = Color(0xFFF3F6FA),
    onBackground = Color(0xFF16202E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16202E),
    surfaceVariant = Color(0xFFECF1F7),
    onSurfaceVariant = Color(0xFF556478),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF1E2937),
    inverseOnSurface = Color(0xFFF3F6FA),
    inversePrimary = Color(0xFF90CAF9),
    error = Color(0xFFC6373B),
    onError = Color.White,
    errorContainer = Color(0xFFFDE8E8),
    onErrorContainer = Color(0xFF6E1418),
    outline = Color(0xFF7C8C9E),
    outlineVariant = Color(0xFFDCE3EC),
    scrim = Color.Black,
    surfaceDim = Color(0xFFDFE6F0),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFBFD),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE2E8F0),
)

/** Scoped to the Activity UI; fixed game-facing overlays do not use this theme. */
internal val LocalFgoDarkTheme = staticCompositionLocalOf { true }

internal object FgoUiColors {
    internal val lightDisabledText = Color(0xFF94A0B0)
    internal val lightChevron = Color(0xFF6E7E91)
    internal val lightIconBadgeContainer = Color(0xFFE8F1FB)
    internal val lightSecondaryBadgeContainer = Color(0xFFF1EBF8)
    internal val lightFilledBadge = Color(0xFF1B4D7E)
    internal val lightHighlightCardContainer = Color(0xFFEBF3FC)
    internal val lightHighlightCardBorder = Color(0xFFBFD7F2)
    internal val lightOptionUnselectedContainer = Color(0xFFF6F8FB)
    internal val lightOptionUnselectedBorder = Color(0xFFC5D0DE)
    internal val lightTopBarScrolledContainer = Color(0xFFE9EFF7)
    internal val darkSuccess = Color(0xFF4CAF50)
    internal val lightSuccess = Color(0xFF1B7A4B)
    internal val darkWarning = Color(0xFFFF9800)
    internal val lightWarning = Color(0xFFA15500)

    /** Standard cards use crisp white in light mode; highlighted callouts can opt into a soft tint. */
    @Composable
    fun cardColors(
        darkContainerColor: Color = MaterialTheme.colorScheme.surface,
        lightContainerColor: Color = MaterialTheme.colorScheme.surface,
    ): CardColors =
        CardDefaults.cardColors(
            containerColor = if (LocalFgoDarkTheme.current) darkContainerColor else lightContainerColor
        )

    /** Soft blue-tinted icon badges in light mode, matching dark mode's primaryContainer badges. */
    @Composable
    fun accentContainer(darkColor: Color): Color =
        if (LocalFgoDarkTheme.current) darkColor else lightIconBadgeContainer

    @Composable
    fun accentContent(darkColor: Color): Color =
        if (LocalFgoDarkTheme.current) darkColor else MaterialTheme.colorScheme.primary

    /** Soft violet secondary badges (e.g. Guide mode chips) matching dark mode's purple accent. */
    @Composable
    fun secondaryBadgeContainer(darkColor: Color): Color =
        if (LocalFgoDarkTheme.current) darkColor else lightSecondaryBadgeContainer

    @Composable
    fun secondaryBadgeContent(darkColor: Color): Color =
        if (LocalFgoDarkTheme.current) darkColor else MaterialTheme.colorScheme.secondary

    /** Tinted informational badges in light mode; filled guide badges use deep Chaldea blue. */
    @Composable
    fun informationContainer(darkColor: Color, filled: Boolean = false): Color =
        if (LocalFgoDarkTheme.current) darkColor else if (filled) {
            lightFilledBadge
        } else {
            lightIconBadgeContainer
        }

    /** Unified brand blue across both dark (#90CAF9) and light (#1560A8) themes. */
    val blueText: Color
        @Composable get() = MaterialTheme.colorScheme.primary

    /** Passive disclosure chevrons stay calm slate in light mode; dark mode keeps its blue tint. */
    val chevron: Color
        @Composable get() = if (LocalFgoDarkTheme.current) MaterialTheme.colorScheme.primary else lightChevron

    @Composable
    fun outlinedButtonColors(): ButtonColors = ButtonDefaults.outlinedButtonColors()

    @Composable
    fun textButtonColors(): ButtonColors = ButtonDefaults.textButtonColors()

    @Composable
    fun filterChipColors(): SelectableChipColors = if (LocalFgoDarkTheme.current) {
        FilterChipDefaults.filterChipColors()
    } else {
        FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surface,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
            selectedTrailingIconColor = MaterialTheme.colorScheme.primary,
        )
    }

    /** Dark styling is kept verbatim; light text uses solid, readable semantic colours. */
    @Composable
    fun text(darkAlpha: Float, secondary: Boolean = false, enabled: Boolean = true): Color =
        text(MaterialTheme.colorScheme.onSurface.copy(alpha = darkAlpha), secondary, enabled)

    @Composable
    fun text(darkColor: Color, secondary: Boolean = false, enabled: Boolean = true): Color =
        if (LocalFgoDarkTheme.current) darkColor else when {
            !enabled -> lightDisabledText
            secondary -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        }

    @Composable
    fun disabledContent(darkColor: Color, enabled: Boolean): Color =
        if (LocalFgoDarkTheme.current || enabled) darkColor else lightDisabledText

    @Composable
    fun optionContainer(darkColor: Color, selected: Boolean = false, enabled: Boolean = true): Color =
        if (LocalFgoDarkTheme.current) darkColor else when {
            !enabled -> MaterialTheme.colorScheme.surfaceVariant
            selected -> MaterialTheme.colorScheme.primaryContainer
            else -> lightOptionUnselectedContainer
        }

    @Composable
    fun controlOutline(darkColor: Color, selected: Boolean = false, enabled: Boolean = true): Color =
        if (LocalFgoDarkTheme.current) darkColor else when {
            !enabled -> MaterialTheme.colorScheme.outlineVariant
            selected -> MaterialTheme.colorScheme.primary
            else -> lightOptionUnselectedBorder
        }

    @Composable
    fun outlinedTextFieldColors(): TextFieldColors = if (LocalFgoDarkTheme.current) {
        OutlinedTextFieldDefaults.colors()
    } else {
        OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color(0xFFFAFBFD),
            unfocusedContainerColor = Color(0xFFF8FAFC),
            disabledContainerColor = Color(0xFFEFF3F8),
            errorContainerColor = Color(0xFFFFFAFA),
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            focusedLabelColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            disabledTextColor = lightDisabledText,
            disabledLabelColor = lightDisabledText,
            disabledPlaceholderColor = lightDisabledText,
            disabledBorderColor = MaterialTheme.colorScheme.outlineVariant,
        )
    }

    /** Elevated white search box on the light canvas; dark mode keeps default OutlinedTextField. */
    @Composable
    fun searchFieldColors(): TextFieldColors = if (LocalFgoDarkTheme.current) {
        OutlinedTextFieldDefaults.colors()
    } else {
        OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun topAppBarColors(): TopAppBarColors = if (LocalFgoDarkTheme.current) {
        TopAppBarDefaults.topAppBarColors()
    } else {
        TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = lightTopBarScrolledContainer,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            navigationIconContentColor = MaterialTheme.colorScheme.primary,
            actionIconContentColor = MaterialTheme.colorScheme.primary,
        )
    }

    val success: Color
        @Composable get() = if (LocalFgoDarkTheme.current) darkSuccess else lightSuccess

    val warning: Color
        @Composable get() = if (LocalFgoDarkTheme.current) darkWarning else lightWarning
}

/** Light-only subtle card hairlines while preserving Material 3 pill geometry across both themes. */
internal object FgoUiStyle {
    val cardBorder: BorderStroke?
        @Composable get() = if (LocalFgoDarkTheme.current) null else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        }

    val highlightCardBorder: BorderStroke?
        @Composable get() = if (LocalFgoDarkTheme.current) null else {
            BorderStroke(1.dp, FgoUiColors.lightHighlightCardBorder)
        }

    @Composable
    fun controlShape(darkShape: Shape): Shape = darkShape

    val buttonShape: Shape
        @Composable get() = ButtonDefaults.shape
}

/** The caller resolves the saved preference against the phone's current night mode. */
@Composable
fun FgoGotranTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        val background = colorScheme.background.toArgb()
        val backgroundDrawable = remember(background) { ColorDrawable(background) }
        SideEffect {
            val window = (view.context as Activity).window
            window.setBackgroundDrawable(backgroundDrawable)
            window.statusBarColor = background
            window.navigationBarColor = background
            window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalFgoDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
