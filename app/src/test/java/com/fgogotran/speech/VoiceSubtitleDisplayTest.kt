package com.fgogotran.speech

import android.os.Looper
import android.view.Display
import android.widget.TextView
import com.fgogotran.data.SettingsRepository
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.terminology.LocalGlossaryDao
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowSettings

/** Exercise the native voice window and queued UI work without starting audio or a provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class VoiceSubtitleDisplayTest {
    @Test fun `voice skips stale callbacks and draws the next status on the selected display`() {
        val app = RuntimeEnvironment.getApplication()
        val dao = Proxy.newProxyInstance(LocalGlossaryDao::class.java.classLoader,
            arrayOf(LocalGlossaryDao::class.java)) { _, method, _ -> error(method.name) } as LocalGlossaryDao
        val display = OverlayDisplay(app)
        val overlay = VoiceSubtitleOverlay(app, SettingsRepository(app, dao), display)
        val field = VoiceSubtitleOverlay::class.java.getDeclaredField("textView").apply { isAccessible = true }
        fun caption() = field.get(overlay) as TextView?
        val main = shadowOf(Looper.getMainLooper())
        val game = ShadowDisplayManager.addDisplay("w1280dp-h720dp-land-mdpi")
        ShadowSettings.setCanDrawOverlays(true)
        try {
            overlay.activate { true }
            overlay.showStatus("stale")
            assertTrue(display.select(game))
            assertTrue(display.select(Display.DEFAULT_DISPLAY))
            main.idle()
            assertNull(caption())

            overlay.showStatus("ready")
            main.idle()
            assertEquals(Display.DEFAULT_DISPLAY, assertNotNull(caption()).context.display?.displayId)
            assertTrue(display.select(game))
            assertNull(caption())
            overlay.showStatus("playing")
            main.idle()
            val current = assertNotNull(caption())
            assertEquals(game, current.context.display?.displayId)
            assertEquals("playing", current.text.toString())
        } finally {
            overlay.destroy()
            main.idle()
            ShadowSettings.setCanDrawOverlays(false)
            ShadowDisplayManager.removeDisplay(game)
        }
    }
}
