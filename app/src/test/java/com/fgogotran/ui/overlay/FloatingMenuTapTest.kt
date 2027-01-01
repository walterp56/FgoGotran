package com.fgogotran.ui.overlay

import android.content.Context
import android.view.Display
import android.view.WindowManager
import com.fgogotran.crop.CropSelectionOverlay
import com.fgogotran.data.SettingsRepository
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.overlay.TranslationOverlay
import com.fgogotran.runner.FgoRunnerOverlay
import com.fgogotran.speech.VoiceSubtitleOverlay
import com.fgogotran.subtitle.ScreenOcrWorkflow
import com.fgogotran.subtitle.ScreenOcrWorkflowState
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.translation.TranslationMode
import com.fgogotran.translation.TranslationTrigger
import java.lang.reflect.Proxy
import kotlinx.coroutines.Job
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Exercise the shared tap handler and actual menu window lifecycle without starting a service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class FloatingMenuTapTest {
    private fun createOverlay(display: OverlayDisplay, state: ScreenOcrWorkflowState): FgoRunnerOverlay {
        val app = RuntimeEnvironment.getApplication()
        val diagnostics = DiagnosticEventStore(app)
        val dao = Proxy.newProxyInstance(LocalGlossaryDao::class.java.classLoader,
            arrayOf(LocalGlossaryDao::class.java)) { _, method, _ -> error(method.name) } as LocalGlossaryDao
        val settings = SettingsRepository(app, dao)
        return FgoRunnerOverlay(app, CropSelectionOverlay(app, display), settings,
            state, diagnostics, TranslationOverlay(app, diagnostics, display),
            VoiceSubtitleOverlay(app, settings, display), display)
    }

    @Test fun `window context follows game display and stops observing on destroy`() {
        val display = OverlayDisplay(RuntimeEnvironment.getApplication())
        val overlay = createOverlay(display, ScreenOcrWorkflowState())
        val context = FgoRunnerOverlay::class.java.getDeclaredField("context").apply { isAccessible = true }
        val manager = FgoRunnerOverlay::class.java.getDeclaredField("windowManager").apply { isAccessible = true }
        val gameDisplay = ShadowDisplayManager.addDisplay("w1280dp-h720dp-land-mdpi")
        try {
            overlay.init({}, {})
            assertTrue(display.select(gameDisplay))
            assertEquals(gameDisplay, (context.get(overlay) as Context).display?.displayId)
            assertTrue(display.select(Display.DEFAULT_DISPLAY))
            assertEquals(Display.DEFAULT_DISPLAY, (context.get(overlay) as Context).display?.displayId)
            assertFalse(overlay.isShowing())
            overlay.destroy()
            assertTrue(display.select(gameDisplay))
            assertNull(manager.get(overlay))
        } finally {
            overlay.destroy()
            ShadowDisplayManager.removeDisplay(gameDisplay)
        }
    }

    @Test fun `only passive modes open the menu and no tap changes the story preference`() {
        val state = ScreenOcrWorkflowState()
        val overlay = createOverlay(OverlayDisplay(RuntimeEnvironment.getApplication()), state)
        var windows = 0
        val wm = Proxy.newProxyInstance(WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java)) { _, method, _ ->
            when (method.name) {
                "addView" -> windows++
                "removeView" -> windows--
                else -> error(method.name)
            }
            null
        }
        val type = FgoRunnerOverlay::class.java
        type.getDeclaredField("windowManager").apply { isAccessible = true }.set(overlay, wm)
        val tap = type.getDeclaredMethod("onButtonClick").apply { isAccessible = true }
        val dismiss = type.getDeclaredMethod("dismissMenu").apply { isAccessible = true }
        val original = TranslationTrigger.translationMode()
        try {
            for (story in TranslationMode.entries) for (workflow in ScreenOcrWorkflow.entries) {
                TranslationTrigger.setTranslationMode(story)
                state.select(workflow)
                tap.invoke(overlay)
                val passive = workflow != ScreenOcrWorkflow.STORY || story == TranslationMode.AUTO
                assertEquals(if (passive) 1 else 0, windows, "$story / $workflow")
                assertEquals(passive, TranslationTrigger.isUiBlockingOcr())
                assertEquals(story, TranslationTrigger.translationMode())
                assertEquals(workflow, state.selected.value)
                dismiss.invoke(overlay)
                assertEquals(0, windows)
                assertFalse(TranslationTrigger.isUiBlockingOcr())
            }
            val loading = Job()
            try {
                overlay.showCropTranslationLoading(loading)
                tap.invoke(overlay)
                assertEquals(0, windows)
            } finally {
                loading.cancel()
            }
        } finally {
            overlay.destroy()
            TranslationTrigger.setTranslationMode(original)
        }
    }
}
