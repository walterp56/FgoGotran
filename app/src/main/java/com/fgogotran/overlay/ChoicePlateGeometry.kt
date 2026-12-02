package com.fgogotran.overlay

import android.graphics.Path
import android.graphics.RectF

/** Reference-space bounds for FGO's choice plate within the wider recognition and tap slot. */
object ChoicePlateGeometry {
    private const val REFERENCE_WIDTH = 1438f
    private const val VERTICAL_INSET = 8f
    private const val INNER_SIDE_INSET = 2f
    private const val INNER_TOP_INSET = 1f
    private const val INNER_BOTTOM_INSET = 2f
    private const val CORNER_WIDTH = 36f
    private const val CORNER_HEIGHT = 32f
    private const val FIELD_OFFSET_X = 3f
    private const val FIELD_OFFSET_Y = -0.5f

    /** Nominal plate bounds used to limit choice OCR and align the field texture. */
    fun fill(slot: RectF, screenWidth: Int, screenHeight: Int): RectF {
        val scale = scale(screenWidth, screenHeight)
        val halfWidth = REFERENCE_WIDTH * scale / 2f
        // The plate is centred on the game viewport, which is always horizontally centred on
        // the screen, so the slot's own centre (5 px left of it) is not the reference.
        val centerX = screenWidth.coerceAtLeast(0) / 2f
        return RectF(
            centerX - halfWidth,
            slot.top + VERTICAL_INSET * scale,
            centerX + halfWidth,
            slot.bottom - VERTICAL_INSET * scale
        )
    }

    /** Leave the native blue bevel visible on all four sides. */
    fun overlayFill(slot: RectF, screenWidth: Int, screenHeight: Int): RectF {
        val scale = scale(screenWidth, screenHeight)
        return fill(slot, screenWidth, screenHeight).apply {
            inset(INNER_SIDE_INSET * scale, 0f)
            top += INNER_TOP_INSET * scale
            bottom -= INNER_BOTTOM_INSET * scale
        }
    }

    /** Align the lattice independently from the clip applied to the inner fill. */
    fun fieldDestination(slot: RectF, screenWidth: Int, screenHeight: Int): RectF {
        val scale = scale(screenWidth, screenHeight)
        return fill(slot, screenWidth, screenHeight).apply {
            offset(FIELD_OFFSET_X * scale, FIELD_OFFSET_Y * scale)
        }
    }

    /** The inner plate polygon, including the wider horizontal corner cuts. */
    fun outlinePoints(slot: RectF, screenWidth: Int, screenHeight: Int): FloatArray {
        val fill = overlayFill(slot, screenWidth, screenHeight)
        val scale = scale(screenWidth, screenHeight)
        val cornerWidth = CORNER_WIDTH * scale
        val cornerHeight = CORNER_HEIGHT * scale
        return floatArrayOf(
            fill.left + cornerWidth, fill.top,
            fill.right, fill.top,
            fill.right, fill.bottom - cornerHeight,
            fill.right - cornerWidth, fill.bottom,
            fill.left, fill.bottom,
            fill.left, fill.top + cornerHeight
        )
    }

    /** [outlinePoints] as a closed path the renderer can fill and clip with. */
    fun fillPath(slot: RectF, screenWidth: Int, screenHeight: Int): Path {
        val points = outlinePoints(slot, screenWidth, screenHeight)
        return Path().apply {
            moveTo(points[0], points[1])
            var index = 2
            while (index < points.size) {
                lineTo(points[index], points[index + 1])
                index += 2
            }
            close()
        }
    }

    private fun scale(screenWidth: Int, screenHeight: Int): Float =
        FgoViewportLayout.viewportScaleForScreen(screenWidth, screenHeight)
}
