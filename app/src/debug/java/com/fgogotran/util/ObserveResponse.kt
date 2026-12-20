package com.fgogotran.util

import android.os.SystemClock
import android.view.View
import androidx.core.view.doOnPreDraw
import com.fgogotran.story.StoryTapHandoff
import java.lang.ref.WeakReference

internal inline fun observeResponse(block: ResponseObserver.() -> Unit) {
    if (!FgoLogger.loggingEnabled) return
    try {
        DebugResponseTiming.block()
    } catch (_: Exception) {
        // A diagnostic must never turn a successful capture or render into a failure.
        DebugResponseTiming.reset()
    }
}

/** Only the currently forwarded AUTO tap and one outstanding overlay frame are observed. */
internal object DebugResponseTiming : ResponseObserver {
    private class Tap(scene: StoryTapHandoff.RenderedScene) {
        val owner = WeakReference(scene)
        val from = scene.kind.name
        val start = SystemClock.elapsedRealtime()
        var firstCapture: Long? = null
        var diamond: Long? = null
        var polls = 0
        var captureRetries = 0
        var translations = 0
        var ocrStart = 0L
        var ocrMs: Long? = null
        var deferred: Stages? = null
    }

    private class Stages(val recognition: Long, val translation: Long, val layout: Long)

    private class Frame(view: View, val tap: Tap?, val readyAt: Long, val stages: String) {
        val target = WeakReference(view)
        var drawAt: Long? = null
        var awaitingCommit = false
    }

    @Volatile private var active: Tap? = null
    @Volatile private var frame: Frame? = null

    override fun reset() {
        active = null
        frame = null
    }

    override fun tap(scene: StoryTapHandoff.RenderedScene) {
        active = Tap(scene)
    }

    override fun capture(pending: StoryTapHandoff.RenderedScene?, startedAt: Long, retry: Boolean) {
        val tap = active ?: return
        // Only a successful replay owns this handoff. A cancelled or expired scene cannot match.
        if (pending == null || pending !== tap.owner.get()) {
            active = null
            return
        }
        if (tap.firstCapture == null) tap.firstCapture = startedAt
        if (retry) tap.captureRetries++ else tap.polls++
    }

    override fun diamond() {
        val tap = active ?: return
        if (tap.diamond == null) tap.diamond = SystemClock.elapsedRealtime()
    }

    override fun dialogueOcr(start: Boolean) {
        val tap = active ?: return
        val now = SystemClock.elapsedRealtime()
        if (start) tap.ocrStart = now
        else tap.ocrMs = (tap.ocrMs ?: 0L) + (now - tap.ocrStart)
    }

    override fun translating() {
        active?.let { it.translations++ }
    }

    override fun deferred(recognitionMs: Long, translationMs: Long, layoutMs: Long) {
        active?.deferred = Stages(recognitionMs, translationMs, layoutMs)
    }

    override fun ready(
        view: View?, mode: String, kind: String, rechecked: Boolean,
        recognitionMs: Long, translationMs: Long, layoutMs: Long, freshnessMs: Long, renderMs: Long
    ) {
        val readyAt = SystemClock.elapsedRealtime()
        val tap = active?.takeIf { mode == "AUTO_BACKGROUND" && it.firstCapture != null }
        reset()
        if (view == null) return
        if (kind != "DIALOGUE") tap?.diamond = null
        val original = if (rechecked) tap?.deferred else null
        // Same phase boundaries as Pipeline ready. Recognition includes capture and routing.
        val sample = Frame(view, tap, readyAt,
            "mode=$mode from=${tap?.from ?: "NA"} to=$kind rechecked=$rechecked " +
                "recognitionMs=${original?.recognition ?: recognitionMs} dialogueOcrMs=${tap?.ocrMs ?: "NA"} " +
                "translateMs=${original?.translation ?: translationMs} layoutMs=${original?.layout ?: layoutMs} " +
                "freshnessMs=$freshnessMs renderMs=$renderMs")
        frame = sample
        // A new WindowManager view may not be attached yet. Register before the draw traversal
        // submits this frame. No invalidation, screenshot, timer or wait is needed.
        view.doOnPreDraw { target ->
            if (frame === sample && FgoLogger.loggingEnabled && target.isHardwareAccelerated) {
                try {
                    target.viewTreeObserver.registerFrameCommitCallback {
                        observeResponse { committed(sample) }
                    }
                    sample.awaitingCommit = true
                } catch (_: RuntimeException) {
                    // Keep first draw available if the window cannot report a commit.
                }
            }
        }
    }

    override fun hidden(view: View) {
        if (frame?.target?.get() === view) frame = null
    }

    override fun drawn(view: View) {
        val sample = frame ?: return
        if (sample.target.get() !== view || sample.drawAt != null) return
        sample.drawAt = SystemClock.elapsedRealtime()
        if (!sample.awaitingCommit) report(sample, null)
    }

    private fun committed(sample: Frame) {
        if (frame !== sample) return
        // A window commit without the translated content is not a first-frame measurement.
        sample.awaitingCommit = false
        if (sample.drawAt != null) report(sample, SystemClock.elapsedRealtime())
    }

    private fun report(sample: Frame, commitAt: Long?) {
        frame = null
        val drawAt = sample.drawAt ?: return
        val tap = sample.tap
        fun sinceTap(at: Long?) = if (tap != null && at != null) (at - tap.start).toString() else "NA"
        FgoLogger.info("ResponseTime", buildString {
            append(sample.stages)
            append(" tapToCaptureMs=${sinceTap(tap?.firstCapture)}")
            append(" tapToDiamondMs=${sinceTap(tap?.diamond)}")
            append(" polls=${tap?.polls ?: "NA"} captureRetries=${tap?.captureRetries ?: "NA"}")
            append(" sceneRetries=${tap?.let { (it.translations - 1).coerceAtLeast(0) } ?: "NA"}")
            append(" readyToDrawMs=${drawAt - sample.readyAt} tapToDrawMs=${sinceTap(drawAt)}")
            append(" readyToCommitMs=${commitAt?.minus(sample.readyAt) ?: "NA"}")
            append(" tapToCommitMs=${sinceTap(commitAt)}")
        })
    }
}
