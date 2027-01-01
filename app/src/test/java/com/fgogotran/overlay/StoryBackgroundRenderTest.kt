package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.fgogotran.ocr.OcrEngineId
import com.fgogotran.ocr.OcrTextLine
import com.fgogotran.text.EmphasisRange
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoryBackgroundRenderTest {

    private val root: File by lazy {
        generateSequence(File(requireNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
    }

    @Test
    fun `transparent source bitmap falls back cleanly to legacy flat backgrounds`() = withFonts {
        val source = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        try {
            val regions = FgoViewportLayout.regionsForScreen(1920, 1080)
            val nameBox = regions.nameRender
            val plateTop = nameBox.top + 8f
            val plateBottom = nameBox.bottom - 8f
            assertIs<StoryBackgroundStyle.Nameplate.LegacyFlat>(
                StoryBackgroundStyle.sampleNameplate(
                    source, nameBox.left + 42f, plateTop, nameBox.left + 500f, plateBottom,
                    nameBox.left + 500f, 1f
                )
            )
            val dlgBox = RectF(regions.dialogueRender)
            assertIs<StoryBackgroundStyle.Dialogue.LegacyFlat>(
                StoryBackgroundStyle.sampleDialogue(source, dlgBox, dlgBox, 0f, 1f)
            )

            val instructions = listOf(
                RenderInstruction(
                    ClassifiedRegion(
                        TextRegion.NAME_LABEL, emptyList(), nameBox, OcrEngineId.PADDLE_OCR,
                        sourcePlateBounds = Rect(nameBox.left + 42, nameBox.top + 8, nameBox.left + 520, nameBox.bottom - 8),
                        sourceNameTextBounds = Rect(nameBox.left + 55, nameBox.top + 20, nameBox.left + 260, nameBox.bottom - 20)
                    ),
                    "瑪修", targetLocale = "zh-Hant"
                ),
                RenderInstruction(
                    ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), regions.dialogueRender, OcrEngineId.PADDLE_OCR),
                    "前輩，準備好了嗎？", targetLocale = "zh-Hant"
                )
            )
            val rendered = renderer.render(source, instructions, 1920, 1080)
            val nameBg = rendered.getPixel(nameBox.left + 48, nameBox.top + 14)
            assertEquals(Color.rgb(36, 84, 132), nameBg)
            val dlgBg = rendered.getPixel(regions.dialogueRender.left + 120, regions.dialogueRender.top + 36)
            assertEquals(Color.rgb(27, 48, 78), dlgBg)
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    @Test
    fun `nameplate adapts to dark and bright FGO scenes, ignores text, and feathers right edge`() = withFonts {
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val regions = FgoViewportLayout.regionsForScreen(1920, 1080)
        val nameBox = regions.nameRender
        val scenarios = listOf(
            Triple("dark", Color.rgb(17, 61, 122), Color.rgb(19, 69, 138)),
            Triple("bright", Color.rgb(80, 124, 185), Color.rgb(35, 85, 154))
        )
        try {
            for ((label, upper, lower) in scenarios) {
                val source = synthesizeFgoFrame(
                    nameBox = nameBox,
                    namePlateRight = nameBox.left + 460,
                    nameUpper = upper,
                    nameLower = lower,
                    dlgBox = regions.dialogueRender,
                    dlgTop = Color.rgb(10, 32, 66),
                    dlgBottom = Color.rgb(6, 22, 50),
                    scanlinePhase = 1.5f
                )
                try {
                    // Draw bright white fake JP text across the nameplate center and bright scene artwork to its right.
                    val srcCanvas = Canvas(source)
                    val whitePaint = Paint().apply { color = Color.rgb(235, 235, 235) }
                    srcCanvas.drawRect(nameBox.left + 60f, nameBox.top + 26f, nameBox.left + 320f, nameBox.top + 66f, whitePaint)
                    srcCanvas.drawRect(nameBox.left + 462f, nameBox.top.toFloat(), nameBox.right.toFloat(), nameBox.bottom.toFloat(), whitePaint)

                    val sampled = StoryBackgroundStyle.sampleNameplate(
                        source = source,
                        plateLeft = nameBox.left + 42f,
                        plateTop = nameBox.top + 8f,
                        plateRight = nameBox.left + 720f, // Long English name expanding past native plate
                        plateBottom = nameBox.bottom - 8f,
                        detectedPlateRight = nameBox.left + 460f,
                        scale = 1f
                    )
                    assertIs<StoryBackgroundStyle.Nameplate.Adaptive>(sampled, label)
                    assertRgbNear(upper, sampled.upperColor, 2, "$label upper")
                    assertRgbNear(lower, sampled.lowerColor, 2, "$label lower")

                    val region = ClassifiedRegion(
                        TextRegion.NAME_LABEL, emptyList(), nameBox, OcrEngineId.PADDLE_OCR,
                        sourcePlateBounds = Rect(nameBox.left + 42, nameBox.top + 8, nameBox.left + 460, nameBox.bottom - 8),
                        sourceNameTextBounds = Rect(nameBox.left + 55, nameBox.top + 25, nameBox.left + 320, nameBox.top + 68)
                    )
                    // Test long English name exceeding detectedPlate.right.
                    val rendered = renderer.render(
                        source,
                        listOf(RenderInstruction(region, "Artoria Pendragon", targetLocale = "en")),
                        1920, 1080
                    )
                    // Opaque core over the original JP bounds must stay 100% opaque.
                    assertEquals(255, Color.alpha(rendered.getPixel(nameBox.left + 200, nameBox.top + 16)), "$label upper core alpha")
                    assertEquals(255, Color.alpha(rendered.getPixel(nameBox.left + 200, nameBox.bottom - 14)), "$label lower core alpha")
                    // Upper band matches upper sampled color; lower glossy band matches lower sampled color.
                    val drawnUpper = rendered.getPixel(nameBox.left + 80, nameBox.top + 15)
                    val drawnLower = rendered.getPixel(nameBox.left + 80, nameBox.bottom - 15)
                    assertRgbNear(upper, drawnUpper, 3, "$label drawn upper")
                    assertRgbNear(lower, drawnLower, 3, "$label drawn lower")
                    // Right feather tail fades smoothly to near-transparent past plateRight.
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                        typeface = FgoTypefaceProvider.storyTypeface(RuntimeEnvironment.getApplication(), "en")
                        textSize = NameRenderGeometry.TEXT_SIZE_EN
                    }
                    val plateRight = NameRenderGeometry.plateRight(
                        basePlateRight = minOf(nameBox.left + 320f + 6f, nameBox.left + 460f),
                        textLeft = nameBox.left + 55f,
                        textWidth = paint.measureText("Artoria Pendragon"),
                        rightInset = 10f,
                        maxRight = 1920f
                    ).roundToInt()
                    val tailMidAlpha = Color.alpha(rendered.getPixel(plateRight + 10, nameBox.centerY()))
                    val tailEndAlpha = Color.alpha(rendered.getPixel(plateRight + 22, nameBox.centerY()))
                    assertTrue(tailMidAlpha in 20..220, "$label right feather mid alpha=$tailMidAlpha")
                    assertTrue(tailEndAlpha < tailMidAlpha, "$label right feather should decrease ($tailEndAlpha vs $tailMidAlpha)")
                } finally {
                    source.recycle()
                }
            }
        } finally {
            renderer.releaseBuffers()
        }
    }

    @Test
    fun `dialogue adapts to dark and bright scenes, locks scanline phase, keeps core opaque, and matches playback`() = withFonts {
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val regions = FgoViewportLayout.regionsForScreen(1920, 1080)
        val dlgBox = regions.dialogueRender
        val scenarios = listOf(
            Triple("dark-p1", Color.rgb(10, 32, 66) to Color.rgb(6, 22, 50), 1.5f),
            Triple("bright-p2", Color.rgb(46, 68, 102) to Color.rgb(42, 59, 87), 4.8f)
        )
        try {
            for ((label, colors, phase) in scenarios) {
                val (dlgTop, dlgBottom) = colors
                val source = synthesizeFgoFrame(
                    nameBox = regions.nameRender,
                    namePlateRight = regions.nameRender.left + 420,
                    nameUpper = Color.rgb(35, 75, 135),
                    nameLower = Color.rgb(23, 72, 140),
                    dlgBox = dlgBox,
                    dlgTop = dlgTop,
                    dlgBottom = dlgBottom,
                    scanlinePhase = phase
                )
                try {
                    val jpLine = OcrTextLine(
                        "星見台〈カルデア〉に戻ろう。",
                        Rect(dlgBox.left + 100, dlgBox.top + 48, dlgBox.left + 720, dlgBox.top + 104),
                        1f
                    )
                    // Paint simulated white Japanese text inside jpLine so we verify sampling ignores it.
                    Canvas(source).drawRect(jpLine.boundingBox, Paint().apply { color = Color.rgb(230, 230, 230) })

                    val sampled = StoryBackgroundStyle.sampleDialogue(
                        source, RectF(dlgBox.left + 80f, dlgBox.top + 20f, dlgBox.left + 800f, dlgBox.top + 160f),
                        RectF(dlgBox), 0f, 1f
                    )
                    assertIs<StoryBackgroundStyle.Dialogue.Adaptive>(sampled, label)
                    assertRgbNear(dlgTop, sampled.topColor, 4, "$label top")
                    assertRgbNear(dlgBottom, sampled.bottomColor, 4, "$label bottom")
                    val phaseDelta = circularDistance(phase, sampled.scanlinePhasePx, sampled.scanlinePeriodPx)
                    assertTrue(phaseDelta <= 0.6f, "$label phase mismatch: expected=$phase actual=${sampled.scanlinePhasePx}")

                    for (bilingual in listOf(false, true)) {
                        val instruction = RenderInstruction(
                            ClassifiedRegion(TextRegion.DIALOGUE_BOX, listOf(jpLine), dlgBox, OcrEngineId.PADDLE_OCR),
                            "我們回到觀星臺〈迦勒底〉吧。\n故事就從這裡開始。",
                            sourceText = "星見台〈カルデア〉に戻ろう。\nここから物語が始まる。",
                            targetLocale = "zh-Hant",
                            showOriginalText = bilingual,
                            emphasisRanges = listOf(EmphasisRange(0, 2))
                        )
                        val bounds = mutableListOf<Rect>()
                        val staticResult = renderer.renderWithChoices(source, listOf(instruction), bounds)
                        val staticCopy = staticResult.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        val frame = renderer.prepareDialoguePlayback(
                            source, listOf(instruction), DialoguePlaybackSettings(DialogueTextSpeed.HALF, 1)
                        )
                        try {
                            val drawRect = bounds.single()
                            assertEquals(drawRect, frame.panels.single().bounds, "$label/$bilingual bounds")
                            assertTrue(dlgBox.contains(drawRect) || bilingual, "$label/$bilingual inside panel")
                            assertTrue(frame.bitmap.sameAs(staticCopy), "$label/$bilingual static vs playback bitmap")

                            // Every pixel inside the original JP bounding box AND the +34px OCR right safety
                            // padding (for under-measured trailing dashes like "────") must stay 100% opaque.
                            for (y in jpLine.boundingBox.top until jpLine.boundingBox.bottom step 6) {
                                for (x in jpLine.boundingBox.left..(jpLine.boundingBox.right + 30) step 10) {
                                    assertEquals(255, Color.alpha(staticCopy.getPixel(x, y)), "$label/$bilingual JP+padding core alpha at $x,$y")
                                }
                            }

                            // Outward right feather skirt past clearBox fades smoothly to translucent inside drawRect.
                            val rightOuterAlpha = Color.alpha(staticCopy.getPixel(drawRect.right - 2, drawRect.centerY()))
                            val rightInnerAlpha = Color.alpha(staticCopy.getPixel(drawRect.right - 28, drawRect.centerY()))
                            assertEquals(255, rightInnerAlpha, "$label/$bilingual inner clearBox right alpha=$rightInnerAlpha")
                            assertTrue(rightOuterAlpha < 80, "$label/$bilingual outer right feather alpha=$rightOuterAlpha")

                            // Blank playback layer reproduces the exact adaptive feathered/scanlined background.
                            val revealBlank = frame.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                            try {
                                frame.drawReveal(Canvas(revealBlank), 0)
                                val bgX = drawRect.right - 26
                                val bgY = drawRect.centerY()
                                assertEquals(
                                    staticCopy.getPixel(bgX, bgY),
                                    revealBlank.getPixel(bgX, bgY),
                                    "$label/$bilingual blank playback parity"
                                )
                                // Scanlines produce subtle vertical blue-channel modulation on blank layer.
                                val blankBlues = (drawRect.top + 30 until drawRect.bottom - 30).map { y ->
                                    Color.blue(revealBlank.getPixel(drawRect.left + 40, y))
                                }
                                assertTrue(blankBlues.max() - blankBlues.min() >= 3, "$label/$bilingual missing scanline ripple")

                                // Completed reveal matches static bitmap identically.
                                revealBlank.eraseColor(Color.TRANSPARENT)
                                Canvas(revealBlank).drawBitmap(frame.bitmap, 0f, 0f, null)
                                frame.drawReveal(Canvas(revealBlank), frame.timeline.text.length)
                                assertTrue(revealBlank.sameAs(staticCopy), "$label/$bilingual completed reveal")
                            } finally {
                                revealBlank.recycle()
                            }
                        } finally {
                            staticCopy.recycle()
                            frame.close()
                        }
                    }
                } finally {
                    source.recycle()
                }
            }
        } finally {
            renderer.releaseBuffers()
        }
    }

    @Test
    fun `neutral text gets vertical silver sheen while ellipsis and colored ink stay solid`() = withFonts {
        val source = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val regions = FgoViewportLayout.regionsForScreen(1920, 1080)
        try {
            // 1. Neutral Chinese dialogue + name: top of glyphs brighter than bottom, and middle crosses 218 +/- 3.
            val neutralInstructions = listOf(
                RenderInstruction(
                    ClassifiedRegion(
                        TextRegion.NAME_LABEL, emptyList(), regions.nameRender, OcrEngineId.PADDLE_OCR,
                        sourcePlateBounds = Rect(42, 743, 520, 820),
                        sourceNameTextBounds = Rect(55, 755, 300, 810)
                    ),
                    "奧爾嘉瑪麗", targetLocale = "zh-Hant"
                ),
                RenderInstruction(
                    ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), regions.dialogueRender, OcrEngineId.PADDLE_OCR),
                    "這裡就是觀星臺。", targetLocale = "zh-Hant"
                )
            )
            val neutralBitmap = renderer.render(source, neutralInstructions, 1920, 1080)
            assertHasVerticalSilverSheen(neutralBitmap, regions.nameRender, "name")
            assertHasVerticalSilverSheen(neutralBitmap, regions.dialogueRender, "dialogue")

            // 2. Baseline-only English ellipsis ("…" and "……") skips gradient and retains crisp 218 +/- 3 ink.
            for (ellipsis in listOf("…", "……")) {
                val ellipsisInstruction = RenderInstruction(
                    ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), regions.dialogueRender, OcrEngineId.PADDLE_OCR),
                    ellipsis, targetLocale = "en"
                )
                val ellipsisBitmap = renderer.render(source, listOf(ellipsisInstruction), 1920, 1080)
                val near218 = countPixelsNear(ellipsisBitmap, regions.dialogueRender, Color.rgb(218, 218, 218), tolerance = 3)
                assertTrue(near218 >= 30, "ellipsis '$ellipsis' lost neutral 218 ink: count=$near218")
            }

            // 3. Special colored story ink (red/yellow) and bilingual cyan original stay solid without silver sheen.
            val red = Color.rgb(220, 0, 0)
            val coloredInstruction = RenderInstruction(
                ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), regions.dialogueRender, OcrEngineId.PADDLE_OCR),
                "危險警告！", sourceText = "危険警告！", textColor = red, targetLocale = "zh-Hant", showOriginalText = true
            )
            val coloredBitmap = renderer.render(source, listOf(coloredInstruction), 1920, 1080)
            val redPixels = countPixelsNear(coloredBitmap, regions.dialogueRender, red, tolerance = 2)
            val cyanPixels = countPixelsNear(coloredBitmap, regions.dialogueRender, Color.rgb(80, 235, 235), tolerance = 2)
            val brightWhitePixels = countPixelsNear(coloredBitmap, regions.dialogueRender, Color.rgb(240, 240, 240), tolerance = 12)
            assertTrue(redPixels > 50, "red ink missing: $redPixels")
            assertTrue(cyanPixels > 50, "cyan original ink missing: $cyanPixels")
            assertEquals(0, brightWhitePixels, "colored text must not receive neutral silver sheen")
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    @Test
    fun `long adaptive dialogue restores bottom-right 45-degree blue squares across ultrawide viewport and playback`() = withFonts {
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val width = 2340
        val height = 1080
        val viewport = FgoViewportLayout.viewportForScreen(width, height) // left=210, top=0, 1920x1080
        val regions = FgoViewportLayout.regionsForScreen(width, height)
        val dlgBox = regions.dialogueRender
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.rgb(16, 16, 20))
        // Paint uniform native-FGO-style dark navy dialogue box across the ultrawide viewport.
        Canvas(source).drawRect(dlgBox, Paint().apply { color = Color.rgb(12, 34, 68) })
        try {
            val longJp = OcrTextLine(
                "ここは私の冥界、第一冥界トラトラウキ。そして紅閻魔の第二冥界イスタウキ。",
                Rect(viewport.left + 170, dlgBox.top + 48, viewport.left + 1720, dlgBox.top + 104),
                1f
            )
            val instruction = RenderInstruction(
                ClassifiedRegion(TextRegion.DIALOGUE_BOX, listOf(longJp), dlgBox, OcrEngineId.PADDLE_OCR),
                "這裡是我的第一冥界特拉特勞基，也是紅閻魔的第二冥界伊斯塔烏基。\n這段測試用來驗證長句延伸到右下角方塊處的無縫接色。",
                sourceText = longJp.text,
                targetLocale = "zh-Hant",
                showOriginalText = false
            )
            val bounds = mutableListOf<Rect>()
            val staticCopy = renderer.renderWithChoices(source, listOf(instruction), bounds).bitmap
                .copy(Bitmap.Config.ARGB_8888, false)
            val frame = renderer.prepareDialoguePlayback(
                source, listOf(instruction), DialoguePlaybackSettings(DialogueTextSpeed.HALF, 1)
            )
            val revealBlank = frame.bitmap.copy(Bitmap.Config.ARGB_8888, true)
            try {
                val drawRect = bounds.single()
                assertTrue(drawRect.right > viewport.left + 1700, "Expected long dialogue reaching right diamonds: $drawRect")
                assertTrue(frame.bitmap.sameAs(staticCopy), "Static and playback bitmaps must match")

                // Use blank playback layer (0 chars revealed) so text strokes never disturb background probes.
                frame.drawReveal(Canvas(revealBlank), 0)

                val probeY = (viewport.top + 1015).coerceAtMost(drawRect.bottom - 14)
                val outsideDiamondBlue = Color.blue(revealBlank.getPixel(viewport.left + 1350, probeY))
                val bigDiamondBlue = Color.blue(revealBlank.getPixel(viewport.left + 1519, probeY))
                val midDiamondBlue = Color.blue(revealBlank.getPixel(viewport.left + 1637, viewport.top + 965))
                val midOutsideBlue = Color.blue(revealBlank.getPixel(viewport.left + 1545, viewport.top + 965))

                assertTrue(
                    bigDiamondBlue - outsideDiamondBlue >= 18,
                    "Big bottom-left 45° square missing: inside=$bigDiamondBlue outside=$outsideDiamondBlue"
                )
                assertTrue(
                    midDiamondBlue - midOutsideBlue >= 18,
                    "Mid upper-right 45° square missing: inside=$midDiamondBlue outside=$midOutsideBlue"
                )
                // Outside drawRect remains untouched transparent.
                assertEquals(0, Color.alpha(staticCopy.getPixel(viewport.left + 1850, viewport.top + 965)))
            } finally {
                revealBlank.recycle()
                staticCopy.recycle()
                frame.close()
            }
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    private fun synthesizeFgoFrame(
        nameBox: Rect,
        namePlateRight: Int,
        nameUpper: Int,
        nameLower: Int,
        dlgBox: Rect,
        dlgTop: Int,
        dlgBottom: Int,
        scanlinePhase: Float
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(20, 20, 24))
        val canvas = Canvas(bitmap)
        val plateTop = nameBox.top + 8
        val plateBottom = nameBox.bottom - 8
        val splitY = plateTop + ((plateBottom - plateTop) * 0.72f).roundToInt()
        canvas.drawRect(nameBox.left + 42f, plateTop.toFloat(), namePlateRight.toFloat(), splitY.toFloat(),
            Paint().apply { color = nameUpper })
        canvas.drawRect(nameBox.left + 42f, splitY.toFloat(), namePlateRight.toFloat(), plateBottom.toFloat(),
            Paint().apply { color = nameLower })

        val period = StoryBackgroundStyle.SCANLINE_PERIOD_REF
        val spanY = (dlgBox.height() - 1).coerceAtLeast(1).toFloat()
        val rowPixels = IntArray(dlgBox.width())
        for (y in dlgBox.top until dlgBox.bottom) {
            val t = (y - dlgBox.top) / spanY
            val wave = cos((2.0 * PI * (y - scanlinePhase)) / period)
            val r = (Color.red(dlgTop) * (1f - t) + Color.red(dlgBottom) * t + wave * 2.0).roundToInt().coerceIn(0, 255)
            val g = (Color.green(dlgTop) * (1f - t) + Color.green(dlgBottom) * t + wave * 4.0).roundToInt().coerceIn(0, 255)
            val b = (Color.blue(dlgTop) * (1f - t) + Color.blue(dlgBottom) * t + wave * 5.0).roundToInt().coerceIn(0, 255)
            rowPixels.fill(Color.rgb(r, g, b))
            bitmap.setPixels(rowPixels, 0, dlgBox.width(), dlgBox.left, y, dlgBox.width(), 1)
        }
        return bitmap
    }

    private fun assertHasVerticalSilverSheen(bitmap: Bitmap, area: Rect, label: String) {
        val neutralYs = mutableListOf<Pair<Int, Int>>() // (y, luma)
        var near218 = 0
        for (y in area.top until area.bottom) {
            for (x in area.left until area.right) {
                val p = bitmap.getPixel(x, y)
                if (Color.alpha(p) < 250) continue
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                if (abs(r - g) <= 2 && abs(g - b) <= 2 && r >= 185) {
                    neutralYs += y to r
                    if (abs(r - 218) <= 3) near218++
                }
            }
        }
        assertTrue(neutralYs.size > 100, "$label missing glyph core pixels (${neutralYs.size})")
        assertTrue(near218 > 20, "$label missing 218+/-3 ink pixels for QA ($near218)")
        val minY = neutralYs.minOf { it.first }
        val maxY = neutralYs.maxOf { it.first }
        val topMax = neutralYs.filter { it.first <= minY + 8 }.maxOf { it.second }
        val botMin = neutralYs.filter { it.first >= maxY - 8 }.minOf { it.second }
        assertTrue(topMax >= 232, "$label top of glyph not bright silver: $topMax")
        assertTrue(botMin <= 208, "$label bottom of glyph not darker silver: $botMin")
        assertTrue(topMax - botMin >= 25, "$label vertical sheen delta too small: $topMax -> $botMin")
    }

    private fun countPixelsNear(bitmap: Bitmap, area: Rect, target: Int, tolerance: Int): Int {
        val tr = Color.red(target); val tg = Color.green(target); val tb = Color.blue(target)
        var count = 0
        for (y in area.top until area.bottom) {
            for (x in area.left until area.right) {
                val p = bitmap.getPixel(x, y)
                if (Color.alpha(p) < 250) continue
                if (abs(Color.red(p) - tr) <= tolerance &&
                    abs(Color.green(p) - tg) <= tolerance &&
                    abs(Color.blue(p) - tb) <= tolerance
                ) {
                    count++
                }
            }
        }
        return count
    }

    private fun assertRgbNear(expected: Int, actual: Int, tolerance: Int, label: String) {
        val dr = abs(Color.red(expected) - Color.red(actual))
        val dg = abs(Color.green(expected) - Color.green(actual))
        val db = abs(Color.blue(expected) - Color.blue(actual))
        assertTrue(
            dr <= tolerance && dg <= tolerance && db <= tolerance,
            "$label mismatch: expected=(${Color.red(expected)},${Color.green(expected)},${Color.blue(expected)}) " +
                "actual=(${Color.red(actual)},${Color.green(actual)},${Color.blue(actual)})"
        )
    }

    private fun circularDistance(a: Float, b: Float, period: Float): Float {
        val diff = abs(a - b) % period
        return minOf(diff, period - diff)
    }

    private inline fun withFonts(block: () -> Unit) {
        val fields = listOf(
            "cachedSimplifiedTypeface" to "FgoStory.otf",
            "cachedTraditionalTypeface" to "FgoStory_td.otf",
            "cachedEnglishTypeface" to "FgoStory_en.ttf"
        ).map { (name, file) ->
            val field = FgoTypefaceProvider::class.java.getDeclaredField(name).apply { isAccessible = true }
            Triple(field, field.get(null), File(root, "app/src/main/assets/fonts/$file"))
        }
        try {
            fields.forEach { (field, _, file) -> field.set(null, Typeface.createFromFile(file)) }
            block()
        } finally {
            fields.forEach { (field, original, _) -> field.set(null, original) }
        }
    }
}
