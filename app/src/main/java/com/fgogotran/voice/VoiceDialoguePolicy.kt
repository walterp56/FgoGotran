package com.fgogotran.voice

/**
 * Whether the dialogue the overlay just rendered may be spoken.
 *
 * The render path is the only place that proves the spoken line is the line on screen, so
 * the decision uses only what that render committed. A trusted API result speaks directly.
 * A chapter-pack line is a stored line from the offline Story Library pack: it is displayed
 * verbatim, but it is never prompt context, so
 * [com.fgogotran.translation.TranslateResult.trustedForContext] is false for it and the
 * pack flag has to be read separately. Untrusted results that are not pack lines — source
 * echoes, masked text and failures — are never spoken.
 */
internal object VoiceDialoguePolicy {
    fun canSpeakRenderedDialogue(
        renderedDialogue: Boolean,
        trustedForContext: Boolean,
        chapterPack: Boolean
    ): Boolean = renderedDialogue && (trustedForContext || chapterPack)
}
