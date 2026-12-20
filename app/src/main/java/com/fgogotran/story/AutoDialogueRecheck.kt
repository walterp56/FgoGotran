package com.fgogotran.story

import android.graphics.Rect
import com.fgogotran.ocr.FgoStoryTextPalette
import com.fgogotran.overlay.FgoViewportLayout
import com.fgogotran.story.AutoStoryScenePolicy.Stage
import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.read
import java.util.BitSet

/** One completed JP AUTO dialogue, valid only for the next scheduled capture. No bitmap ownership. */
internal class AutoDialogueRecheck<T> {
    companion object {
        fun eligible(expected: Stage, observed: Stage, markerEvidence: Boolean): Boolean =
            expected == Stage.DIALOGUE &&
                (observed == Stage.WAITING || (observed == Stage.CHOICES && markerEvidence))
    }

    private var pending: Pending<T>? = null
    var generation = 0L
        private set

    fun invalidate() {
        generation++
        pending = null
    }

    fun defer(value: T, ink: Ink, now: Long) {
        pending = Pending(value, ink, now, generation)
    }

    // Consume before capture so even a failed screenshot cannot leave an old answer queued.
    fun take(): Pending<T>? = pending.also { pending = null }

    class Pending<T>(val value: T, private val ink: Ink, val since: Long, private val generation: Long) {
        // Allow one ordinary poll with scheduling jitter, never resume after a long pause.
        fun current(now: Long, epoch: Long) = generation == epoch && now - since in 0..1_200L

        fun matches(pixels: FramePixelReader) = ink == Ink.capture(pixels)
    }

    /** Exact full-resolution text masks, including areas outside the old OCR boxes. */
    data class Ink private constructor(
        private val width: Int,
        private val height: Int,
        private val dialogue: BitSet,
        private val name: BitSet
    ) {
        companion object {
            fun unchanged(source: FramePixelReader, fresh: FramePixelReader): Ink? =
                capture(source)?.takeIf { it == capture(fresh) }

            fun capture(pixels: FramePixelReader): Ink? {
                if (pixels.width <= pixels.height) return null
                val regions = FgoViewportLayout.regionsForScreen(pixels.width, pixels.height)
                fun mask(bounds: Rect): BitSet {
                    val region = pixels.read(bounds)
                    val bits = BitSet(bounds.width() * bounds.height())
                    var index = 0
                    for (y in bounds.top until bounds.bottom) for (x in bounds.left until bounds.right) {
                        val color = region.getPixel(x, y)
                        if (FgoStoryTextPalette.isDialogueInk(
                                color shr 16 and 255, color shr 8 and 255, color and 255
                            ) && !regions.dialogueComplete.contains(x, y)
                        ) bits.set(index)
                        index++
                    }
                    return bits
                }
                val dialogue = mask(regions.dialogue)
                if (dialogue.isEmpty) return null
                return Ink(pixels.width, pixels.height, dialogue, mask(regions.name))
            }
        }
    }
}
