package com.fgogotran.util

import android.view.View
import com.fgogotran.story.StoryTapHandoff

/** Main-thread observations only. No result from a probe can drive the story pipeline. */
internal interface ResponseObserver {
    fun reset()
    fun tap(scene: StoryTapHandoff.RenderedScene)
    fun capture(pending: StoryTapHandoff.RenderedScene?, startedAt: Long, retry: Boolean)
    fun diamond()
    fun dialogueOcr(start: Boolean)
    fun translating()
    fun deferred(recognitionMs: Long, translationMs: Long, layoutMs: Long)
    fun ready(
        view: View?, mode: String, kind: String, rechecked: Boolean,
        recognitionMs: Long, translationMs: Long, layoutMs: Long, freshnessMs: Long, renderMs: Long
    )
    fun drawn(view: View)
    fun hidden(view: View)
}
