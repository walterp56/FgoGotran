package com.fgogotran.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.ocr.OcrEngine
import com.fgogotran.ocr.OcrEngineId
import com.fgogotran.ocr.OcrProvider
import com.fgogotran.ocr.OcrResult
import com.fgogotran.ocr.OcrTextLine
import com.fgogotran.overlay.ClassifiedRegion
import com.fgogotran.runner.FgoRunnerService
import com.fgogotran.runner.RunnerSessionContext
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Supply detector output only. The service measures the actual bitmap and owns both name caches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NamePlateOcrTest {
    private val service = Robolectric.buildService(FgoAccessibilityService::class.java).get()
    private val crop = Rect(10, 12, 534, 94)
    private val bitmap = Bitmap.createBitmap(550, 110, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.rgb(79, 120, 176))
    }
    private val anchor = OcrTextLine("セミラミス", Rect(7, 0, 313, 74), 1f)
    private val tail = Rect(338, 0, 523, 74)

    private fun paint(rect: Rect, color: Int) {
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            bitmap.setPixel(x + crop.left, y + crop.top, color)
        }
    }

    @Test fun splitWordWithWeakShadowSurvivesColdAndCachedReads() {
        paint(Rect(22, 22, 255, 60), Color.WHITE)
        // The middle word passes the ink test but its contrast against blue is only 59.
        paint(Rect(290, 22, 334, 60), Color.rgb(235, 235, 235))
        paint(Rect(372, 22, 484, 60), Color.WHITE)
        checkReads(listOf(
            OcrTextLine("Koyanskaya", Rect(16, 14, 260, 68), 1f),
            OcrTextLine("of", Rect(284, 14, 340, 68), 1f),
            OcrTextLine("Light", Rect(365, 14, 490, 68), 1f)
        ), listOf("Koyanskaya", "of", "Light"))
    }

    @Test fun wideTrailingNameWithWeakShadowSurvivesEvenAtPlateEdge() {
        paint(Rect(15, 18, 290, 64), Color.WHITE)
        paint(Rect(350, 18, 520, 64), Color.rgb(235, 235, 235))
        checkReads(listOf(anchor, OcrTextLine("（仮）", tail, 1f)), listOf(anchor.text, "（仮）"))
    }

    @Test fun brightSceneryAtPlateEdgeIsRemovedDespiteCyanBorder() {
        paint(Rect(0, 0, 524, 5), Color.rgb(140, 215, 230))
        paint(Rect(15, 18, 290, 64), Color.WHITE)
        paint(Rect(350, 18, 520, 64), Color.rgb(144, 171, 200))
        checkReads(listOf(anchor, OcrTextLine("MN", tail, 1f)), listOf(anchor.text))
    }

    private fun checkReads(lines: List<OcrTextLine>, expected: List<String>) {
        var calls = 0
        val provider = object : OcrProvider {
            override suspend fun warmUp() = Unit
            override fun close() = Unit
            override suspend fun recognize(bitmap: Bitmap): OcrResult {
                calls++
                return OcrResult(lines, lines.joinToString("\n") { it.text }, OcrEngineId.PADDLE_OCR)
            }
        }
        service.ocrEngine = OcrEngine(service, DiagnosticEventStore(service))
        OcrEngine::class.java.getDeclaredField("activeProvider").apply { isAccessible = true }
            .set(service.ocrEngine, provider)
        val type = FgoAccessibilityService::class.java
        fun set(name: String, value: Any?) =
            type.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
        val gate = FgoRunnerService.sessionGate
        val stamp = RunnerSessionContext(gate.beginSession())
        val previous = FgoAccessibilityService.instance
        try {
            set("instance", service)
            set("bindingInitialized", true)
            set("runnerContext", stamp)
            runBlocking(stamp) {
                set("runnerScope", this)
                val method = type.declaredMethods.single { it.name == "recognizeNameRegion" }
                    .apply { isAccessible = true }
                suspend fun read(voice: Boolean): ClassifiedRegion =
                    suspendCoroutineUninterceptedOrReturn { continuation ->
                        method.invoke(service, bitmap, crop, voice, continuation)
                    }
                for (voice in listOf(false, true)) {
                    val cold = read(voice)
                    assertEquals(expected, cold.lines.map { it.text })
                    assertSame(cold, read(voice))
                }
                assertEquals(2, calls)
            }
        } finally {
            set("instance", previous)
            gate.endSession(stamp.token)
            bitmap.recycle()
        }
    }
}
