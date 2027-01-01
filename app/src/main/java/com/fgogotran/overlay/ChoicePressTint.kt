package com.fgogotran.overlay

import android.graphics.Color
import kotlin.math.roundToInt

/**
 * Native FGO choice button press tint curve (Unity NGUI UIButtonColor):
 * eases into a muted rose-red tint while pressed and smoothly recovers back to neutral
 * over ~200ms after release rather than snapping abruptly.
 */
internal object ChoicePressTint {
    const val PRESS_IN_MS = 160L
    const val RELEASE_OUT_MS = 200L
    const val MIN_VISIBLE_STRENGTH = 0.004f

    // Measured against native FGO pressed choice text (0624_060815_s1 f_0150: R~0.94, G~0.72, B~0.74).
    const val PRESSED_RED = 240
    const val PRESSED_GREEN = 184
    const val PRESSED_BLUE = 189

    fun strength(start: Float, target: Float, elapsedMs: Long, durationMs: Long): Float {
        val clampedStart = start.coerceIn(0f, 1f)
        val clampedTarget = target.coerceIn(0f, 1f)
        if (durationMs <= 0L || clampedStart == clampedTarget) return clampedTarget
        val progress = (elapsedMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        val eased = if (clampedTarget > clampedStart) {
            // Smooth ease-out on press-in so normal finger taps show a natural rose blush immediately.
            1f - (1f - progress) * (1f - progress)
        } else {
            // Native FGO recovers linearly from muted rose back to silver-white after release.
            progress
        }
        return (clampedStart + (clampedTarget - clampedStart) * eased).coerceIn(0f, 1f)
    }

    fun multiplyColor(strength: Float): Int {
        val s = strength.coerceIn(0f, 1f)
        val r = (255f + (PRESSED_RED - 255f) * s).roundToInt().coerceIn(0, 255)
        val g = (255f + (PRESSED_GREEN - 255f) * s).roundToInt().coerceIn(0, 255)
        val b = (255f + (PRESSED_BLUE - 255f) * s).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
