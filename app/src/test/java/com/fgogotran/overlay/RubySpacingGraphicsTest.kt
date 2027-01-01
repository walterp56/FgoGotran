package com.fgogotran.overlay

import android.app.Activity
import android.graphics.*
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import com.fgogotran.ocr.OcrEngineId
import com.fgogotran.storylibrary.DialogueSize
import com.fgogotran.text.EmphasisRange
import com.fgogotran.text.EmphasisText
import java.io.File
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.*

/** Actual fonts, layout, clipping and styled history; no OCR model or translation API is invoked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RubySpacingGraphicsTest {
    private val root = generateSequence(File(requireNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val directory get() = File(root, "app/build/reports/ruby-spacing").apply { mkdirs() }
    private val original = "彼女〈オルガマリー〉が次元孔に消えていくのを見届けたあと、\n意識を失った時はどうなるかと思った。"

    @Test fun `reported dialogue ruby renders identically with Unicode separator spaces in all targets`() = withFonts {
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        try {
            for (target in listOf("zh-Hans", "zh-Hant", "en")) for (bilingual in listOf(false, true)) {
                val tight = when(target) {
                    "en" -> "After I saw her〈Olga Marie〉 vanish into the dimensional hole,\n" +
                        "I wondered what would become of me when I lost consciousness."
                    "zh-Hant" -> "目送她〈奧爾加瑪麗〉消失在次元孔之後，\n失去意識時，我還以為會怎樣呢。"
                    else -> "目送她〈奥尔加玛丽〉消失在次元孔之后，\n失去意识时，我还以为会怎样呢。"
                }
                val spaced = tight.replace("〈", " \u3000〈").replace("〉", "〉\t")
                val region = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), Rect(316,833,2015,1052), OcrEngineId.PADDLE_OCR)
                val instruction = RenderInstruction(region, tight, sourceText = original, targetLocale = target, showOriginalText = bilingual)
                val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
                val settings = DialoguePlaybackSettings(DialogueTextSpeed.NORMAL, 1)
                renderer.prepareDialoguePlayback(source, listOf(instruction), settings).use { expected ->
                    renderer.prepareDialoguePlayback(source, listOf(instruction.copy(translatedText = spaced)), settings).use { actual ->
                        val before = expected.panels.single()
                        val panel = actual.panels.single()
                        assertEquals(before.bounds, panel.bounds, "$target/$bilingual")
                        assertEquals(before.rows.map { it.x to it.layer.top }, panel.rows.map { it.x to it.layer.top })
                        assertTrue(expected.bitmap.pixels().contentEquals(actual.bitmap.pixels()), "$target/$bilingual pixels differ")
                        assertEquals(1, panel.rows.sumOf { it.readings.size }, "Ruby omitted: $target/$bilingual")
                        val row = panel.rows.single { it.readings.isNotEmpty() }
                        val reading = row.readings.single()
                        assertTrue(row.text.substring(0,reading.end).endsWith(if(target == "en") "her" else "她"))
                        assertTrue(reading.layer.top >= panel.bounds.top)
                        assertFalse(panel.rows.any { '〈' in it.text || '〉' in it.text })
                        if (bilingual) {
                            assertTrue(panel.originalRows.all { it.readings.isEmpty() })
                            assertTrue(panel.originalRows.joinToString("") { it.text }.contains("〈オルガマリー〉"))
                        }
                        File(directory, "dialogue-$target-${if(bilingual) "bilingual" else "mono"}.png").outputStream().use {
                            actual.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                    }
                }
            }
        } finally { source.recycle() }
    }

    @Test fun `choices retain visible above-base ruby and body pixels for tight and spaced notation`() = withFonts {
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        try {
            for (target in listOf("zh-Hans", "zh-Hant", "en")) for (bilingual in listOf(false, true)) {
                val tight = if(target == "en") "The Great Command Spell〈Sirius Light〉." else "大令咒〈Sirius Light〉。"
                val spaced = tight.replace("〈", "\u00a0 〈").replace("〉", "〉\u3000")
                val region = ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), Rect(435,300,1905,435), OcrEngineId.PADDLE_OCR)
                val instruction = RenderInstruction(region, tight, sourceText = "大令呪〈シリウスライト〉。", targetLocale = target, showOriginalText = bilingual)
                val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
                val expected = renderer.render(source, listOf(instruction), 2340, 1080).copy(Bitmap.Config.ARGB_8888, false)
                val actual = renderer.render(source, listOf(instruction.copy(translatedText = spaced)), 2340, 1080)
                    .copy(Bitmap.Config.ARGB_8888, false)
                val plain = renderer.render(source, listOf(instruction.copy(translatedText = RubyRenderText.body(tight))), 2340, 1080)
                try {
                    assertTrue(expected.pixels().contentEquals(actual.pixels()), "$target/$bilingual pixels differ")
                    assertFalse(plain.pixels().contentEquals(actual.pixels()), "No visible choice ruby: $target/$bilingual")
                } finally { expected.recycle(); actual.recycle() }
            }
        } finally { source.recycle() }
    }

    @Test fun `long adjacent readings near panel edges survive joint fitting with proportional ruby`() = withFonts {
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        try {
            for ((target, text) in listOf(
                "zh-Hant" to "大令咒 〈Sirius Light〉與異聞帶　〈Lostbelt〉。",
                "zh-Hans" to "大令咒 〈Sirius Light〉与异闻带　〈Lostbelt〉。",
                "en" to "Spell 〈Sirius Light〉 and world　〈Lostbelt〉.")) {
                val region = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), Rect(316,833,2015,1052), OcrEngineId.PADDLE_OCR)
                val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
                renderer.prepareDialoguePlayback(source, listOf(RenderInstruction(region,text,targetLocale=target)),
                    DialoguePlaybackSettings(DialogueTextSpeed.NORMAL,1)).use { frame ->
                    assertEquals(2, frame.panels.single().rows.sumOf { it.readings.size }, target)
                    assertTrue(frame.panels.single().rows.size <= 2)
                    assertEquals(RubyRenderText.body(text).filterNot(Char::isWhitespace),
                        frame.panels.single().rows.joinToString("") { it.text }.filterNot(Char::isWhitespace))
                }
            }
        } finally { source.recycle() }
    }

    @Test fun `bilingual dialogue fits both languages and ruby through all story sizes`() = withFonts {
        val settings = DialoguePlaybackSettings(DialogueTextSpeed.NORMAL, 1)
        val sourceText = "大令呪〈シリウスライト〉。\n宙〈ソラ〉へ。"
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        for ((width, height) in listOf(1920 to 1080, 1280 to 720)) {
            val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val mapped = FgoViewportGeometry.map(FgoReferenceRect(35, 830, 1805, 1055), width, height)
                val bounds = Rect(mapped.left, mapped.top, mapped.right, mapped.bottom)
                val region = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), bounds, OcrEngineId.PADDLE_OCR)
                for ((target, translation) in listOf(
                    "zh-Hans" to "大令咒〈Sirius Light〉。\n前往宇宙〈天空〉。",
                    "zh-Hant" to "大令咒〈Sirius Light〉。\n前往宇宙〈天空〉。",
                    "en" to "Great Spell〈Sirius Light〉.\nInto the sky〈heavens〉."
                )) for (size in DialogueSize.entries) for (ruby in listOf(true, false)) {
                    val instruction = RenderInstruction(region, translation, sourceText = sourceText,
                        targetLocale = target, showOriginalText = true, dialogueSize = size, showAnnotations = ruby)
                    val label = "$width/$target/$size/ruby=$ruby"
                    renderer.prepareDialoguePlayback(source, listOf(instruction), settings).use { frame ->
                        val panel = frame.panels.singleOrNull() ?: fail("Missing dialogue: $label")
                        assertEquals(sourceText, panel.originalRows.joinToString("\n") { it.text }, label)
                        assertEquals(RubyRenderText.body(translation).filterNot(Char::isWhitespace),
                            panel.rows.joinToString("") { it.text }.filterNot(Char::isWhitespace), label)
                        assertEquals(if (ruby) 2 else 0, panel.rows.sumOf { it.readings.size }, label)
                        val plane = BilingualDialogueGeometry.renderPlane(
                            DialogueRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
                                bounds.bottom.toFloat()), FgoViewportLayout.viewportScaleForScreen(width, height))
                        assertTrue(panel.bounds.top >= kotlin.math.floor(plane.top).toInt() &&
                            panel.bounds.bottom <= kotlin.math.ceil(plane.bottom).toInt(), label)
                    }
                }
            } finally { source.recycle() }
        }
    }

    @Test fun `normal bilingual dialogue keeps the same fitted sizes across one and two lines`() = withFonts {
        val context = RuntimeEnvironment.getApplication()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = FgoTypefaceProvider.storyTypeface(context, "zh-Hant")
        }
        val japanesePaint = Paint(paint).apply {
            typeface = FgoTypefaceProvider.storyTypeface(context, "en")
            textLocale = Locale.JAPAN
        }
        val renderer = OverlayRenderer(context)
        val settings = DialoguePlaybackSettings(DialogueTextSpeed.NORMAL, 1)
        val scenes = listOf(
            "開口問的人是你吧。" to "聞いたのは君の方だろう。",
            "我說啊，從以前就想講了，\n你那副故作嚴肅的臉，能不能想辦法改一改？" to
                "なあ、まえから言おうと思ってたが、\nその深刻ぶった顔、何とかならんか。"
        )
        try {
            for ((width, height) in listOf(2340 to 1080, 1280 to 720)) {
                val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    val scale = FgoViewportLayout.viewportScaleForScreen(width, height)
                    val (translatedSize, originalSize) = if (height == 1080) 47f to 31f else 30f to 20f
                    val bounds = FgoViewportLayout.regionsForScreen(width, height).dialogueRender
                    val region = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), bounds, OcrEngineId.PADDLE_OCR)
                    for ((translated, original) in scenes) {
                        val instruction = RenderInstruction(region, translated, sourceText = original,
                            targetLocale = "zh-Hant", showOriginalText = true)
                        renderer.prepareDialoguePlayback(source, listOf(instruction), settings).use { frame ->
                            val panel = frame.panels.single()
                            val label = "${width}x$height, ${translated.lines().size} rows per language"
                            assertEquals(translated, panel.rows.joinToString("\n") { it.text }, label)
                            assertEquals(original, panel.originalRows.joinToString("\n") { it.text }, label)
                        for ((rows, size, rowPaint) in listOf(Triple(panel.rows, translatedSize, paint),
                            Triple(panel.originalRows, originalSize, japanesePaint))) {
                            rowPaint.textSize = size
                                for (row in rows) {
                                    val end = row.text.length
                                val expected = rowPaint.getRunAdvance(row.text, 0, end, 0, end, false, end)
                                    assertEquals(expected, row.advances.last(), 0.01f, "$label, target size $size")
                                }
                            }
                            assertTrue(panel.bounds.bottom <= kotlin.math.ceil(bounds.bottom + 2f * scale).toInt(), label)
                        }
                    }
                } finally { source.recycle() }
            }
        } finally { renderer.releaseBuffers() }
    }

    /** Replay the row boundary on the actual composite, including the expanded ruby band. */
    @Test fun bilingualRowsStayVisible() = withFonts {
        val source = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val bounds = FgoViewportLayout.regionsForScreen(source.width, source.height).dialogueRender
        val region = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), bounds, OcrEngineId.PADDLE_OCR)
        val japanese = "星見台〈カルデア〉はあの丘の向こうです。\n先輩、夜明けまでに帰りましょう。"
        val translations = listOf(
            "zh-Hant" to "觀星臺〈迦勒底〉就在那座山丘的另一邊。\n前輩，我們要在黎明〈破曉〉之前回去。",
            "zh-Hans" to "观星台〈迦勒底〉就在那座山丘的另一边。\n前辈，我们要在黎明〈破晓〉之前回去。",
            "en" to "The observatory〈Chaldea〉 is just beyond that hill.\n" +
                "Senpai, we should make our way back to the observatory before dawn〈sunrise〉."
        )
        try {
            for ((locale, text) in translations) {
                val input = RenderInstruction(region, text, japanese, targetLocale = locale, showOriginalText = true)
                val settings = DialoguePlaybackSettings(DialogueTextSpeed.NORMAL)
                renderer.prepareDialoguePlayback(source, listOf(input), settings).use { frame ->
                    val panel = frame.panels.single()
                    assertEquals(japanese.lines(), panel.originalRows.map { it.text }, locale)
                    assertEquals(RubyRenderText.body(text).lines(), panel.rows.map { it.text }, locale)
                    val partial = requireNotNull(frame.bitmap.copy(Bitmap.Config.ARGB_8888, true))
                    try {
                        frame.drawReveal(Canvas(partial), panel.rows.first().text.length)
                        for (i in 0..1) {
                            val row = panel.rows[i]
                            val layers = listOf(row.layer, row.readings.single().layer, panel.originalRows[i].layer)
                            for (layer in layers) {
                                val label = "$locale row $i at ${layer.left},${layer.top}"
                                assertTrue(panel.bounds.contains(layer.left, layer.top,
                                    layer.left + layer.bitmap.width, layer.top + layer.bitmap.height), label)
                                assertTrue(hasVisibleInk(frame.bitmap, layer), "Missing final ink: $label")
                                assertEquals(i == 0, hasVisibleInk(partial, layer), "Wrong row at first boundary: $label")
                            }
                        }
                    } finally { partial.recycle() }
                }
            }
        } finally { renderer.releaseBuffers(); source.recycle() }
    }

    private fun hasVisibleInk(composite: Bitmap, layer: DialoguePlaybackFrame.Layer): Boolean {
        // Sample glyph interiors only. Both white and cyan stand out from the dark plate.
        val mask = layer.bitmap.pixels()
        val pixels = IntArray(mask.size)
        val width = layer.bitmap.width
        composite.getPixels(pixels, 0, width, layer.left, layer.top, width, layer.bitmap.height)
        return mask.indices.any { p ->
            Color.alpha(mask[p]) > 180 && Color.green(mask[p]) > 160 && Color.green(pixels[p]) > 120
        }
    }

    @Test fun `long bilingual choice stays selectable and impossible choice leaves game pixels visible`() = withFonts {
        val width = 1280
        val height = 720
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        try {
            val bounds = FgoViewportLayout.regionsForScreen(width, height).choiceSlotLayouts.first().single()
            val region = ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), bounds, OcrEngineId.PADDLE_OCR)
            val instruction = RenderInstruction(region, "Proceed toward the next target〈Chaldea〉. ".repeat(4).trim(),
                sourceText = "大令呪〈シリウスライト〉を起動する", targetLocale = "en", showOriginalText = true)
            val rendered = renderer.renderWithChoices(source, listOf(instruction))
            val choice = rendered.choices.single()
            assertEquals(ChoicePlateGeometry.hitBounds(RectF(bounds), width, height), choice.hitBounds)
            assertNotNull(choice.selectionVisual).capture(choice.paintBounds).close()

            val impossible = instruction.copy(sourceText = "国".repeat(2500))
            val fallback = renderer.renderWithChoices(source, listOf(impossible))
            assertTrue(fallback.choices.isEmpty())
            assertTrue(fallback.bitmap.sameAs(source))
        } finally { source.recycle() }
    }

    @Test fun `styled history uses the same edits preserves spans and actually paints the reading`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val host = FrameLayout(activity)
        val view = RubyTextView(activity).apply {
            typeface = Typeface.createFromFile(File(root, "app/src/main/assets/fonts/FgoStory_en.ttf"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 54f)
            setTextColor(Color.WHITE)
        }
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(1400, 180).apply { leftMargin = 100; topMargin = 100 })
        fun draw(value: String): Bitmap {
            val start = value.indexOf("real")
            val encoded = EmphasisText.encode(value, listOf(EmphasisRange(start,start+"real reason".length)))
            val styled = SpannableStringBuilder(encoded)
            val quote = ForegroundColorSpan(Color.BLUE)
            val base = ForegroundColorSpan(Color.CYAN)
            val suffix = ForegroundColorSpan(Color.GREEN)
            styled.setSpan(quote, styled.length-1, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            styled.setSpan(base, encoded.indexOf("her"), encoded.indexOf("her")+3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            styled.setSpan(suffix, encoded.indexOf("reason"), encoded.indexOf("reason")+6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            view.setRubyText(styled)
            val expected = "「After her, the real reason.」"
            assertEquals(expected, view.text.toString())
            val rendered = view.text as Spanned
            assertEquals(expected.lastIndex, rendered.getSpanStart(quote))
            assertEquals(expected.indexOf("her"), rendered.getSpanStart(base))
            assertEquals(expected.indexOf("her")+3, rendered.getSpanEnd(base))
            assertEquals(expected.indexOf("reason"), rendered.getSpanStart(suffix))
            shadowOf(Looper.getMainLooper()).idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(1600,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(350,View.MeasureSpec.EXACTLY))
            host.layout(0,0,1600,350)
            return Bitmap.createBitmap(1600,350,Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.drawColor(Color.rgb(27,48,78))
                host.draw(canvas)
            }
        }
        try {
            val tight = draw("「After her〈Olga Marie〉, the real reason.」")
            val spaced = draw("「After her \u3000〈Olga Marie〉 , the real reason.」")
            val plain = draw("「After her, the real reason.」")
            try {
                File(directory,"history-tight.png").outputStream().use { tight.compress(Bitmap.CompressFormat.PNG,100,it) }
                File(directory,"history-spaced.png").outputStream().use { spaced.compress(Bitmap.CompressFormat.PNG,100,it) }
                assertTrue(tight.pixels().contentEquals(spaced.pixels()), "History pixels differ")
                assertFalse(plain.pixels().contentEquals(spaced.pixels()), "History did not paint ruby")
                File(directory,"history-en.png").outputStream().use { spaced.compress(Bitmap.CompressFormat.PNG,100,it) }
            } finally { tight.recycle();spaced.recycle();plain.recycle() }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `speaker name renders identically at mono size across mono and bilingual scenes`() = withFonts {
        val context = RuntimeEnvironment.getApplication()
        val renderer = OverlayRenderer(context)
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        val box = FgoViewportLayout.regionsForScreen(2340, 1080).nameRender
        val region = ClassifiedRegion(
            TextRegion.NAME_LABEL,
            emptyList(),
            box,
            OcrEngineId.PADDLE_OCR,
            sourcePlateBounds = Rect(box.left + 42, box.top + 8, box.left + 800, box.bottom - 8),
            sourceNameTextBounds = Rect(box.left + 52, box.top + 16, box.left + 320, box.bottom - 16)
        )
        try {
            for ((locale, name) in listOf(
                "zh-Hans" to "阿尔托莉雅·潘德拉贡",
                "zh-Hant" to "阿爾托莉雅·潘德拉貢",
                "en" to "Artoria Pendragon"
            )) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                    typeface = FgoTypefaceProvider.storyTypeface(context, locale)
                }
                val expectedSize = NameRenderGeometry.textSize(locale)
                val monoBitmap = renderer.render(
                    source,
                    listOf(RenderInstruction(region, name, targetLocale = locale, showOriginalText = false, textColor = Color.WHITE)),
                    2340, 1080
                ).copy(Bitmap.Config.ARGB_8888, false)
                val bilingualBitmap = renderer.render(
                    source,
                    listOf(RenderInstruction(region, name, targetLocale = locale, showOriginalText = true, textColor = Color.WHITE)),
                    2340, 1080
                ).copy(Bitmap.Config.ARGB_8888, false)
                try {
                    assertTrue(monoBitmap.pixels().contentEquals(bilingualBitmap.pixels()),
                        "Name pixels should be identical in mono and bilingual for $locale")
                    fun brightInkBounds(bitmap: Bitmap): Rect {
                        val bounds = Rect()
                        for (y in box.top until box.bottom) {
                            for (x in box.left until box.right) {
                                val pixel = bitmap.getPixel(x, y)
                                if (Color.alpha(pixel) > 180 && Color.red(pixel) > 175 && Color.green(pixel) > 175 && Color.blue(pixel) > 175) {
                                    bounds.union(x, y, x + 1, y + 1)
                                }
                            }
                        }
                        return bounds
                    }
                    val actualInk = brightInkBounds(monoBitmap)
                    assertFalse(actualInk.isEmpty, "Missing name ink for $locale")
                    val reference = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
                    try {
                        val refCanvas = Canvas(reference)
                        paint.textSize = expectedSize
                        paint.color = Color.WHITE
                        refCanvas.drawText(name, box.left + 55f, box.top + 60f, paint)
                        val expectedInk = brightInkBounds(reference)
                        assertEquals(expectedInk.width().toFloat(), actualInk.width().toFloat(), 3f,
                            "Name ink width mismatch for $locale at $expectedSize")
                        assertEquals(expectedInk.height().toFloat(), actualInk.height().toFloat(), 3f,
                            "Name ink height mismatch for $locale at $expectedSize")
                    } finally {
                        reference.recycle()
                    }
                } finally {
                    monoBitmap.recycle()
                    bilingualBitmap.recycle()
                }
            }
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    @Test fun `mono name dialogue and choice align to measured native FGO positions across all targets`() = withFonts {
        val context = RuntimeEnvironment.getApplication()
        val renderer = OverlayRenderer(context)
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val vpLeft = regions.viewport.left // 210
        val nameBox = regions.nameRender
        val dlgBox = regions.dialogueRender
        val choiceBox = regions.choiceSlotLayouts.first().single()
        fun whiteInkBounds(bitmap: Bitmap, area: Rect): Rect {
            val out = Rect()
            for (y in area.top until area.bottom) {
                for (x in area.left until area.right) {
                    val p = bitmap.getPixel(x, y)
                    if (Color.alpha(p) > 180 && Color.red(p) > 175 && Color.green(p) > 175 && Color.blue(p) > 175) {
                        out.union(x, y, x + 1, y + 1)
                    }
                }
            }
            return out
        }
        try {
            val nameRegion = ClassifiedRegion(
                TextRegion.NAME_LABEL, emptyList(), nameBox, OcrEngineId.PADDLE_OCR,
                sourcePlateBounds = Rect(nameBox.left + 42, nameBox.top + 8, nameBox.left + 800, nameBox.bottom - 8),
                sourceNameTextBounds = Rect(nameBox.left + 52, nameBox.top + 16, nameBox.left + 320, nameBox.bottom - 16)
            )
            val dlgRegion = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), dlgBox, OcrEngineId.PADDLE_OCR)
            val choiceRegion = ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), choiceBox, OcrEngineId.PADDLE_OCR)
            for ((locale, name, dialogue, choice) in listOf(
                listOf("zh-Hans", "阿尔托莉雅", "这里是我的冥界。\n以及第二冥界。", "那就在这里等待吧"),
                listOf("zh-Hant", "阿爾托莉雅", "這裡是我的冥界。\n以及第二冥界。", "那就在這裡等待吧"),
                listOf("en", "Mash", "This is my Underworld.\nAnd the second Underworld.", "Going down to wait here")
            )) {
                val rendered = renderer.render(
                    source,
                    listOf(
                        RenderInstruction(nameRegion, name, targetLocale = locale, textColor = Color.WHITE),
                        RenderInstruction(dlgRegion, dialogue, targetLocale = locale, textColor = Color.WHITE),
                        RenderInstruction(choiceRegion, choice, targetLocale = locale, textColor = Color.WHITE)
                    ),
                    2340, 1080
                )
                val nameInk = whiteInkBounds(rendered, nameBox)
                assertEquals(58.5f, (nameInk.left - vpLeft).toFloat(), 3f, "$locale name left x")
                assertEquals(760f, nameInk.top.toFloat(), 3.5f, "$locale name top y")

                val dlgL1 = whiteInkBounds(rendered, Rect(dlgBox.left, 870, dlgBox.right, 945))
                val dlgL2 = whiteInkBounds(rendered, Rect(dlgBox.left, 955, dlgBox.right, 1035))
                assertEquals(138.6f, (dlgL1.left - vpLeft).toFloat(), 3f, "$locale dialogue left x")
                assertEquals(878.6f, dlgL1.top.toFloat(), 3.5f, "$locale dialogue L1 top y")
                assertEquals(965.6f, dlgL2.top.toFloat(), 4f, "$locale dialogue L2 top y")
                val pitch = (dlgL2.top - dlgL1.top).toFloat()
                assertEquals(87.0f, pitch, 3f, "$locale dialogue pitch")

                val choiceInk = whiteInkBounds(rendered, choiceBox)
                assertEquals(960f, (choiceInk.exactCenterX() - vpLeft), 3f, "$locale choice center x")
                assertTrue(choiceInk.top in 386..395, "$locale choice top=${choiceInk.top}")
                assertTrue(choiceInk.bottom in 430..446, "$locale choice bottom=${choiceInk.bottom}")
            }
            // English speaker names with and without descenders must share the exact same cap top.
            val mashInk = whiteInkBounds(
                renderer.render(source, listOf(RenderInstruction(nameRegion, "Mash", targetLocale = "en", textColor = Color.WHITE)), 2340, 1080),
                nameBox
            )
            val gilInk = whiteInkBounds(
                renderer.render(source, listOf(RenderInstruction(nameRegion, "Gilgamesh", targetLocale = "en", textColor = Color.WHITE)), 2340, 1080),
                nameBox
            )
            assertEquals(mashInk.top, gilInk.top, "EN name cap top must not shift on descenders")
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    @Test fun `bilingual choice keeps consistent vertical alignment and compact gap across languages`() = withFonts {
        val context = RuntimeEnvironment.getApplication()
        val renderer = OverlayRenderer(context)
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        val slot = FgoViewportLayout.regionsForScreen(2340, 1080).choiceSlotLayouts.first().single()
        val plate = ChoicePlateGeometry.overlayFill(RectF(slot), 2340, 1080)
        val region = ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), slot, OcrEngineId.PADDLE_OCR)
        try {
            val gaps = mutableMapOf<String, Int>()
            for ((label, locale, text) in listOf(
                Triple("cn", "zh-Hans", "星见台就在前方。"),
                Triple("td", "zh-Hant", "星見臺就在前方。"),
                Triple("en-no-desc", "en", "The Observatory is ahead."),
                Triple("en-desc", "en", "Going down to wait here.")
            )) {
                val rendered = renderer.render(
                    source,
                    listOf(RenderInstruction(region, text, "星見台に進もう。", targetLocale = locale, showOriginalText = true, textColor = Color.WHITE)),
                    2340, 1080
                )
                val body = Rect()
                val original = Rect()
                for (y in plate.top.toInt() until plate.bottom.toInt()) {
                    for (x in plate.left.toInt() until plate.right.toInt()) {
                        val p = rendered.getPixel(x, y)
                        val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                        if (Color.alpha(p) > 180 && r >= 175 && g >= 175 && b >= 175) body.union(x, y, x + 1, y + 1)
                        if (Color.alpha(p) > 180 && r < 100 && g >= 160 && b >= 160) original.union(x, y, x + 1, y + 1)
                    }
                }
                assertFalse(body.isEmpty, label)
                assertFalse(original.isEmpty, label)
                val gap = original.top - body.bottom
                gaps[label] = gap
                // No more 20px chasm on English without descenders; body stays comfortably below plate top and JP above plate bottom.
                assertTrue(gap in 2..16, "$label gap=$gap (body=$body, orig=$original)")
                assertTrue(body.top - plate.top in 18f..30f, "$label topMargin=${body.top - plate.top}")
                assertTrue(plate.bottom - original.bottom in 8f..25f, "$label bottomMargin=${plate.bottom - original.bottom}")
            }
            // English with and without descenders share the same top baseline (measured via shared Hg probe).
            assertTrue(kotlin.math.abs(gaps.getValue("cn") - gaps.getValue("td")) <= 2, "CN/TD gap parity: $gaps")
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    @Test fun `bilingual dialogue keeps Japanese fixed at 31px across all dialogue sizes and scales small English`() = withFonts {
        val context = RuntimeEnvironment.getApplication()
        val renderer = OverlayRenderer(context)
        val source = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        val bounds = FgoViewportLayout.regionsForScreen(2340, 1080).dialogueRender
        val region = ClassifiedRegion(TextRegion.DIALOGUE_BOX, emptyList(), bounds, OcrEngineId.PADDLE_OCR)
        val japanese = "星見台に進もう。"
        val jpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = FgoTypefaceProvider.japaneseOriginalTypeface(context)
            textLocale = Locale.JAPAN
            textSize = 31f
        }
        val expectedJpAdvance = jpPaint.getRunAdvance(japanese, 0, japanese.length, 0, japanese.length, false, japanese.length)
        val enPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = FgoTypefaceProvider.storyTypeface(context, "en")
            textSize = 61f * DialogueSize.SMALL.scale
        }
        try {
            for ((locale, text) in listOf("zh-Hans" to "出发吧。", "zh-Hant" to "出發吧。", "en" to "Let's go ahead.")) {
                for (size in DialogueSize.entries) {
                    val input = RenderInstruction(region, text, japanese, targetLocale = locale, showOriginalText = true, dialogueSize = size)
                    renderer.prepareDialoguePlayback(source, listOf(input), DialoguePlaybackSettings(DialogueTextSpeed.NORMAL, 1)).use { frame ->
                        val panel = frame.panels.single()
                        val origRow = panel.originalRows.single()
                        assertEquals(expectedJpAdvance, origRow.advances.last(), 0.1f, "$locale/$size JP must stay fixed at 31px")
                        if (locale == "en" && size == DialogueSize.SMALL) {
                            val bodyRow = panel.rows.single()
                            val expectedEnSmall = enPaint.getRunAdvance(bodyRow.text, 0, bodyRow.text.length, 0, bodyRow.text.length, false, bodyRow.text.length)
                            assertEquals(expectedEnSmall, bodyRow.advances.last(), 0.1f, "Small bilingual EN must use 61 * 0.70")
                        }
                    }
                }
            }
        } finally {
            renderer.releaseBuffers()
            source.recycle()
        }
    }

    @Test fun `last ruby glyph centers over last base glyph across dialogue choices preview and history`() = withFonts {
        val context = RuntimeEnvironment.getApplication()
        val bounds = RectF(0f, 0f, 1600f, 300f)
        for ((locale, sample, lastBaseChar, lastReadingChar) in listOf(
            listOf("zh-Hant", "我們回到觀星臺〈迦勒底〉吧。", "臺", "底"),
            listOf("zh-Hans", "我们回到观星台〈迦勒底〉吧。", "台", "底"),
            listOf("zh-Hant", "前輩，今天的午餐〈Lunch〉就由我來請。", "餐", "h"),
            listOf("en", "a Servant's familiar〈Servant〉 indeed.", "r", "t")
        )) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                typeface = FgoTypefaceProvider.storyTypeface(context, locale)
                textSize = 52f
            }
            val parsed = RubyRenderText.parse(sample)
            val annotation = parsed.annotations.single()
            assertEquals(lastBaseChar, parsed.body.substring(annotation.end - lastBaseChar.length, annotation.end), sample)
            assertTrue(annotation.reading.endsWith(lastReadingChar), sample)

            val x = 120f
            val baseline = 200f
            val planned = assertNotNull(RubyTextPainter.planExact(paint, parsed, x, baseline, bounds, 0f, paint.textSize * RubyTextPainter.GAP_RATIO), sample)
            val choice = assertNotNull(RubyTextPainter.planChoice(paint, parsed, x, baseline, bounds, paint.textSize * RubyTextPainter.GAP_RATIO), sample)
            assertEquals(planned.single().x, choice.single().x, 0.01f, "dialogue and choice share placement: $sample")

            val lastBaseStart = annotation.end - lastBaseChar.length
            val lastBaseInk = Rect()
            paint.getTextBounds(parsed.body, lastBaseStart, annotation.end, lastBaseInk)
            val lastBaseLeft = x + paint.getRunAdvance(parsed.body, 0, parsed.body.length, 0, parsed.body.length, false, lastBaseStart)
            val lastBaseCenter = lastBaseLeft + (lastBaseInk.left + lastBaseInk.right) / 2f
            val baseRightEdge = lastBaseLeft + lastBaseInk.right

            val rubyPaint = Paint(paint).apply { textSize = planned.single().textSize }
            val lastRubyStart = annotation.reading.length - lastReadingChar.length
            val lastRubyInk = Rect()
            rubyPaint.getTextBounds(annotation.reading, lastRubyStart, annotation.reading.length, lastRubyInk)
            val lastRubyLeft = planned.single().x + rubyPaint.getRunAdvance(annotation.reading, 0, annotation.reading.length,
                0, annotation.reading.length, false, lastRubyStart)
            val lastRubyCenter = lastRubyLeft + (lastRubyInk.left + lastRubyInk.right) / 2f

            assertEquals(lastBaseCenter, lastRubyCenter, 1.5f, "last ruby glyph should center on last base glyph: $sample")
            assertTrue(planned.single().right <= baseRightEdge + 0.01f, "ruby must never exceed base right edge: $sample")

            // History / direct drawAnnotations path must match planned placement visually.
            val plannedBmp = Bitmap.createBitmap(1600, 300, Bitmap.Config.ARGB_8888)
            val directBmp = Bitmap.createBitmap(1600, 300, Bitmap.Config.ARGB_8888)
            try {
                RubyTextPainter.drawPlanned(Canvas(plannedBmp), paint, planned, Color.WHITE, 0f)
                RubyTextPainter.drawAnnotations(Canvas(directBmp), paint, parsed, x, baseline, Color.WHITE, bounds, 0f, 0f)
                assertTrue(plannedBmp.pixels().contentEquals(directBmp.pixels()), "history drawAnnotations must match planExact: $sample")
            } finally {
                plannedBmp.recycle()
                directBmp.recycle()
            }
        }
    }

    private inline fun withFonts(block: () -> Unit) {
        val originals = listOf("cachedSimplifiedTypeface" to "FgoStory.otf", "cachedTraditionalTypeface" to "FgoStory_td.otf",
            "cachedEnglishTypeface" to "FgoStory_en.ttf").map { (name, file) ->
            val field = FgoTypefaceProvider::class.java.getDeclaredField(name).apply { isAccessible=true }
            val old = field.get(null)
            field.set(null, Typeface.createFromFile(File(root,"app/src/main/assets/fonts/$file")))
            field to old
        }
        try { block() } finally { originals.forEach { (field,old) -> field.set(null,old) } }
    }
    private fun Bitmap.pixels() = IntArray(width*height).also { getPixels(it,0,width,0,0,width,height) }
}
