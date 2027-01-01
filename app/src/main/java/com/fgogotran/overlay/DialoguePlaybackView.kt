package com.fgogotran.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ImageView
import com.fgogotran.util.observeResponse

/** Keeps the existing ImageView/window and full-frame coordinates, animating dialogue patches only. */
@SuppressLint("AppCompatCustomView") // Programmatic WindowManager overlay on minSdk 30; never XML-inflated or AppCompat-themed.
internal class DialoguePlaybackView(context: Context) : ImageView(context) {
    private val controller = DialoguePlaybackController()
    private val tapGate = DialoguePlaybackTapGate()
    private var playback: DialoguePlaybackFrame? = null
    private var frameCallback: Choreographer.FrameCallback? = null
    private var paused = true
    private var visibleEnd = 0
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var choiceExit: ChoiceExitFrame? = null
    private var choiceExitStartedAt = 0L
    private var choiceExitCompletion: ((Boolean) -> Unit)? = null
    private var choiceFrameCallback: Choreographer.FrameCallback? = null
    private var choiceWake: Runnable? = null
    private var retiredChoiceBounds: List<Rect> = emptyList()
    private var choiceSourceWidth = 0
    private var choiceSourceHeight = 0
    private var baseHiddenForChoiceExit = false
    private val choiceClip = RectF()
    private var pressedChoiceBounds: Rect? = null
    private var pressedChoiceSourceWidth = 0
    private var pressedChoiceSourceHeight = 0
    private var pressTintStart = 0f
    private var pressTintTarget = 0f
    private var pressTintStartedAt = 0L
    private var pressTintDurationMs = 0L
    private var pressFrameCallback: Choreographer.FrameCallback? = null
    private var exitTintStart = 0f
    private var exitTintStartedAt = 0L
    private var exitTintDurationMs = 0L
    private val pressedTintPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var cachedTintColor = Color.WHITE
    private var cachedTintFilter: LightingColorFilter? = null
    private var dialogueExitTail = false

    fun setChoicePressed(bounds: Rect, sourceWidth: Int, sourceHeight: Int) {
        if (choiceExit != null) return
        val now = SystemClock.elapsedRealtime()
        val sameBounds = pressedChoiceBounds == bounds &&
            pressedChoiceSourceWidth == sourceWidth &&
            pressedChoiceSourceHeight == sourceHeight
        val current = if (sameBounds) currentPressTint(now) else 0f
        if (sameBounds && pressTintTarget == 1f && current >= 1f) return
        pressedChoiceBounds = Rect(bounds)
        pressedChoiceSourceWidth = sourceWidth
        pressedChoiceSourceHeight = sourceHeight
        pressTintStart = current
        pressTintTarget = 1f
        pressTintStartedAt = now
        pressTintDurationMs = ChoicePressTint.PRESS_IN_MS
        schedulePressTint()
        invalidate()
    }

    fun releaseChoicePressed() {
        if (pressedChoiceBounds == null) return
        val now = SystemClock.elapsedRealtime()
        val current = currentPressTint(now)
        if (current <= ChoicePressTint.MIN_VISIBLE_STRENGTH) {
            clearChoicePressTint()
            return
        }
        if (pressTintTarget == 0f) return
        pressTintStart = current
        pressTintTarget = 0f
        pressTintStartedAt = now
        pressTintDurationMs = ChoicePressTint.RELEASE_OUT_MS
        schedulePressTint()
        invalidate()
    }

    fun clearChoicePressTint() {
        unschedulePressTint()
        val hadTint = pressedChoiceBounds != null || exitTintStart > 0f
        pressedChoiceBounds = null
        pressTintStart = 0f
        pressTintTarget = 0f
        pressTintDurationMs = 0L
        exitTintStart = 0f
        exitTintDurationMs = 0L
        if (hadTint) invalidate()
    }

