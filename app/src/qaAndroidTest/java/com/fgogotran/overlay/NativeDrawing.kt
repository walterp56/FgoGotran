package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import com.fgogotran.accessibility.FgoAccessibilityService
import com.fgogotran.ocr.OcrEngineId
import com.fgogotran.ocr.OcrTextLine
import com.fgogotran.storylibrary.DialogueSize
import com.fgogotran.text.EmphasisRange
import com.fgogotran.translation.TranslationPunctuationNormalizer
import com.fgogotran.util.framePixels
import java.io.File
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
internal class NativeDrawing(private val service: FgoAccessibilityService) {
    private val detector = BackgroundDetector()
    private val canvas = RealScreenCanvas()
    private val renderer = OverlayRenderer(service)
    init {
        canvas.faces = mapOf("zh-Hant" to "FgoStory_td.otf", "zh-Hans" to "FgoStory.ttf",
            "en" to "FgoStory_en.ttf").mapKeys { FgoTypefaceProvider.storyTypeface(service, it.key) }
        OverlayRenderer::class.java.getDeclaredField("reusableCanvas").apply {
            isAccessible = true
            set(renderer, canvas)
        }
    }
    fun release() = renderer.releaseBuffers()
    fun measure(image: Bitmap, case: JSONObject, folder: File, index: Int): JSONObject {
        val row = JSONObject().put("id", case.getString("id")).put("renders", JSONArray())
        val start = System.nanoTime()
        detect(image, row)
        row.put("detectionMs", (System.nanoTime() - start) / 1_000_000.0)
        if (case.getJSONArray("regions").length() > 0) {
            renderCases(renderer, image, case, row.getJSONArray("renders"), folder, index)
        }
        return row
    }

