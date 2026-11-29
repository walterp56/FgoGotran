package com.fgogotran.storylibrary

/**
 * Circuit breaker for the Story Library API fallback.
 *
 * A pack miss is a normal outcome, so the fallback may patch a few lines. Three misses in a
 * row mean the chapter is not in the pack at all: from that line on the overlay stops
 * painting API translations and warns in the dialogue box instead, and it keeps warning on
 * every following miss. A pack line proves the chapter is covered again, clears the whole
 * state, and the next three misses start a new warning.
 *
 * A broken backup is a different problem. Three API failures in a row mean the API
 * configuration or the network is wrong rather than the pack, so that streak warns once and
 * pauses the fallback for [cooldownMillis] instead of retrying on every story frame.
 *
 * Unreadable text is counted separately: no API request is made for it, so it must not be
 * mixed into the API failure streak, and its warning points at the OCR instead.
 */
internal class StoryApiFallbackGuard(
    private val failureThreshold: Int = 3,
    private val unreadableThreshold: Int = 3,
    private val unpackedThreshold: Int = 3,
    private val cooldownMillis: Long = 60_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class Warning { API_FAILURE, INVALID_CREDENTIALS, UNREADABLE_TEXT }

    private var apiFailures = 0
    private var unreadableLines = 0
    private var packMisses = 0
    private var pausedUntil = 0L
    private var warnedForStreak = false
    private var warnedUnreadable = false
    private var warnedNoBackup = false

    /** True from the third consecutive pack miss until a line resolves in the pack. */
    var isUnpacked: Boolean = false
        private set

    /** False while the fallback is cooling down after a failure streak. */
    fun mayAttempt(): Boolean = clock() >= pausedUntil

    /** A pack line answered; it is neither an API failure nor an unreadable line. */
    fun onPackHit() {
        apiFailures = 0
        unreadableLines = 0
        packMisses = 0
        isUnpacked = false
        warnedUnreadable = false
        warnedNoBackup = false
    }

    /**
     * A readable dialogue line the pack could not answer.
     *
     * @return true on the line that just crossed [unpackedThreshold], so the caller can log
     *         the transition once; every later miss keeps [isUnpacked] true.
     */
    fun onPackMiss(): Boolean {
        packMisses++
        if (isUnpacked || packMisses < unpackedThreshold) return false
        isUnpacked = true
        return true
    }

    /**
     * A pack miss with no usable API backup (switch off or no key).
     *
     * The warning stays on every following miss until the pack answers again, so the
     * reader keeps seeing it in the dialogue box instead of once and never again.
     *
     * @return true on the first miss of the streak, so the caller records one diagnostic
     *         event instead of one per line.
     */
    fun onPackMissWithoutBackup(): Boolean {
        val first = !warnedNoBackup
        warnedNoBackup = true
        return first
    }

    fun onFallbackSuccess() {
        apiFailures = 0
        warnedForStreak = false
    }

    /**
     * One API failure. Credentials are reported immediately, other failures after
     * [failureThreshold] in a row; either way the fallback pauses.
     *
     * @return the warning to show, or null when the streak has already warned.
     */
    fun onFallbackFailure(credentialFailure: Boolean): Warning? {
        apiFailures++
        if (!credentialFailure && apiFailures < failureThreshold) return null
        pause()
        if (warnedForStreak) return null
        warnedForStreak = true
        return if (credentialFailure) Warning.INVALID_CREDENTIALS else Warning.API_FAILURE
    }

    /** One frame with no readable dialogue text; no API request is made for it. */
    fun onUnreadableText(): Warning? {
        unreadableLines++
        if (unreadableLines < unreadableThreshold || warnedUnreadable) return null
        warnedUnreadable = true
        return Warning.UNREADABLE_TEXT
    }

    /** Scene or chapter changed: every streak and the cooldown start over. */
    fun onSceneChanged() {
        apiFailures = 0
        unreadableLines = 0
        packMisses = 0
        isUnpacked = false
        pausedUntil = 0L
        warnedForStreak = false
        warnedUnreadable = false
        warnedNoBackup = false
    }

    private fun pause() {
        pausedUntil = clock() + cooldownMillis
    }
}
