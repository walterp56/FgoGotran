package com.fgogotran.display

import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.fgogotran.display.OverlayDisplay.Change
import com.fgogotran.game.FgoPackages
import com.fgogotran.game.ForegroundTestOverride
import kotlin.test.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class OverlayDisplayTest {
    private val app = RuntimeEnvironment.getApplication()
    private val target = OverlayDisplay(app)

    private fun window(
        owner: String, id: Int = Display.DEFAULT_DISPLAY,
        activity: String = "$owner.MainActivity",
        type: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    ) = AccessibilityEvent(type).apply {
        packageName = owner
        className = activity
        ReflectionHelpers.setField(this, "mSourceDisplayId", id)
    }

    @Test fun singleDisplayPreservesContextAndIgnoresUnknownTargets() {
        assertSame(app, target.windowContext(app, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
        assertFalse(target.select(Display.INVALID_DISPLAY))
        assertFalse(target.select(999999))
        assertEquals(Display.DEFAULT_DISPLAY, target.id)
        assertEquals(0L, target.generation)
    }

    @Test fun onlyWindowChangesRebindAndReturningDoesNotReviveOldFrames() {
        val game = ShadowDisplayManager.addDisplay("w640dp-h360dp-mdpi")
        val changes = mutableListOf<Int>()
        val unsubscribe = target.observe { changes += target.id }
        try {
            target.follow(window(FgoPackages.JP, game, type = AccessibilityEvent.TYPE_VIEW_CLICKED))
            assertEquals(0L, target.generation)
            target.follow(window(FgoPackages.JP, game))
            assertEquals(game, target.id)
            val firstFrame = target.generation
            assertFalse(target.select(game))
            assertEquals(firstFrame, target.generation)
            target.follow(window("com.fgogotran"))
            unsubscribe()
            assertTrue(target.select(game))
            assertNotEquals(firstFrame, target.generation)
            assertEquals(listOf(game, Display.DEFAULT_DISPLAY), changes)
        } finally {
            ShadowDisplayManager.removeDisplay(game)
        }
    }

    @Test fun otherAppsFollowWithEitherPreferenceWithoutBecomingKnownGames() {
        val external = ShadowDisplayManager.addDisplay("w720dp-h480dp-mdpi")
        try {
            val override = ForegroundTestOverride()
            for (enabled in listOf(false, true)) {
                for (owner in listOf("example.unlisted.channel", "com.android.settings", "com.android.chrome")) {
                    target.follow(window(FgoPackages.JP))
                    assertEquals(Change.DISPLAY, target.follow(window(owner, external)))
                    assertEquals(external, target.id)
                    assertEquals(owner, target.ownerPackage)
                    assertFalse(FgoPackages.isSupported(owner))
                    override.observeExternalPackage(owner.takeIf { enabled })
                    assertEquals(enabled, override.isEffective(enabled, isFgoForeground = false))
                    assertFalse(target.acceptsInteraction(window(FgoPackages.JP, external)))
                    assertFalse(target.acceptsInteraction(window(owner)))
                    assertTrue(target.acceptsInteraction(window(owner, external)))
                }
            }
        } finally {
            ShadowDisplayManager.removeDisplay(external)
        }
    }

    @Test fun sameDisplaySwitchInvalidatesOldCapturesWithoutRebuildingButton() {
        var rebinds = 0
        target.observe { rebinds++ }
        assertEquals(Change.APP, target.follow(window(FgoPackages.JP)))
        val first = target.generation
        assertEquals(Change.UNCHANGED, target.follow(window(FgoPackages.JP, activity = "Dialog")))
        assertEquals(first, target.generation)
        for (owner in listOf("com.bilibili.fatego", "com.android.settings", "example.other", FgoPackages.JP)) {
            assertEquals(Change.APP, target.follow(window(owner)))
        }
        assertEquals(first + 4, target.generation)
        assertEquals(0, rebinds)
        assertEquals(FgoPackages.JP, target.ownerPackage)
    }

    @Test fun transientWindowsOwnOverlaysAndInvalidTargetsNeverStealTheButton() {
        val game = ShadowDisplayManager.addDisplay("w640dp-h360dp-mdpi")
        try {
            target.follow(window(FgoPackages.JP, game))
            val before = target.generation
            for (event in listOf(
                window("com.android.systemui"), window("com.samsung.android.app.smartcapture"),
                window("com.fgogotran", activity = "android.widget.FrameLayout"),
                window(""), window("example.app", Display.INVALID_DISPLAY), window("example.app", 999999),
                window("example.app", type = AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
            )) assertEquals(Change.IGNORED, target.follow(event))
            assertEquals(game, target.id)
            assertEquals(before, target.generation)
            assertEquals(FgoPackages.JP, target.ownerPackage)
            assertEquals(Change.DISPLAY, target.follow(window("com.fgogotran")))
        } finally {
            ShadowDisplayManager.removeDisplay(game)
        }
    }

    @Test @Config(sdk = [31]) fun legacyAndroidTracksAppChangesOnDefaultDisplay() {
        fun legacy(owner: String) = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
            packageName = owner
        }
        target.follow(legacy(FgoPackages.JP))
        assertEquals(Change.APP, target.follow(legacy("com.android.settings")))
        assertEquals(Display.DEFAULT_DISPLAY, target.id)
        assertSame(app, target.windowContext(app, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
    }

    @Test fun removedDisplayCannotBeReselectedFromALateEvent() {
        val game = ShadowDisplayManager.addDisplay("w640dp-h360dp-mdpi")
        assertEquals(Change.DISPLAY, target.follow(window(FgoPackages.JP, game)))
        ShadowDisplayManager.removeDisplay(game)
        assertEquals(Change.IGNORED, target.follow(window("example.late", game)))
        assertTrue(target.select(Display.DEFAULT_DISPLAY))
        assertNull(target.ownerPackage)
        assertFalse(target.select(game))
        assertEquals(Display.DEFAULT_DISPLAY, target.id)
    }
}
