package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.fgogotran.util.framePixels
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Real-screenshot regression suite covering every native FGO screenshot in `real_fgo_screens/`
 * (167 cases: 42 choices across 1–6 slots, 47 dialogues, 78 negatives) plus multi-resolution
 * rescaling and floating-button occlusion checks. Skips cleanly if the local fixture corpus is absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealFgoStoryUiDetectionTest {
    private val detector = BackgroundDetector()

    private data class RealCase(
        val id: String,
        val kind: String,
        val count: Int,
        val file: File
    )

    private fun loadRealCases(): List<RealCase> {
        val root = listOf(File("real_fgo_screens"), File("../real_fgo_screens"))
            .firstOrNull { File(it, "cases/index.json").isFile && File(it, "manifest.json").isFile }
        assumeTrue("real_fgo_screens corpus not present", root != null)
        val dir = checkNotNull(root)

        val manifestObj = JSONObject(File(dir, "manifest.json").readText())
        val imagesArr = manifestObj.getJSONArray("images")
        val pathBySha = HashMap<String, String>(imagesArr.length())
        for (i in 0 until imagesArr.length()) {
            val item = imagesArr.getJSONObject(i)
            pathBySha[item.getString("sha256")] = item.getString("path")
        }

        val casesText = File(dir, "cases/index.json").readText().trim()
        val casesArr = if (casesText.startsWith("[")) {
            JSONArray(casesText)
        } else {
            JSONObject(casesText).getJSONArray("cases")
        }
        return List(casesArr.length()) { i ->
            val obj = casesArr.getJSONObject(i)
            val sha = obj.getString("sha256")
            val relPath = checkNotNull(pathBySha[sha]) { "Missing manifest entry for $sha" }
            RealCase(
                id = obj.getString("id"),
                kind = obj.getString("kind"),
                count = obj.optInt("count", 0),
                file = File(dir, relPath)
            )
        }
    }

    @Test
    fun `all 167 real native FGO screenshots pass exact choice and diamond detection`() {
        val cases = loadRealCases()
        assertTrue("Expected full corpus", cases.size >= 160)

        var choiceChecked = 0
        var diamondPosChecked = 0
        var diamondNegChecked = 0
        val failures = mutableListOf<String>()

        for (case in cases) {
            val bitmap = BitmapFactory.decodeFile(case.file.absolutePath)
            requireNotNull(bitmap) { "Failed to decode ${case.file}" }
            try {
                val regions = FgoViewportLayout.regionsForScreen(bitmap.width, bitmap.height)
                val pixels = bitmap.framePixels()

                // 1. Direct fixed-slot choice detection + QA NativeDrawing compatibility pipeline.
                val directChoices = detector.detectFixedChoiceSlots(bitmap, regions.choiceSlotLayouts, pixels)
                val qaChoices = runQaChoicePipeline(bitmap, regions)
                if (case.kind == "choice") {
                    choiceChecked++
                    if (directChoices.size != case.count) {
                        failures.add("${case.id}: direct choice count=${directChoices.size}, expected=${case.count}")
                    }
                    if (qaChoices.size != case.count) {
                        failures.add("${case.id}: QA choice pipeline count=${qaChoices.size}, expected=${case.count}")
                    }
                } else {
                    if (directChoices.isNotEmpty()) {
                        failures.add("${case.id} (${case.kind}): false direct choice count=${directChoices.size}")
                    }
                    if (qaChoices.isNotEmpty()) {
                        failures.add("${case.id} (${case.kind}): false QA choice count=${qaChoices.size}")
                    }
                }

                // 2. Continue-diamond detection.
                // REPO-7 is a dialogue frame without a continue diamond drawn; NEG-209 is a skip-confirmation
                // modal rendered over an active dialogue whose bottom-right continue diamond is visibly present.
                val marker = detector.dialogueCompleteMarkerReport(bitmap, regions.dialogueComplete, pixels)
                if (case.kind == "dialogue" && case.id != "REPO-7") {
                    diamondPosChecked++
                    if (!marker.shapeVisible || !marker.evidence) {
                        failures.add("${case.id}: missed continue diamond ($marker)")
                    }
                } else if (case.id != "NEG-209") {
                    diamondNegChecked++
                    if (marker.shapeVisible || marker.evidence) {
                        failures.add("${case.id} (${case.kind}): false continue diamond ($marker)")
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }

        assertTrue("Expected >= 40 choice cases, checked $choiceChecked", choiceChecked >= 40)
        assertTrue("Expected >= 45 diamond cases, checked $diamondPosChecked", diamondPosChecked >= 45)
        assertTrue("Expected >= 115 non-diamond cases, checked $diamondNegChecked", diamondNegChecked >= 115)
        assertTrue("Failures (${failures.size}):\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun `representative real screenshots pass across 720p and 4to3 tablet rescaling and edge occlusion`() {
        val cases = loadRealCases().associateBy { it.id }
        val choiceIds = listOf("CHO-001", "CHO-BLACK", "CHO-SUNSET", "REG-023", "REG-024", "CHO-THREE", "CHO-FOUR", "CHO-FIVE", "CHO-SIX")
        val dialogueIds = listOf("DLG-NIGHT", "DLG-SNOW", "DLG-WHITE", "DLG-NARRATION", "NEG-090")
        val negativeIds = listOf("NEG-TITLE", "NEG-BATTLE", "NEG-SETTINGS", "NEG-134")

        for ((rw, rh) in listOf(1280 to 720, 2048 to 1536)) {
            for (id in choiceIds) {
                val case = cases[id] ?: continue
                val src = BitmapFactory.decodeFile(case.file.absolutePath)!!
                val resized = remapViewport(src, rw, rh)
                try {
                    val regions = FgoViewportLayout.regionsForScreen(rw, rh)
                    val found = detector.detectFixedChoiceSlots(resized, regions.choiceSlotLayouts)
                    assertEquals("$id @ ${rw}x$rh", case.count, found.size)
                } finally {
                    resized.recycle()
                    src.recycle()
                }
            }
            for (id in dialogueIds) {
                val case = cases[id] ?: continue
                val src = BitmapFactory.decodeFile(case.file.absolutePath)!!
                val resized = remapViewport(src, rw, rh)
                try {
                    val regions = FgoViewportLayout.regionsForScreen(rw, rh)
                    val marker = detector.dialogueCompleteMarkerReport(resized, regions.dialogueComplete)
                    assertTrue("$id @ ${rw}x$rh should detect diamond: $marker", marker.shapeVisible)
                } finally {
                    resized.recycle()
                    src.recycle()
                }
            }
            for (id in negativeIds) {
                val case = cases[id] ?: continue
                val src = BitmapFactory.decodeFile(case.file.absolutePath)!!
                val resized = remapViewport(src, rw, rh)
                try {
                    val regions = FgoViewportLayout.regionsForScreen(rw, rh)
                    assertTrue("$id @ ${rw}x$rh false choice", detector.detectFixedChoiceSlots(resized, regions.choiceSlotLayouts).isEmpty())
                    assertFalse("$id @ ${rw}x$rh false diamond", detector.dialogueCompleteMarkerReport(resized, regions.dialogueComplete).shapeVisible)
                } finally {
                    resized.recycle()
                    src.recycle()
                }
            }
        }

        // Full right-edge floating-button occlusion on real REG-023 and CHO-SIX screenshots.
        for (id in listOf("REG-023", "CHO-SIX")) {
            val case = cases[id] ?: continue
            val src = BitmapFactory.decodeFile(case.file.absolutePath)!!.copy(Bitmap.Config.ARGB_8888, true)
            try {
                val regions = FgoViewportLayout.regionsForScreen(src.width, src.height)
                val sx = regions.viewport.width() / 1920f
                val coverLeft = regions.viewport.left + 1580f * sx
                Canvas(src).drawRect(coverLeft, 0f, src.width.toFloat(), src.height.toFloat(), Paint().apply {
                    color = Color.rgb(51, 51, 51)
                })
                assertEquals(
                    "$id with full right occlusion",
                    case.count,
                    detector.detectFixedChoiceSlots(src, regions.choiceSlotLayouts).size
                )
            } finally {
                src.recycle()
            }
        }
    }

    /** Mirrors NativeDrawing.detect's choice flow to ensure Android QA stays 100% compatible. */
    private fun runQaChoicePipeline(image: Bitmap, regions: FgoScreenRegions): List<Rect> {
        val search = regions.choiceSearch
        val pixels = image.framePixels()
        var raw = detector.detectChoiceButtons(image, search, pixels)
        val topTolerance = (search.height() * 0.02f).toInt().coerceAtLeast(8)
        if (raw.isNotEmpty() && (raw.first().top <= search.top + topTolerance || raw.size >= 4)) {
            val extended = Rect(search).apply { top = regions.viewport.top }
            val expanded = detector.detectChoiceButtons(image, extended, pixels)
            if (expanded.size >= raw.size) raw = expanded
        }
        if (raw.size == 5) {
            val last = regions.choiceSlotLayouts.single { it.size == 6 }.last()
            detector.detectChoiceButtons(image, last, pixels).singleOrNull()?.let {
                raw = (raw + it).sortedBy { box -> box.top }
            }
        }
        return detector.snapChoiceButtonsToFixedSlots(image, raw, regions.choiceSlotLayouts, pixels)
    }

    private fun remapViewport(source: Bitmap, width: Int, height: Int): Bitmap {
        val from = FgoViewportLayout.viewportForScreen(source.width, source.height)
        val to = FgoViewportLayout.viewportForScreen(width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            val canvas = Canvas(this)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(source, from, to, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }
}
