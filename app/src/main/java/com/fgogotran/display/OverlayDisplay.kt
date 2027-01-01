package com.fgogotran.display

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.MainThread
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Logical Android display shared by the runner, accessibility windows, screenshots and taps. */
@Singleton
class OverlayDisplay @Inject constructor(@ApplicationContext context: Context) {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val observers = mutableSetOf<() -> Unit>()

    var id: Int = Display.DEFAULT_DISPLAY
        private set

    var ownerPackage: String? = null
        private set

    // A screenshot can outlive an A -> B -> A switch even on a single display.
    @Volatile var generation: Long = 0
        private set

    @MainThread
    fun observe(listener: () -> Unit): () -> Unit {
        observers.add(listener)
        return { observers.remove(listener) }
    }

    @MainThread
    fun select(displayId: Int): Boolean = select(displayId, null)

    private fun select(displayId: Int, owner: String?): Boolean {
        if (displayId < 0 || displayId == id || displays.getDisplay(displayId) == null) return false
        id = displayId
        ownerPackage = owner
        generation++
        observers.toList().forEach { it() }
        return true
    }

    internal enum class Change { IGNORED, UNCHANGED, APP, DISPLAY }

    /** Only a window event can switch the target. A late click must never redirect a capture. */
    @MainThread
    internal fun follow(event: AccessibilityEvent): Change {
        val owner = event.packageName?.toString() ?: return Change.IGNORED
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return Change.IGNORED
        if (!OverlayDisplayPolicy.isAppWindow(owner, event.className)) return Change.IGNORED
        val target = if (Build.VERSION.SDK_INT >= 33) event.displayId else Display.DEFAULT_DISPLAY
        if (target != id) {
            return if (select(target, owner)) Change.DISPLAY else Change.IGNORED
        }
        if (displays.getDisplay(target) == null) return Change.IGNORED
        if (owner == ownerPackage) return Change.UNCHANGED
        ownerPackage = owner
        generation++
        // Keep the existing button and window manager on the same display.
        return Change.APP
    }

    internal fun acceptsInteraction(event: AccessibilityEvent): Boolean {
        if (ownerPackage != null && event.packageName?.toString() != ownerPackage) return false
        return Build.VERSION.SDK_INT < 33 || event.displayId == id
    }

    fun windowContext(context: Context, type: Int): Context {
        // Keep the existing service token and window manager on single-display devices.
        if (id == Display.DEFAULT_DISPLAY && (generation == 0L || displays.displays.size <= 1)) return context
        val display = displays.getDisplay(id) ?: return context
        // Use the caller (in particular AccessibilityService), not the application, for its token.
        return try {
            context.createDisplayContext(display).createWindowContext(type, null)
        } catch (_: WindowManager.InvalidDisplayException) {
            // Display removal is delivered asynchronously. The removal listener will rebind.
            context
        }
    }
}
