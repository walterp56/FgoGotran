package com.fgogotran.crop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.util.FgoLogger
import com.fgogotran.util.setFloatingHandleGestureExclusion
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CropResultOverlay @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val display: OverlayDisplay
) {
    private var stopObservingDisplay: (() -> Unit)? = null
    private var overlayContext: Context = appContext
    private var windowManager: WindowManager? = null
    private var rootView: FrameLayout? = null
    private var imageView: ImageView? = null
    private var latestBitmap: Bitmap? = null
    private var onTap: ((Float, Float) -> Unit)? = null
    private var onTouch: ((MotionEvent) -> Boolean)? = null
    private var floatingHandleBounds: Rect? = null
    private val tag = "CropResultOverlay"

    fun isShowing(): Boolean = rootView != null

    fun setFloatingHandleBounds(screenBounds: Rect?) {
        floatingHandleBounds = screenBounds?.let { Rect(it) }
        rootView?.setFloatingHandleGestureExclusion(floatingHandleBounds)
    }

    fun init(
        serviceContext: Context,
        onTap: (Float, Float) -> Unit,
        onTouch: ((MotionEvent) -> Boolean)? = null
    ) {
        stopObservingDisplay?.invoke()
        bindDisplay(serviceContext)
        stopObservingDisplay = display.observe { bindDisplay(serviceContext) }
        this.onTap = onTap
        this.onTouch = onTouch
        FgoLogger.info(tag, "Crop result overlay initialized")
    }

    private fun bindDisplay(serviceContext: Context) {
        // Crop coordinates and touch handling belong to the display that produced the frame.
        hide()
        windowManager = null
        overlayContext = display.windowContext(serviceContext, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        windowManager = overlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    fun show(bounds: Rect, bitmap: Bitmap): Boolean {
        val wm = windowManager ?: run {
            bitmap.recycle()
            return false
        }
        val root = rootView
        val image = imageView
        if (root != null && image != null) {
            replaceBitmap(image, bitmap)
            image.layoutParams = imageLayoutParams(bounds)
            image.requestLayout()
            return true
        }

        val newRoot = FrameLayout(overlayContext).apply {
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                setFloatingHandleGestureExclusion(floatingHandleBounds)
            }
            setOnTouchListener { target, event ->
                if (target !== rootView) return@setOnTouchListener true
                if (onTouch?.invoke(event) == true) {
                    return@setOnTouchListener true
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    onTap?.invoke(event.rawX, event.rawY)
                }
                true
            }
        }
        val newImage = ImageView(overlayContext).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
        }
        newRoot.addView(newImage, imageLayoutParams(bounds))
        latestBitmap = bitmap
        try {
            wm.addView(newRoot, layoutParams())
        } catch (e: Exception) {
            newImage.setImageBitmap(null)
            latestBitmap = null
            bitmap.recycle()
            FgoLogger.warn(tag, "Failed to show crop result overlay", e)
            return false
        }
        rootView = newRoot
        newRoot.setFloatingHandleGestureExclusion(floatingHandleBounds)
        imageView = newImage
        FgoLogger.info(tag, "Crop result shown at ${bounds.flattenToString()}")
        return true
    }

    fun hide() {
        val wm = windowManager
        rootView?.let { view ->
            try {
                view.setFloatingHandleGestureExclusion(null)
                imageView?.setImageBitmap(null)
                wm?.removeView(view)
            } catch (e: Exception) {
                FgoLogger.warn(tag, "Failed to remove crop result overlay", e)
            }
        }
        rootView = null
        imageView = null
        latestBitmap?.recycle()
        latestBitmap = null
    }

    fun destroy() {
        stopObservingDisplay?.invoke()
        stopObservingDisplay = null
        hide()
        windowManager = null
        overlayContext = appContext
        onTap = null
        onTouch = null
        floatingHandleBounds = null
    }

    private fun replaceBitmap(view: ImageView, bitmap: Bitmap) {
        val oldBitmap = latestBitmap
        latestBitmap = bitmap
        view.setImageBitmap(bitmap)
        oldBitmap?.recycle()
    }

    private fun layoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            format = PixelFormat.TRANSLUCENT
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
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
    }

    private fun imageLayoutParams(bounds: Rect): FrameLayout.LayoutParams {
        return FrameLayout.LayoutParams(
            bounds.width().coerceAtLeast(1),
            bounds.height().coerceAtLeast(1)
        ).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        }
    }
}
