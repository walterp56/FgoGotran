package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.roundToInt

/** Hit geometry comes from the source panel; paint geometry comes from the renderer's fixed slot. */
internal data class ChoiceRenderRegion(
    val hitBounds: Rect,
    val paintBounds: Rect,
    val selectionVisual: ChoiceSelectionVisualPlan? = null
)

internal data class ChoiceRenderResult(val bitmap: Bitmap, val choices: List<ChoiceRenderRegion>)

/** Only these owned patches survive the renderer reusing its full-screen bitmap. */
internal class ChoiceExitFrame private constructor(
    val width: Int,
    val height: Int,
    val bounds: List<Rect>,
    private val layers: List<Layer>,
    private val selectedIndex: Int,
    private var selectionPlan: ChoiceSelectionVisualPlan?,
    private val tapEffect: ChoiceTapEffect?
) : AutoCloseable {
    private class Layer(
        val bitmap: Bitmap,
        val destination: RectF,
        var plan: ChoiceSelectionVisualPlan?,
        val outline: Path?
    ) {
        var background: Bitmap? = null
        var backgroundAttempted = false

        fun releaseBackground() {
            background?.recycle()
            background = null
            plan = null
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var closed = false
    private var selectionLayers: ChoiceSelectionLayers? = null
    val hasUnselected: Boolean get() = layers.size > 1
    val hasSelectedEffect: Boolean get() = selectionPlan != null
    val hasTapEffect: Boolean get() = tapEffect != null

    fun draw(canvas: Canvas, elapsedMs: Long, selectedColorFilter: ColorFilter? = null) {
        if (closed) return
        if (elapsedMs >= ChoiceExitController.SELECTION_END_MS) releaseSelection()
        val echoAlpha = ChoiceExitController.selectionAlpha(elapsedMs)
        if (echoAlpha > 0 && selectionPlan != null && selectionLayers == null) {
            try {
                selectionLayers = selectionPlan!!.capture(bounds[selectedIndex])
            } catch (_: Exception) {
                // Optional decoration failure must never cancel the already successful game tap.
                releaseSelection()
            }
        }
        layers.forEachIndexed { index, layer ->
            val selected = index == selectedIndex
            val textAlpha = ChoiceExitController.alpha(selected, elapsedMs)
            val coverAlpha = ChoiceExitController.additionalBackgroundAlpha(selected, elapsedMs)
            // Rounded text alpha can reach zero before the source glyphs have retired.
            if (textAlpha == 0 && coverAlpha == 0) {
                layer.releaseBackground()
                return@forEachIndexed
            }
            if (coverAlpha > 0 && !layer.backgroundAttempted && layer.plan != null) {
                layer.backgroundAttempted = true
                try {
                    layer.background = layer.plan!!.captureBackground(bounds[index])
                } catch (_: Exception) {
                    // Keep the original fade if an optional cover cannot be allocated.
                    layer.plan = null
                }
            }
            if (coverAlpha > 0) layer.background?.let { background ->
                paint.alpha = coverAlpha
                canvas.drawBitmap(background, null, layer.destination, paint)
            }
            paint.alpha = textAlpha
            val filter = if (selected) selectedColorFilter else null
            val echo = selectionLayers.takeIf { selected && echoAlpha > 0 }
            if (echo != null) echo.draw(canvas, ChoiceExitController.selectionScale(elapsedMs), echoAlpha, filter)
            else if (paint.alpha > 0) {
                paint.colorFilter = filter
                canvas.drawBitmap(layer.bitmap, null, layer.destination, paint)
                paint.colorFilter = null
            }
        }
        val vfx = tapEffect
        if (vfx != null && vfx.isActive(elapsedMs)) {
            layers.forEachIndexed { index, layer ->
                if (!vfx.intersects(layer.destination)) return@forEachIndexed
                val plateAlpha = ChoiceExitController.backgroundAlpha(index == selectedIndex, elapsedMs)
                if (plateAlpha <= 0) return@forEachIndexed
                canvas.save()
                if (layer.outline != null) canvas.clipPath(layer.outline)
                else canvas.clipRect(layer.destination)
                vfx.draw(canvas, elapsedMs, plateAlpha / 255f)
                canvas.restore()
            }
        }
    }

    private fun releaseSelection() {
        selectionLayers?.close()
        selectionLayers = null
        selectionPlan = null
    }

    override fun close() {
        if (closed) return
        closed = true
        releaseSelection()
        layers.forEach { it.releaseBackground(); it.bitmap.recycle() }
    }

    companion object {
        fun capture(
            bitmap: Bitmap,
            regions: List<ChoiceRenderRegion>,
            selectedIndex: Int,
            tapPoint: PointF? = null
        ): ChoiceExitFrame {
            require(selectedIndex in regions.indices)
            val layers = ArrayList<Layer>(regions.size)
            val bounds = ArrayList<Rect>(regions.size)
            try {
                for (region in regions) {
                    val box = Rect(region.paintBounds)
                    require(box.intersect(0, 0, bitmap.width, bitmap.height) && !box.isEmpty)
                    val patch = Bitmap.createBitmap(box.width(), box.height(), Bitmap.Config.ARGB_8888)
                    layers += Layer(patch, RectF(box), region.selectionVisual, region.selectionVisual?.copyOutline())
                    bounds += box
                    Canvas(patch).drawBitmap(bitmap, box, Rect(0, 0, patch.width, patch.height), null)
                }
                val tapEffect = tapPoint?.takeIf { it.x.isFinite() && it.y.isFinite() }?.let { point ->
                    val scale = FgoViewportLayout.viewportScaleForScreen(bitmap.width, bitmap.height)
                    val seed = point.x.roundToInt() * 31 + point.y.roundToInt()
                    ChoiceTapEffect(point.x, point.y, scale, seed)
                }
                return ChoiceExitFrame(bitmap.width, bitmap.height, bounds, layers, selectedIndex,
                    regions[selectedIndex].selectionVisual, tapEffect)
            } catch (error: Throwable) {
                layers.forEach { it.bitmap.recycle() }
                throw error
            }
        }
    }
}
