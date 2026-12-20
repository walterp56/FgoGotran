package com.fgogotran.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import com.fgogotran.overlay.DialoguePlaybackFrame
import com.fgogotran.overlay.DialoguePlaybackSettings
import com.fgogotran.overlay.DialoguePlaybackView
import com.fgogotran.overlay.DialogueTextSpeed
import com.fgogotran.story.StoryTapHandoff
import java.time.Duration
import kotlin.test.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ResponseTimingTest {
    private val app = RuntimeEnvironment.getApplication()
    private val scene = StoryTapHandoff.RenderedScene(
        "private text", 80, 40, StoryTapHandoff.Kind.DIALOGUE, emptyList(), null
    )
    private fun bitmap() = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
    private fun view() = DialoguePlaybackView(app).apply {
        setImageBitmap(bitmap())
        layout(0, 0, 80, 40)
    }
    private fun waitMs(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
    private fun logs() = ShadowLog.getLogsForTag("FGO/ResponseTime").map { it.msg }
    private fun ready(view: View, kind: String = "DIALOGUE", reused: Boolean = false) {
        observeResponse { ready(view, "AUTO_BACKGROUND", kind, reused, 10, 20, 1, 5, 3) }
        view.viewTreeObserver.dispatchOnPreDraw()
    }

    @BeforeTest fun enable() {
        ShadowLog.clear()
        FgoLogger.setEnabled(true)
    }

    @AfterTest fun disable() = FgoLogger.setEnabled(false)

    @Test fun softwareDrawReportsOnceAndSeparatesPollsFromRetries() {
        val view = view()
        val canvas = Canvas(bitmap())
        observeResponse {
            tap(scene)
            waitMs(326)
            capture(scene, SystemClock.elapsedRealtime(), false)
            waitMs(526)
            capture(scene, SystemClock.elapsedRealtime(), false)
            waitMs(40)
            diamond()
            dialogueOcr(true)
            waitMs(500)
            dialogueOcr(false)
            translating()
            waitMs(700)
        }
        ready(view)
        waitMs(12)
        view.draw(canvas)
        view.draw(canvas)
        val log = logs().single()
        assertContains(log, "tapToCaptureMs=326 tapToDiamondMs=892")
        assertContains(log, "dialogueOcrMs=500")
        assertContains(log, "polls=2 captureRetries=0 sceneRetries=0")
        assertContains(log, "readyToDrawMs=12 tapToDrawMs=2104")
        assertContains(log, "readyToCommitMs=NA tapToCommitMs=NA")
        assertFalse(log.contains(scene.fingerprint))
    }

    @Test fun recheckKeepsOriginalWorkAndDoesNotCountAnotherTranslation() {
        val view = view()
        observeResponse {
            tap(scene)
            capture(scene, SystemClock.elapsedRealtime(), false)
            diamond()
            translating()
            deferred(700, 920, 12)
            waitMs(400)
            capture(scene, SystemClock.elapsedRealtime(), false)
            diamond()
        }
        ready(view, reused = true)
        view.draw(Canvas(bitmap()))
        val log = logs().single()
        assertContains(log, "rechecked=true recognitionMs=700")
        assertContains(log, "translateMs=920 layoutMs=12")
        assertContains(log, "sceneRetries=0")
        assertContains(log, "tapToDiamondMs=0")
    }

    @Test fun hardwareCommitRequiresMatchingDrawAndRejectsLateCallbacks() {
        val view = object : View(app) { override fun isHardwareAccelerated() = true }
        // Manually deliver the platform's registered callbacks, without claiming GPU timing.
        fun callback() = ReflectionHelpers.callInstanceMethod<ArrayList<Runnable>>(
            view.viewTreeObserver, "captureFrameCommitCallbacks"
        ).single()
        ready(view)
        val stale = callback()
        observeResponse { hidden(view) }
        observeResponse {
            tap(scene)
            capture(scene, SystemClock.elapsedRealtime(), false)
            capture(scene, SystemClock.elapsedRealtime(), true)
            translating()
            translating()
        }
        ready(view, "CHOICES")
        val current = callback()
        waitMs(7)
        observeResponse { drawn(view) }
        stale.run()
        assertTrue(logs().isEmpty())
        waitMs(11)
        current.run()
        current.run()
        val log = logs().single()
        assertContains(log, "tapToDiamondMs=NA")
        assertContains(log, "polls=1 captureRetries=1 sceneRetries=1")
        assertContains(log, "readyToDrawMs=7")
        assertContains(log, "readyToCommitMs=18 tapToCommitMs=18")
    }

    @Test fun playbackDrawsOnceAndExpiredTapIsNotAttributed() {
        val view = view()
        val layer = DialoguePlaybackFrame.Layer(bitmap(), 0, 0)
        val row = DialoguePlaybackFrame.Row("AB", 0f, intArrayOf(1, 2), floatArrayOf(4f, 8f), layer, emptyList())
        val bounds = Rect(0, 0, 80, 40)
        val panel = DialoguePlaybackFrame.Panel(bounds, bounds, DialoguePlaybackFrame.Layer(bitmap(), 0, 0), listOf(row))
        view.startPlayback(DialoguePlaybackFrame(bitmap(), listOf(panel), emptyList(),
            DialoguePlaybackSettings(DialogueTextSpeed.NORMAL)))
        observeResponse {
            tap(scene)
            capture(null, SystemClock.elapsedRealtime(), false)
        }
        ready(view)
        view.draw(Canvas(bitmap()))
        view.draw(Canvas(bitmap()))
        assertContains(logs().single(), "tapToDrawMs=NA")
        view.clearPlayback()
    }

    @Test fun disabledHiddenAndFailedProbesLeaveNoSamples() {
        val view = view()
        ready(view)
        observeResponse { hidden(view) }
        view.draw(Canvas(bitmap()))
        ready(view)
        FgoLogger.setEnabled(false)
        var called = false
        observeResponse { called = true }
        assertFalse(called)
        FgoLogger.setEnabled(true)
        view.draw(Canvas(bitmap()))
        ready(view)
        observeResponse { error("diagnostic failure") }
        view.draw(Canvas(bitmap()))
        assertTrue(logs().isEmpty())
    }
}
