package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF

/** Frozen, full-screen-coordinate drawing commands. No renderer bitmap is retained. */
internal class ChoiceSelectionVisualPlan(
    clearBox: RectF,
    cornerRadius: Float,
    private val drawBackground: (Canvas) -> Unit,
    private val drawText: (Canvas) -> Unit,
    clearPath: Path? = null,
    private val pivotX: Float? = null,
    private val pivotY: Float? = null
) {
    private val clearBox = RectF(clearBox)

    /** The cleared shape: the plate's own outline, or the legacy rounded rectangle. */
    private val outline: Path = clearPath?.let { Path(it) }
        ?: Path().apply {
            addRoundRect(
                this@ChoiceSelectionVisualPlan.clearBox,
                cornerRadius,
                cornerRadius,
                Path.Direction.CW
            )
        }

    /** Defensive copy of the cleared inner plate outline for clipping overlays inside the bevel. */
    fun copyOutline(): Path = Path(outline)

    /** Background-only cover for either row; no text rasterization or annotation planning. */
    fun captureBackground(bounds: Rect): Bitmap = captureLayer(bounds, drawBackground)

    private fun captureLayer(bounds: Rect, draw: (Canvas) -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        bitmap.density = Bitmap.DENSITY_NONE
        try {
            val canvas = Canvas(bitmap)
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            draw(canvas)
            return bitmap
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    /** Allocate only for the selected row, using its existing screenshot-pixel geometry. */
    fun capture(bounds: Rect): ChoiceSelectionLayers {
        val allocated = mutableListOf<Bitmap>()
        fun layer(draw: (Canvas) -> Unit): Bitmap {
            return captureLayer(bounds, draw).also { allocated += it }
        }
        try {
            val background = layer(drawBackground)
            val text = layer(drawText)
            val resolvedPivotX: Float
            val resolvedPivotY: Float
            if (pivotX != null && pivotY != null && pivotX.isFinite() && pivotY.isFinite()) {
                resolvedPivotX = pivotX
                resolvedPivotY = pivotY
            } else {
                // Fallback for tests/callers that do not supply a precomputed text pivot.
                val width = text.width
                val height = text.height
                val pixels = IntArray(width * height)
                text.getPixels(pixels, 0, width, 0, 0, width, height)
                var left = width
                var top = height
                var right = -1
                var bottom = -1
                for (index in pixels.indices) {
                    if (pixels[index] ushr 24 != 0) {
                        val x = index % width
                        val y = index / width
                        if (x < left) left = x
                        if (x > right) right = x
                        if (y < top) top = y
                        if (y > bottom) bottom = y
                    }
                }
                check(right >= left && bottom >= top) { "Selected choice has no visible text" }
                resolvedPivotX = bounds.left + (left + right + 1) / 2f
                resolvedPivotY = bounds.top + (top + bottom + 1) / 2f
            }
            return ChoiceSelectionLayers(background, text, bounds, outline, resolvedPivotX, resolvedPivotY)
        } catch (error: Throwable) {
            allocated.forEach { it.recycle() }
            throw error
        }
    }
}

/** Owned patches used only during the short confirmation echo, before the existing fade. */
internal class ChoiceSelectionLayers(
    private val background: Bitmap,
    private val text: Bitmap,
    bounds: Rect,
    outline: Path,
    private val pivotX: Float,
    private val pivotY: Float
) : AutoCloseable {
    private val destination = RectF(bounds)
    private val ghostClip = Path(outline)
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val foregroundPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var closed = false

    fun draw(canvas: Canvas, scale: Float, alpha: Int, textColorFilter: ColorFilter? = null) {
        if (closed) return
        canvas.drawBitmap(background, null, destination, null)
        canvas.save()
        canvas.clipPath(ghostClip)
        canvas.scale(scale, scale, pivotX, pivotY)
        ghostPaint.alpha = alpha
        ghostPaint.colorFilter = textColorFilter
        canvas.drawBitmap(text, null, destination, ghostPaint)
        ghostPaint.colorFilter = null
        canvas.restore()
        foregroundPaint.colorFilter = textColorFilter
        canvas.drawBitmap(text, null, destination, foregroundPaint)
        foregroundPaint.colorFilter = null
    }

    override fun close() {
        if (closed) return
        closed = true
        background.recycle()
        text.recycle()
    }
}
