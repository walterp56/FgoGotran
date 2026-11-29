package com.fgogotran.storylibrary

/**
 * When the overlay replaces a translation with the "chapter is not in the pack" warning.
 *
 * The warning is drawn in the dialogue box itself, and only for dialogue: choice buttons
 * are never translated by the fallback, so a button the pack cannot answer says nothing
 * about whether the chapter is covered. The warning starts on the third consecutive miss
 * and repeats on every miss until a pack line clears the breaker.
 */
internal object StoryFallbackWarningPolicy {
    fun showsInDialogueBox(
        unpacked: Boolean,
        dialogueLine: Boolean,
        packMissed: Boolean,
        fallbackEnabled: Boolean
    ): Boolean = unpacked && dialogueLine && packMissed && fallbackEnabled
}
