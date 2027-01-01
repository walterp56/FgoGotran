package com.fgogotran.overlay

import kotlin.math.pow

/** Elapsed time since the expected game-tap release, independent of callback latency. */
internal object ChoiceExitController {
    const val UNSELECTED_HOLD_MS = 140L
    const val UNSELECTED_FADE_MS = 500L
    const val SELECTED_HOLD_MS = 740L
    const val SELECTED_FADE_MS = 600L
    const val DURATION_MS = SELECTED_HOLD_MS + SELECTED_FADE_MS
    /** Native FGO fires the selection echo on the same frame the unselected rows begin fading. */
    const val SELECTION_START_MS = UNSELECTED_HOLD_MS
    const val SELECTION_EFFECT_MS = 250L
    const val SELECTION_END_MS = SELECTION_START_MS + SELECTION_EFFECT_MS
    private const val SELECTION_BRIGHT_HOLD_MS = 90L
    private const val SELECTION_MAX_ALPHA = 255
    private const val SELECTION_MAX_SCALE = 2f
    private const val SELECTION_SCALE_EXPONENT = 0.82

    fun selectionScale(elapsedMs: Long): Float {
        if (elapsedMs <= SELECTION_START_MS) return 1f
        if (elapsedMs >= SELECTION_END_MS) return SELECTION_MAX_SCALE
        val progress = (elapsedMs - SELECTION_START_MS).toDouble() / SELECTION_EFFECT_MS.toDouble()
        // Native FGO jumps briskly on the first frame (~1.20x at +33ms) then eases smoothly to 2.0x.
        return 1f + (SELECTION_MAX_SCALE - 1f) * progress.pow(SELECTION_SCALE_EXPONENT).toFloat()
    }

    fun selectionAlpha(elapsedMs: Long): Int {
        if (elapsedMs <= SELECTION_START_MS || elapsedMs >= SELECTION_END_MS) return 0
        val echoElapsed = elapsedMs - SELECTION_START_MS
        return if (echoElapsed <= SELECTION_BRIGHT_HOLD_MS) {
            // At zero the copy overlaps the original exactly; start on the first expanded frame.
            SELECTION_MAX_ALPHA
        } else {
            (SELECTION_MAX_ALPHA * (SELECTION_EFFECT_MS - echoElapsed) /
                (SELECTION_EFFECT_MS - SELECTION_BRIGHT_HOLD_MS)).toInt()
        }
    }

    fun alpha(selected: Boolean, elapsedMs: Long): Int {
        val hold = if (selected) SELECTED_HOLD_MS else UNSELECTED_HOLD_MS
        val fade = if (selected) SELECTED_FADE_MS else UNSELECTED_FADE_MS
        if (elapsedMs <= hold) return 255
        if (elapsedMs >= hold + fade) return 0
        val remaining = hold + fade - elapsedMs
        // The sampled game footage fades quickly at first, then eases towards transparent.
        return (255L * remaining * remaining / (fade * fade)).toInt()
    }

    /**
     * Lead text opacity so the dark plate stays opaque while the underlying Japanese choice is
     * still bright, preventing source text bleed-through while fading smoothly once below half.
     */
    fun backgroundAlpha(selected: Boolean, elapsedMs: Long): Int =
        (alpha(selected, elapsedMs) * 2).coerceAtMost(255)

    /** An underlay beneath the existing flattened patch, preserving its exact glyph pixels. */
    fun additionalBackgroundAlpha(selected: Boolean, elapsedMs: Long): Int {
        val text = alpha(selected, elapsedMs)
        if (text == 255) return 0
        return (backgroundAlpha(selected, elapsedMs) - text) * 255 / (255 - text)
    }

    /** Zero requests a display frame; positive delays skip the static hold intervals. */
    fun nextUpdateDelayMs(
        elapsedMs: Long,
        hasUnselected: Boolean,
        hasSelectedEffect: Boolean = false,
        hasTapEffect: Boolean = false
    ): Long? = when {
        elapsedMs >= DURATION_MS -> null
        hasTapEffect && elapsedMs < ChoiceTapEffect.DURATION_MS -> 0L
        (hasUnselected || hasSelectedEffect) && elapsedMs < UNSELECTED_HOLD_MS -> UNSELECTED_HOLD_MS - elapsedMs
        hasSelectedEffect && elapsedMs < SELECTION_END_MS -> 0L
        hasUnselected && elapsedMs < UNSELECTED_HOLD_MS + UNSELECTED_FADE_MS -> 0L
        elapsedMs < SELECTED_HOLD_MS -> SELECTED_HOLD_MS - elapsedMs
        else -> 0L
    }
}