    private fun method(name: String, vararg types: Class<*>) =
        FgoAccessibilityService::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }

    private val expand by lazy { method("shouldExpandChoiceSearch", List::class.java, Rect::class.java) }
    private val filter by lazy { method("filterChoiceBounds", List::class.java, Rect::class.java) }
    private val namePlate by lazy { method("detectNamePlate", Bitmap::class.java, Rect::class.java) }
    private val sample by lazy { method("renderTextColorForRegion", Bitmap::class.java, ClassifiedRegion::class.java) }

    private fun diagnostic(e: Exception): String {
        val cause = e.cause ?: e
        return "${cause.javaClass.simpleName} at ${cause.stackTrace.firstOrNull()}"
    }

    private fun Rect.json() = JSONArray(listOf(left, top, right, bottom))

    // Mirror the session-bound service's orchestration while using its expansion and
    // artifact filters directly. Never search the sixth slot until five are present.
    private fun detect(image: Bitmap, out: JSONObject) {
        val regions = FgoViewportLayout.regionsForScreen(image.width, image.height)
        val search = regions.choiceSearch
        val pixels = image.framePixels()
        val marker = detector.dialogueCompleteMarkerReport(image, regions.dialogueComplete, pixels)
        val plate = namePlate.invoke(service, image, regions.name) as Rect?
        out.put("diamond", marker.shapeVisible).put("diamondEvidence", marker.evidence)
            .put("namePlate", plate?.json() ?: JSONObject.NULL)
        var raw = if (image.width > image.height) detector.detectChoiceButtons(image, search, pixels) else emptyList()
        if (expand.invoke(service, raw, search) as Boolean) {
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
        @Suppress("UNCHECKED_CAST")
        val filtered = filter.invoke(service, raw, search) as List<Rect>
        val buttons = detector.snapChoiceButtonsToFixedSlots(image, filtered, regions.choiceSlotLayouts, pixels)
        out.put("raw", raw.joinToString { it.flattenToString() })
            .put("boxes", JSONArray(buttons.map { it.json() })).put("count", buttons.size)
    }

    private fun renderCases(
        renderer: OverlayRenderer, source: Bitmap, case: JSONObject, renders: JSONArray, folder: File, index: Int
    ) {
        val regions = case.getJSONArray("regions")
        val labels = List(regions.length()) { regions.getJSONObject(it) }
        val sizes = linkedSetOf(DialogueSize.NORMAL)
        if (labels.any { it.getString("id") == "dialogue" }) {
            case.optJSONArray("sizes")?.let { values ->
                for (i in 0 until values.length()) sizes.add(DialogueSize.valueOf(values.getString(i)))
            }
        }
        val resolutions = linkedSetOf(source.width to source.height)
        case.optJSONArray("resolutions")?.let { values ->
            for (i in 0 until values.length()) {
                val pair = values.getJSONArray(i)
                resolutions.add(pair.getInt(0) to pair.getInt(1))
            }
        }
        for ((width, height) in resolutions) {
            require(width in 320..4096 && height in 180..2400 && width >= height)
            val image = remap(source, width, height)
            try {
                val layout = FgoViewportLayout.regionsForScreen(width, height)
                val plate = namePlate.invoke(service, image, layout.name) as Rect?
                val base = labels.map { label ->
                    val id = label.getString("id")
                    val text = label.getString("text")
                    // Sample glyph colours at fixed text bounds, not the complete search zone.
                    val spans = label.getJSONArray("lines")
                    val lines = List(spans.length()) { i ->
                        val span = spans.getJSONObject(i)
                        OcrTextLine(span.getString("text"), scaledBounds(span.getJSONArray("box"), source, layout), 1f)
                    }
                    val region = when (id) {
                        "name" -> ClassifiedRegion(TextRegion.NAME_LABEL, lines, layout.nameRender,
                            OcrEngineId.PADDLE_OCR, plate, lines.single().boundingBox)
                        "dialogue" -> ClassifiedRegion(TextRegion.DIALOGUE_BOX, lines, layout.dialogueRender,
                            OcrEngineId.PADDLE_OCR)
                        else -> {
                            require(id.startsWith("choice"))
                            val slots = layout.choiceSlotLayouts.single { it.size == case.getInt("count") }
                            ClassifiedRegion(TextRegion.CHOICE_BUTTON, lines,
                                slots[id.removePrefix("choice").toInt() - 1], OcrEngineId.PADDLE_OCR)
                        }
                    }
                    RenderInstruction(region, "", text, textColor = sample.invoke(service, image, region) as Int?)
                }
                for (size in sizes) for (locale in listOf("zh-Hant", "zh-Hans", "en")) {
                    for (bilingual in listOf(false, true)) {
                        val variant = buildString {
                            append(locale)
                            append(if (bilingual) "-bilingual" else "-mono")
                            if (size != DialogueSize.NORMAL) append("-${size.name.lowercase()}")
                            if (image !== source) append("-${width}x$height")
                        }
                        val path = "renders/$index-$variant.png"
                        val item = JSONObject().put("variant", variant).put("path", path)
                            .put("width", width).put("height", height)
                        renders.put(item)
                        try {
                            val instructions = base.mapIndexed { i, instruction ->
                                val translated = labels[i].getJSONObject("translations").getString(locale)
                                require(translated.isNotBlank())
                                val ranges = labels[i].optJSONArray("emphasis") ?: JSONArray()
                                val emphasis = List(ranges.length()) { j ->
                                    val pair = ranges.getJSONArray(j)
                                    val start = pair.getInt(0)
                                    val end = pair.getInt(1)
                                    require(start >= 0 && end in (start + 1)..translated.length)
                                    EmphasisRange(start, end)
                                }
                                instruction.copy(translatedText = translated, targetLocale = locale,
                                    showOriginalText = bilingual, dialogueSize = size, emphasisRanges = emphasis)
                            }
                            draw(renderer, image, instructions, item, File(folder, path))
                        } catch (e: Exception) {
                            item.put("error", diagnostic(e))
                        }
                    }
                }
            } finally {
                if (image !== source) image.recycle()
            }
        }
    }

    private fun remap(source: Bitmap, width: Int, height: Int): Bitmap {
        if (width == source.width && height == source.height) return source
        val from = FgoViewportLayout.viewportForScreen(source.width, source.height)
        val to = FgoViewportLayout.viewportForScreen(width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            density = Bitmap.DENSITY_NONE
            Canvas(this).drawBitmap(source, from, to, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        }
    }

    private fun scaledBounds(box: JSONArray, source: Bitmap, layout: FgoScreenRegions): Rect {
        val from = FgoViewportLayout.viewportForScreen(source.width, source.height)
        val to = layout.viewport
        fun x(i: Int) = to.left + ((box.getInt(i) - from.left) * to.width().toFloat() / from.width()).roundToInt()
        fun y(i: Int) = to.top + ((box.getInt(i) - from.top) * to.height().toFloat() / from.height()).roundToInt()
        return Rect(x(0), y(1), x(2), y(3)).also { require(!it.isEmpty) }
    }

    private fun draw(
        renderer: OverlayRenderer, image: Bitmap, instructions: List<RenderInstruction>, item: JSONObject, file: File
    ) {
        val started = System.nanoTime()
        val dialogue = mutableListOf<Rect>()
        canvas.resetDraws()
        val result = renderer.renderWithChoices(image, instructions, dialogue)
        item.put("renderMs", (System.nanoTime() - started) / 1_000_000.0)
        if (instructions.any { it.showOriginalText }) canvas.observeBilingualChoices(result.choices)
        item.put("draws", canvas.draws)
        val regions = JSONArray()
        item.put("regions", regions)
        var choiceIndex = 0
        val errors = mutableListOf<String>()
        for (instruction in instructions) {
            val kind = instruction.region.region
            val bounds = when (kind) {
                TextRegion.CHOICE_BUTTON -> result.choices.getOrNull(choiceIndex++)?.paintBounds
                TextRegion.DIALOGUE_BOX -> dialogue.singleOrNull()
                TextRegion.NAME_LABEL -> instruction.region.boundingBox
            }
            val info = JSONObject().put("kind", kind.name).put("box", bounds?.json() ?: JSONObject.NULL)
                .put("color", instruction.textColor?.let { "#%06X".format(it and 0xffffff) } ?: "default")
            regions.put(info)
            if (bounds == null || bounds.isEmpty || !Rect(0, 0, image.width, image.height).contains(bounds)) {
                errors.add("$kind missing or out of bounds")
                continue
            }
            val ink = RealScreenInk.measure(result.bitmap, bounds, instruction.textColor ?: 0xffdadada.toInt())
            info.put("ink", ink)
            // The renderer normalizes punctuation before wrapping, and paints ruby
            // readings after the base text. Do not compare against an ellipsized plan.
            val translated = RubyRenderText.parse(instruction.translatedText)
            val body = if (kind == TextRegion.NAME_LABEL) translated.body else
                TranslationPunctuationNormalizer.normalize(translated.body, instruction.targetLocale)
            val expected = body + translated.annotations.joinToString("") { it.reading }
            info.put("translationComplete", canvas.matches(bounds, info.getString("color"), expected))
            if (instruction.showOriginalText && kind != TextRegion.NAME_LABEL) {
                info.put("originalComplete", canvas.matches(bounds, "#50EBEB", instruction.sourceText))
            }
            if (ink.getInt("pixels") == 0) errors.add("$kind has no translated ink")
            if (instruction.showOriginalText && kind != TextRegion.NAME_LABEL && ink.getInt("cyan") == 0) {
                errors.add("$kind has no original ink")
            }
        }
        if (errors.isNotEmpty()) item.put("error", errors.joinToString())
        file.outputStream().buffered().use { check(result.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

}
