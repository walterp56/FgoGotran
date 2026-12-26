package com.fgogotran.ui.theme

import androidx.compose.ui.graphics.Color
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LightThemePaletteTest {

    @Test
    fun `dark color scheme stays unchanged`() {
        assertEquals(Color(0xFF90CAF9), DarkColorScheme.primary)
        assertEquals(Color(0xFFCE93D8), DarkColorScheme.secondary)
        assertEquals(Color(0xFFFFD54F), DarkColorScheme.tertiary)
        assertEquals(Color(0xFF121212), DarkColorScheme.background)
        assertEquals(Color(0xFF1E1E1E), DarkColorScheme.surface)
        assertEquals(Color.Black, DarkColorScheme.onPrimary)
        assertEquals(Color.White, DarkColorScheme.onBackground)
        assertEquals(Color.White, DarkColorScheme.onSurface)
    }

    @Test
    fun `light surfaces elevate cleanly above the canvas including dialogs`() {
        val bgLum = relativeLuminance(LightColorScheme.background)
        val surfaceLum = relativeLuminance(LightColorScheme.surface)
        val dialogLum = relativeLuminance(LightColorScheme.surfaceContainerHigh)
        val menuLum = relativeLuminance(LightColorScheme.surfaceContainer)

        assertTrue(surfaceLum > bgLum, "Cards/sheets must be lighter than the canvas")
        assertTrue(dialogLum >= surfaceLum, "AlertDialogs (surfaceContainerHigh) must not be darker than cards")
        assertTrue(menuLum >= surfaceLum, "DropdownMenus (surfaceContainer) must not be darker than cards")
    }

    @Test
    fun `disabled text is visibly distinct from secondary text`() {
        assertNotEquals(LightColorScheme.onSurfaceVariant, FgoUiColors.lightDisabledText)
        assertTrue(
            relativeLuminance(FgoUiColors.lightDisabledText) >
                relativeLuminance(LightColorScheme.onSurfaceVariant),
            "Disabled text should be lighter than active secondary text on light surfaces"
        )
    }

    @Test
    fun `light palette meets WCAG AA text and UI contrast ratios`() {
        val textPairs = listOf(
            "ink on card" to (LightColorScheme.onSurface to LightColorScheme.surface),
            "ink on canvas" to (LightColorScheme.onBackground to LightColorScheme.background),
            "secondary text on card" to (LightColorScheme.onSurfaceVariant to LightColorScheme.surface),
            "secondary text on canvas" to (LightColorScheme.onSurfaceVariant to LightColorScheme.background),
            "primary blue on card" to (LightColorScheme.primary to LightColorScheme.surface),
            "primary blue on canvas" to (LightColorScheme.primary to LightColorScheme.background),
            "onPrimary on primary" to (LightColorScheme.onPrimary to LightColorScheme.primary),
            "onPrimaryContainer on primaryContainer" to (LightColorScheme.onPrimaryContainer to LightColorScheme.primaryContainer),
            "primary on icon badge" to (LightColorScheme.primary to FgoUiColors.lightIconBadgeContainer),
            "secondary violet on mode chip" to (LightColorScheme.secondary to FgoUiColors.lightSecondaryBadgeContainer),
            "onSecondaryContainer on secondaryContainer" to (LightColorScheme.onSecondaryContainer to LightColorScheme.secondaryContainer),
            "onTertiary on gold tertiary" to (LightColorScheme.onTertiary to LightColorScheme.tertiary),
            "onTertiaryContainer on tertiaryContainer" to (LightColorScheme.onTertiaryContainer to LightColorScheme.tertiaryContainer),
            "success on card" to (FgoUiColors.lightSuccess to LightColorScheme.surface),
            "success on canvas" to (FgoUiColors.lightSuccess to LightColorScheme.background),
            "warning on card" to (FgoUiColors.lightWarning to LightColorScheme.surface),
            "warning on canvas" to (FgoUiColors.lightWarning to LightColorScheme.background),
            "error on card" to (LightColorScheme.error to LightColorScheme.surface),
            "onErrorContainer on errorContainer" to (LightColorScheme.onErrorContainer to LightColorScheme.errorContainer),
            "white on filled guide badge" to (Color.White to FgoUiColors.lightFilledBadge),
        )
        for ((label, pair) in textPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(ratio >= 4.5, "$label contrast $ratio is below WCAG AA 4.5:1")
        }

        val uiComponentPairs = listOf(
            "outline on card" to (LightColorScheme.outline to LightColorScheme.surface),
            "outline on canvas" to (LightColorScheme.outline to LightColorScheme.background),
            "passive chevron on card" to (FgoUiColors.lightChevron to LightColorScheme.surface),
        )
        for ((label, pair) in uiComponentPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(ratio >= 3.0, "$label contrast $ratio is below WCAG UI 3.0:1")
        }
    }

    @Test
    fun `xml themes stay synchronized with compose color schemes`() {
        val lightXml = resourceFile("values/themes.xml")
        assertTrue(lightXml.contains("<item name=\"android:windowBackground\">#F3F6FA</item>"))
        assertTrue(lightXml.contains("<item name=\"android:statusBarColor\">#F3F6FA</item>"))
        assertTrue(lightXml.contains("<item name=\"android:navigationBarColor\">#F3F6FA</item>"))
        assertTrue(lightXml.contains("<item name=\"android:windowBackground\">#FFFFFF</item>"))
        assertTrue(lightXml.contains("<item name=\"colorAccent\">#1560A8</item>"))
        assertTrue(lightXml.contains("<item name=\"android:textColorPrimary\">#16202E</item>"))
        assertTrue(lightXml.contains("<item name=\"android:textColorSecondary\">#556478</item>"))

        val nightXml = resourceFile("values-night/themes.xml")
        assertTrue(nightXml.contains("<item name=\"android:windowBackground\">#121212</item>"))
    }

    private fun resourceFile(relativePath: String): String = listOf(
        File("src/main/res/$relativePath"),
        File("app/src/main/res/$relativePath"),
    ).first(File::isFile).readText().replace("\r\n", "\n")

    private fun relativeLuminance(color: Color): Double {
        fun channel(v: Float): Double = if (v <= 0.03928f) {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