    private fun currentPressTint(nowMs: Long): Float {
        if (pressedChoiceBounds == null) return 0f
        return ChoicePressTint.strength(
            pressTintStart,
            pressTintTarget,
            nowMs - pressTintStartedAt,
            pressTintDurationMs
        )
    }

    private fun currentExitTint(nowMs: Long): Float {
        if (exitTintStart <= ChoicePressTint.MIN_VISIBLE_STRENGTH || exitTintDurationMs <= 0L) return 0f
        return ChoicePressTint.strength(
            exitTintStart,
            0f,
            nowMs - exitTintStartedAt,
            exitTintDurationMs
        )
    }

    private fun tintFilterFor(strength: Float): LightingColorFilter? {
        if (strength <= ChoicePressTint.MIN_VISIBLE_STRENGTH) return null
        val mul = ChoicePressTint.multiplyColor(strength)
        if (mul == Color.WHITE) return null
        if (mul != cachedTintColor) {
            cachedTintColor = mul
            cachedTintFilter = LightingColorFilter(mul, 0)
        }
        return cachedTintFilter
    }

    private fun schedulePressTint() {
        if (pressFrameCallback != null) return
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (pressFrameCallback !== this) return
                pressFrameCallback = null
                val now = SystemClock.elapsedRealtime()
                val current = currentPressTint(now)
                if (pressTintTarget == 0f && current <= ChoicePressTint.MIN_VISIBLE_STRENGTH) {
                    pressedChoiceBounds = null
                    pressTintStart = 0f
                    pressTintDurationMs = 0L
                    invalidate()
                    return
                }
                invalidate()
                if (kotlin.math.abs(current - pressTintTarget) > ChoicePressTint.MIN_VISIBLE_STRENGTH) {
                    schedulePressTint()
                }
            }
        }
        pressFrameCallback = callback
        Choreographer.getInstance().postFrameCallback(callback)
    }

    private fun unschedulePressTint() {
        pressFrameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        pressFrameCallback = null
    }

    /** Dialogue and speaker name keep their existing pixels until their shared exit deadline. */
    fun showDialogueExitTail() {
        dialogueExitTail = true
    }

    fun hasDialogueExitTail(): Boolean = dialogueExitTail

    fun clearDialogueExitTail() {
        dialogueExitTail = false
    }

    fun startChoiceExit(frame: ChoiceExitFrame, startedAtMs: Long, onComplete: (Boolean) -> Unit) {
        val now = SystemClock.elapsedRealtime()
        val handoffTint = currentPressTint(now)
        val handoffRemaining = if (handoffTint > ChoicePressTint.MIN_VISIBLE_STRENGTH) {
            if (pressTintTarget == 0f) {
                (pressTintDurationMs - (now - pressTintStartedAt)).coerceIn(0L, ChoicePressTint.RELEASE_OUT_MS)
            } else {
                ChoicePressTint.RELEASE_OUT_MS
            }
        } else {
            0L
        }
        resetChoiceExit()
        if (handoffTint > ChoicePressTint.MIN_VISIBLE_STRENGTH && handoffRemaining > 0L) {
            exitTintStart = handoffTint
            exitTintStartedAt = now
            exitTintDurationMs = handoffRemaining
        }
        choiceExit = frame
        retiredChoiceBounds = frame.bounds.map(::Rect)
        choiceSourceWidth = frame.width
        choiceSourceHeight = frame.height
        choiceExitStartedAt = startedAtMs
        choiceExitCompletion = onComplete
        advanceChoiceExit()
    }

    fun hasChoiceExit(): Boolean = choiceExit != null
    fun hasRetiredChoices(): Boolean = retiredChoiceBounds.isNotEmpty()
    fun isBaseHiddenForChoiceExit(): Boolean = baseHiddenForChoiceExit

    /** Keeps only choice patches visible while other render kinds follow their original hide timing. */
    fun hideBaseDuringChoiceExit() {
        if (choiceExit == null) return
        baseHiddenForChoiceExit = true
        invalidate()
    }

    fun restoreBaseContent() {
        baseHiddenForChoiceExit = false
        invalidate()
    }

    fun cancelChoiceExit() = finishChoiceExit(false)

    /** New render only. Capture restoration deliberately retains the retired-choice mask. */
    fun resetChoiceExit() {
        finishChoiceExit(false)
        retiredChoiceBounds = emptyList()
        baseHiddenForChoiceExit = false
        clearChoicePressTint()
        invalidate()
    }

    private fun finishChoiceExit(completed: Boolean) {
        choiceWake?.let(::removeCallbacks)
        choiceWake = null
        choiceFrameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        choiceFrameCallback = null
        val frame = choiceExit
        choiceExit = null
        exitTintStart = 0f
        exitTintDurationMs = 0L
        val callback = choiceExitCompletion
        choiceExitCompletion = null
        frame?.close()
        callback?.invoke(completed)
        invalidate()
    }

    private fun advanceChoiceExit() {
        val frame = choiceExit ?: return
        val now = SystemClock.elapsedRealtime()
        val elapsed = (now - choiceExitStartedAt).coerceAtLeast(0L)
        val wait = ChoiceExitController.nextUpdateDelayMs(
            elapsed,
            frame.hasUnselected,
            frame.hasSelectedEffect,
            frame.hasTapEffect
        )
        if (wait == null) {
            finishChoiceExit(true)
            return
        }
        invalidate()
        val easingReleaseTint = currentExitTint(now) > ChoicePressTint.MIN_VISIBLE_STRENGTH
        if (wait > 0L && !easingReleaseTint) {
            val wake = object : Runnable {
                override fun run() {
                    if (choiceWake !== this) return
                    choiceWake = null
                    advanceChoiceExit()
                }
            }
            choiceWake = wake
            postDelayed(wake, wait)
        } else {
            val callback = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (choiceFrameCallback !== this) return
                    choiceFrameCallback = null
                    advanceChoiceExit()
                }
            }
            choiceFrameCallback = callback
            Choreographer.getInstance().postFrameCallback(callback)
        }
    }

    fun startPlayback(frame: DialoguePlaybackFrame) {
        clearPlayback()
        playback = frame
        setImageBitmap(frame.bitmap)
        controller.start(frame.timeline, now())
        paused = false
        visibleEnd = controller.visibleEnd(now())
        schedule()
        invalidate()
    }

    fun pausePlayback() {
        controller.pause(now())
        paused = true
        unschedule()
        tapGate.cancel()
    }

    fun resumePlayback() {
        if (playback == null) return
        controller.resume(now())
        paused = false
        schedule()
        invalidate()
    }

    fun clearPlayback() {
        unschedule()
        tapGate.cancel()
        controller.cancel()
        paused = true
        // The ImageView may still reference the owned final bitmap.
        if (playback != null) setImageBitmap(null)
        playback?.close()
        playback = null
    }

    fun handlePlaybackTouch(event: MotionEvent): Boolean {
        val frame = playback ?: return false
        if (paused) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> tapGate.down(controller.generation, event.rawX, event.rawY, touchSlop,
                controller.isRevealing(now()) && frame.acceptsTap(event.rawX, event.rawY))
            MotionEvent.ACTION_MOVE -> tapGate.move(event.rawX, event.rawY)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tapGate.cancel()
            MotionEvent.ACTION_UP -> if (tapGate.up(controller.generation, event.rawX, event.rawY)) {
                controller.complete()
                visibleEnd = frame.timeline.text.length
                unschedule()
                invalidate()
                return true
            }
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.elapsedRealtime()
        if (!baseHiddenForChoiceExit) {
            val pressedBitmap = (drawable as? BitmapDrawable)?.bitmap?.takeUnless { it.isRecycled }
            val pressFilter = if (choiceExit == null) tintFilterFor(currentPressTint(now)) else null
            val activePressed = pressedChoiceBounds?.takeIf {
                pressFilter != null && pressedBitmap != null &&
                    pressedChoiceSourceWidth > 0 && pressedChoiceSourceHeight > 0
            }
            canvas.save()
            for (bounds in retiredChoiceBounds) {
                mapChoiceBoundsToView(bounds, choiceSourceWidth, choiceSourceHeight, choiceClip)
                canvas.clipOutRect(choiceClip)
            }
            if (activePressed != null) {
                mapChoiceBoundsToView(activePressed, pressedChoiceSourceWidth, pressedChoiceSourceHeight, choiceClip)
                canvas.clipOutRect(choiceClip)
            }
            super.onDraw(canvas)
            drawPlaybackOverlay(canvas)
            canvas.restore()
            if (activePressed != null && pressedBitmap != null && pressFilter != null) {
                mapChoiceBoundsToView(activePressed, pressedChoiceSourceWidth, pressedChoiceSourceHeight, choiceClip)
                pressedTintPaint.colorFilter = pressFilter
                canvas.drawBitmap(pressedBitmap, activePressed, choiceClip, pressedTintPaint)
            }
            observeResponse {
                if (drawable != null && alpha > 0f && (playback == null || visibleEnd > 0)) {
                    drawn(this@DialoguePlaybackView)
                }
            }
        }
        choiceExit?.let { frame ->
            canvas.save()
            canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
            canvas.concat(imageMatrix)
            drawable?.let { image ->
                canvas.translate(image.bounds.left.toFloat(), image.bounds.top.toFloat())
                canvas.scale(image.bounds.width().toFloat() / frame.width,
                    image.bounds.height().toFloat() / frame.height)
            }
            frame.draw(canvas, (now - choiceExitStartedAt).coerceAtLeast(0L), tintFilterFor(currentExitTint(now)))
            canvas.restore()
        }
    }

    private fun mapChoiceBoundsToView(bounds: Rect, sourceWidth: Int, sourceHeight: Int, out: RectF) {
        out.set(bounds)
        drawable?.let { image ->
            // FIT_XY stretches the drawable bounds directly and reports an identity matrix.
            // Other scale types use intrinsic bounds plus imageMatrix. Both use this mapping.
            out.left *= image.bounds.width().toFloat() / sourceWidth
            out.right *= image.bounds.width().toFloat() / sourceWidth
            out.top *= image.bounds.height().toFloat() / sourceHeight
            out.bottom *= image.bounds.height().toFloat() / sourceHeight
            out.offset(image.bounds.left.toFloat(), image.bounds.top.toFloat())
        }
        imageMatrix.mapRect(out)
        out.offset(paddingLeft.toFloat(), paddingTop.toFloat())
    }

    private fun drawPlaybackOverlay(canvas: Canvas) {
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        canvas.concat(imageMatrix)
        playback?.let { frame ->
            drawable?.let { image ->
                // ImageView's matrix uses drawable (density-scaled) coordinates, while our plan
                // deliberately uses screenshot pixels. This also keeps the settings crop aligned.
                canvas.scale(image.intrinsicWidth.toFloat() / frame.bitmap.width,
                    image.intrinsicHeight.toFloat() / frame.bitmap.height)
            }
            frame.drawReveal(canvas, visibleEnd)
        }
        canvas.restore()
    }

    private fun schedule() {
        if (paused || frameCallback != null || !controller.isRevealing(now())) return
        val generation = controller.generation
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (frameCallback !== this || paused || generation != controller.generation) return
                val time = now()
                visibleEnd = controller.visibleEnd(time)
                invalidate()
                if (controller.isRevealing(time)) Choreographer.getInstance().postFrameCallback(this)
                else frameCallback = null
            }
        }
        frameCallback = callback
        Choreographer.getInstance().postFrameCallback(callback)
    }

    private fun unschedule() {
        frameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        frameCallback = null
    }

    override fun onDetachedFromWindow() {
        clearChoicePressTint()
        cancelChoiceExit()
        pausePlayback()
        super.onDetachedFromWindow()
    }

    private fun now() = SystemClock.elapsedRealtimeNanos()
}
