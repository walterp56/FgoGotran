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
            assertEquals(bounds, choice.hitBounds)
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

    private inline fun withFonts(block: () -> Unit) {
        val originals = listOf("cachedSimplifiedTypeface" to "FgoStory.ttf", "cachedTraditionalTypeface" to "FgoStory_td.otf",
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
