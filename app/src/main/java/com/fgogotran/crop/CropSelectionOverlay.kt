package com.fgogotran.crop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.overlay.FgoViewportLayout
import com.fgogotran.util.FgoLogger
import com.fgogotran.util.overlayType
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

@Singleton
class CropSelectionOverlay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val display: OverlayDisplay
) {
    private var stopObservingDisplay: (() -> Unit)? = null
    private var windowManager: WindowManager? = null
    private var selectionView: CropSelectionView? = null
    private val tag = "CropSelection"

    private val layoutParams: WindowManager.LayoutParams
        get() = WindowManager.LayoutParams().apply {
            type = overlayType
            format = PixelFormat.TRANSLUCENT
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    fun show() {
        if (selectionView != null) return
        try {
            val windowContext = display.windowContext(context, overlayType)
            val wm = windowContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.currentWindowMetrics.bounds
            val view = CropSelectionView(windowContext).apply {
                setScreenSize(bounds.width(), bounds.height())
            }
            wm.addView(view, layoutParams)
            windowManager = wm
            selectionView = view
            stopObservingDisplay = display.observe(::hide)
        } catch (e: Exception) {
            FgoLogger.warn(tag, "Failed to show crop selector", e)
            return
        }
        FgoLogger.info(tag, "Crop selector shown")
    }

    fun hide() {
        stopObservingDisplay?.invoke()
        stopObservingDisplay = null
        val wm = windowManager
        selectionView?.let { view ->
            try {
                wm?.removeView(view)
            } catch (e: Exception) {
                FgoLogger.warn(tag, "Failed to remove crop selector", e)
            }
        }
        selectionView = null
        windowManager = null
    }

    fun selectedBounds(): Rect? {
        return selectionView?.selectedBounds()
    }

    fun isShowing(): Boolean = selectionView != null
}

private class CropSelectionView(context: Context) : View(context) {
    private val cropRect = RectF()
    private var activeDrag = DragTarget.NONE
    private var lastX = 0f
    private var lastY = 0f
    private var minWidth = dp(60f)
    private var minHeight = dp(32f)

    // Android UI controls, calibrated to the existing 1080p phone at density 3.
    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = dp(4f / 3f)
        style = Paint.Style.STROKE
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(80, 220, 255)
        strokeWidth = dp(8f / 3f)
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    fun setScreenSize(screenWidth: Int, screenHeight: Int) {
        if (screenWidth <= 0 || screenHeight <= 0) return
        val viewport = FgoViewportLayout.viewportForScreen(screenWidth, screenHeight)
        val viewportWidth = viewport.width().takeIf { it > 0 } ?: screenWidth
        val viewportHeight = viewport.height().takeIf { it > 0 } ?: screenHeight
        minWidth = (viewportWidth * 0.16f).coerceAtLeast(dp(60f)).coerceAtMost(screenWidth.toFloat())
        minHeight = (viewportHeight * 0.10f).coerceAtLeast(dp(32f)).coerceAtMost(screenHeight.toFloat())
        val defaultWidth = viewportWidth * 0.58f
        val defaultHeight = viewportHeight * 0.20f
        val left = viewport.left + (viewportWidth - defaultWidth) / 2f
        val top = viewport.top + viewportHeight * 0.36f
        cropRect.set(left, top, left + defaultWidth, top + defaultHeight)
        clampRect()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        if (cropRect.isEmpty) {
            setScreenSize(width, height)
        } else {
            clampRect()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawMask(canvas)
        canvas.drawRect(cropRect, borderPaint)
        drawHandles(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeDrag = dragTargetFor(event.x, event.y)
                lastX = event.x
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                applyDrag(dx, dy)
                lastX = event.x
                lastY = event.y
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                activeDrag = DragTarget.NONE
                return true
            }
        }
        return true
    }

    fun selectedBounds(): Rect {
        clampRect()
        return Rect(
            cropRect.left.roundToInt(),
            cropRect.top.roundToInt(),
            cropRect.right.roundToInt(),
            cropRect.bottom.roundToInt()
        )
    }

    private fun drawMask(canvas: Canvas) {
        val fullWidth = width.toFloat()
        val fullHeight = height.toFloat()
        canvas.drawRect(0f, 0f, fullWidth, cropRect.top, maskPaint)
        canvas.drawRect(0f, cropRect.bottom, fullWidth, fullHeight, maskPaint)
        canvas.drawRect(0f, cropRect.top, cropRect.left, cropRect.bottom, maskPaint)
        canvas.drawRect(cropRect.right, cropRect.top, fullWidth, cropRect.bottom, maskPaint)
    }

    private fun drawHandles(canvas: Canvas) {
        val handleLength = (minOf(cropRect.width(), cropRect.height()) * 0.22f)
            .coerceIn(dp(28f / 3f), dp(56f / 3f))
            .coerceAtMost(minOf(cropRect.width(), cropRect.height()) / 2f)

        drawCorner(canvas, cropRect.left, cropRect.top, handleLength, 1f, 1f)
        drawCorner(canvas, cropRect.right, cropRect.top, handleLength, -1f, 1f)
        drawCorner(canvas, cropRect.left, cropRect.bottom, handleLength, 1f, -1f)
        drawCorner(canvas, cropRect.right, cropRect.bottom, handleLength, -1f, -1f)
    }

    private fun drawCorner(
        canvas: Canvas,
        x: Float,
        y: Float,
        length: Float,
        horizontalDirection: Float,
        verticalDirection: Float
    ) {
        canvas.drawLine(x, y, x + length * horizontalDirection, y, handlePaint)
        canvas.drawLine(x, y, x, y + length * verticalDirection, handlePaint)
    }

    private fun dragTargetFor(x: Float, y: Float): DragTarget {
        val radius = dp(44f / 3f)
        val nearLeft = abs(x - cropRect.left) <= radius
        val nearRight = abs(x - cropRect.right) <= radius
        val nearTop = abs(y - cropRect.top) <= radius
        val nearBottom = abs(y - cropRect.bottom) <= radius

        return when {
            nearLeft && nearTop -> DragTarget.TOP_LEFT
            nearRight && nearTop -> DragTarget.TOP_RIGHT
            nearLeft && nearBottom -> DragTarget.BOTTOM_LEFT
            nearRight && nearBottom -> DragTarget.BOTTOM_RIGHT
            nearLeft && y in cropRect.top..cropRect.bottom -> DragTarget.LEFT
            nearRight && y in cropRect.top..cropRect.bottom -> DragTarget.RIGHT
            nearTop && x in cropRect.left..cropRect.right -> DragTarget.TOP
            nearBottom && x in cropRect.left..cropRect.right -> DragTarget.BOTTOM
            cropRect.contains(x, y) -> DragTarget.MOVE
            else -> DragTarget.NONE
        }
    }

    private fun applyDrag(dx: Float, dy: Float) {
        when (activeDrag) {
            DragTarget.MOVE -> cropRect.offset(dx, dy)
            DragTarget.LEFT -> cropRect.left += dx
            DragTarget.RIGHT -> cropRect.right += dx
            DragTarget.TOP -> cropRect.top += dy
            DragTarget.BOTTOM -> cropRect.bottom += dy
            DragTarget.TOP_LEFT -> {
                cropRect.left += dx
                cropRect.top += dy
            }
            DragTarget.TOP_RIGHT -> {
                cropRect.right += dx
                cropRect.top += dy
            }
            DragTarget.BOTTOM_LEFT -> {
                cropRect.left += dx
                cropRect.bottom += dy
            }
            DragTarget.BOTTOM_RIGHT -> {
                cropRect.right += dx
                cropRect.bottom += dy
            }
            DragTarget.NONE -> Unit
        }
        normalizeSize()
        clampRect()
    }

    private fun normalizeSize() {
        if (cropRect.width() < minWidth) {
            when (activeDrag) {
                DragTarget.LEFT,
                DragTarget.TOP_LEFT,
                DragTarget.BOTTOM_LEFT -> cropRect.left = cropRect.right - minWidth
                else -> cropRect.right = cropRect.left + minWidth
            }
        }
        if (cropRect.height() < minHeight) {
            when (activeDrag) {
                DragTarget.TOP,
                DragTarget.TOP_LEFT,
                DragTarget.TOP_RIGHT -> cropRect.top = cropRect.bottom - minHeight
                else -> cropRect.bottom = cropRect.top + minHeight
            }
        }
    }

    private fun clampRect() {
        if (width <= 0 || height <= 0) return
        if (cropRect.width() > width) cropRect.right = cropRect.left + width
        if (cropRect.height() > height) cropRect.bottom = cropRect.top + height
        if (cropRect.left < 0f) cropRect.offset(-cropRect.left, 0f)
        if (cropRect.top < 0f) cropRect.offset(0f, -cropRect.top)
        if (cropRect.right > width) cropRect.offset(width - cropRect.right, 0f)
        if (cropRect.bottom > height) cropRect.offset(0f, height - cropRect.bottom)
    }

    private enum class DragTarget {
        NONE,
        MOVE,
        LEFT,
        RIGHT,
        TOP,
        BOTTOM,
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }
}
