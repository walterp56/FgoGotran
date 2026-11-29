package com.fgogotran.storylibrary

/**
 * Skips the Story Library fast OCR once the scene is known not to be in the pack.
 *
 * The fast path reads two fixed bands and then asks the pack whether the read matched.
 * On a chapter the pack does not cover, that read is wasted work on every line: the full
 * OCR has to run anyway and the API fallback answers. After [missLimit] consecutive probe
 * misses the gate suppresses the fast path until the scene changes or a pack line matches,
 * so a covered chapter restores it on the next frame.
 */
internal class StoryFastPathGate(private val missLimit: Int = 3) {

    private var misses = 0

    /** True while the fast path is skipped for this scene. */
    var isSuppressed: Boolean = false
        private set

    /** One probe miss; true when it just crossed the limit and suppressed the fast path. */
    fun onProbeMiss(): Boolean {
        misses++
        if (isSuppressed || misses < missLimit) return false
        isSuppressed = true
        return true
    }

    /** The pack matched a fast read, so the chapter is covered. */
    fun onProbeHit() {
        misses = 0
    }

    /** A line from the pack arrived (possibly through the full pipeline): re-enable it. */
    fun onPackHit() {
        misses = 0
        isSuppressed = false
    }

    /** Scene or workflow changed. */
    fun onSceneChanged() {
        misses = 0
        isSuppressed = false
    }
}
