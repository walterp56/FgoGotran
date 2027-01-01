package com.fgogotran.overlay

import com.fgogotran.text.EmphasisRange
import com.fgogotran.text.EmphasisText
import android.content.Context
import android.graphics.*
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.ocr.OcrTextLine
import com.fgogotran.storylibrary.DialogueSize
import com.fgogotran.translation.FgoDialogueSymbols
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor

/**
 * Instruction to render translated text into one screen region.
 * @property translatedText the Chinese text to render
 */
data class RenderInstruction(
    val region: ClassifiedRegion,
    val translatedText: String,
    val sourceText: String = "",
    val textColor: Int? = null,
    val wideTextSpacing: Boolean = false,
    val targetLocale: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
    val showOriginalText: Boolean = false,
    val emphasisRanges: List<EmphasisRange> = emptyList(),
    val showAnnotations: Boolean = true,
    /** Render size of the chapter-pack line; only the dialogue box follows it. */
    val dialogueSize: DialogueSize = DialogueSize.NORMAL
)

/**
 * Renders translated Chinese text onto a transparent overlay bitmap.
 *
 * ## Rendering process (per region)
 * 1. **Cover** the fixed FGO text surface with its matching UI color
 * 2. **Wrap** translated text into the available fixed layout width
 * 3. **Render** the Chinese text with FGO-like sizing, position, and shadow
 *
 * ## Shadow technique
 * Each text character is drawn twice:
 * - First pass: dark shadow offset by 2 reference pixels, scaled with the FGO viewport
 * - Second pass: the actual text color on top
 * This works with light OR dark backgrounds without needing to detect background brightness.
 *
 * ## Font
 * Uses the configured FGO story font asset if present, then falls back to the bundled CJK font.
 */
@Singleton
class OverlayRenderer @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private var typeface: Typeface? = null
    private var reusableBitmap: Bitmap? = null
    private val reusableCanvas = Canvas()
    private var reusableChoiceText: Bitmap? = null

    /** The plate's own field texture, so a cleared plate keeps the game's look. */
    private val choicePlateField: Bitmap? by lazy {
        BitmapFactory.decodeResource(context.resources, R.drawable.choice_plate_field)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val dialogueClearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DIALOGUE_BACKGROUND
        style = Paint.Style.FILL
    }
    private val nameClearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = NAME_BACKGROUND
        style = Paint.Style.FILL
    }
    private val choiceClearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CHOICE_BACKGROUND
        style = Paint.Style.FILL
    }

    companion object {
        private val DIALOGUE_BACKGROUND = Color.rgb(27, 48, 78)
        private val NAME_BACKGROUND = Color.rgb(36, 84, 132)
        private val CHOICE_BACKGROUND = Color.rgb(0, 0, 0)

        /**
         * FGO's story ink, used when the colour sampler could not measure the line.
         *
         * Each story line is a 247 -> 188 vertical gradient in the game; dialogue, names and
         * choice plates share it, with a mean of 218.
         */
        private val FGO_TEXT_COLOR = Color.rgb(218, 218, 218)
        private val ORIGINAL_TEXT_COLOR = Color.rgb(80, 235, 235)
        private const val CHOICE_REFERENCE_WIDTH = 1470f
        private const val CHOICE_REFERENCE_HEIGHT = 135f
        private const val CHOICE_MIN_WIDTH_RATIO = 0.78f
        private const val CHOICE_MAX_WIDTH_RATIO = 1.08f
        private const val CHOICE_CLEAR_RADIUS = 10f
        private const val DIALOGUE_MAX_LINES = 2
        private const val DIALOGUE_TEXT_LEFT_INSET = DialogueReferenceGeometry.TEXT_LEFT_INSET
        private const val DIALOGUE_TEXT_RIGHT_INSET = DialogueReferenceGeometry.TEXT_RIGHT_INSET
        private const val BILINGUAL_DIALOGUE_TEXT_TOP_INSET = 24f
        private const val BILINGUAL_DIALOGUE_TEXT_BOTTOM_INSET = 0f
        private const val SOURCE_BOUNDS_RUBY_MAX_CHARS = 14
        private const val SOURCE_BOUNDS_RUBY_HEIGHT_RATIO = 0.72f
        private const val BILINGUAL_ENGLISH_TEXT_SIZE = 53f
        private const val BILINGUAL_NORMAL_DIALOGUE_TEXT_SIZE = 47f
        private const val BILINGUAL_COMPACT_DIALOGUE_TEXT_SIZE = 46f
        private const val BILINGUAL_NORMAL_DIALOGUE_ORIGINAL_SIZE = 31f
        private const val BILINGUAL_LARGE_DIALOGUE_FIT_START = 50f
        private const val BILINGUAL_CHOICE_TEXT_SIZE = 47f
        private const val BILINGUAL_CHOICE_ORIGINAL_SIZE = 31f
        private const val BILINGUAL_ORIGINAL_MAX_TEXT_SIZE = 31f
        private const val NAME_TEXT_LEFT_INSET = 55f
        private const val NAME_PLATE_LEFT_INSET = 42f
        private const val NAME_TEXT_TOP_INSET = 8f
        private const val NAME_TEXT_BOTTOM_INSET = 6f
        private const val NAME_TEXT_BASELINE_OFFSET = 12f
        private const val NAME_TEXT_RIGHT_INSET = 10f
        private const val NAME_SOURCE_COVER_PAD = 6f
        private const val DIALOGUE_TEXT_SIZE = 53f
        private const val DIALOGUE_TEXT_SIZE_EN = 61f
        private const val CHOICE_TEXT_SIZE = 53f
        private const val CHOICE_TEXT_SIZE_EN = 61f
        private const val CHOICE_TEXT_MIN_SIZE = 29f
        private const val WIDE_RENDER_SPACE = "\u3000"

        // Whole pixels leave room for rounded glyph bounds in compact four-row layouts.
        internal fun bilingualTranslationPreferredSize(
            dialogueSize: DialogueSize,
            scale: Float,
            targetLocale: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
        ): Float {
            val english = VisualTextMetrics.isEnglishTarget(targetLocale)
            return when {
                dialogueSize != DialogueSize.NORMAL ->
                    (if (english) DIALOGUE_TEXT_SIZE_EN else DIALOGUE_TEXT_SIZE) * dialogueSize.scale * scale
                english -> floor(BILINGUAL_ENGLISH_TEXT_SIZE * scale)
                scale < 1f -> floor(BILINGUAL_COMPACT_DIALOGUE_TEXT_SIZE * scale)
                else -> floor(BILINGUAL_NORMAL_DIALOGUE_TEXT_SIZE * scale)
            }
        }

        internal fun bilingualOriginalPreferredSize(dialogueSize: DialogueSize, scale: Float): Float =
            floor(BILINGUAL_NORMAL_DIALOGUE_ORIGINAL_SIZE * scale)

        private val WIDE_RENDER_CONNECTORS = listOf(
            "\u4EE5\u53CA", "\u8FD8\u6709", "\u6216\u8005", "\u4F46\u662F",
            "\u56E0\u6B64", "\u6240\u4EE5", "\u4E0D\u8FC7", "\u7136\u540E",
            "\u7684", "\u4E4B", "\u4E0E", "\u548C", "\u53CA", "\u5E76",
            "\u800C", "\u6216", "\u4F46", "\u4E5F", "\u662F"
        )
    }

    /** Shadow offset in pixels at the marked 1080px reference height. */
    private val shadowOffset = 2f

    private val tag = "OverlayRenderer"

    init {
        typeface = FgoTypefaceProvider.storyTypeface(context)
        textPaint.typeface = typeface ?: Typeface.DEFAULT
    }

    /**
     * Renders all [instructions] onto a transparent bitmap matching [bitmap].
     *
     * @param bitmap the original screenshot (not modified — we work on a copy)
     * @param instructions one per classified region
     * @param screenWidth screen width (unused currently, kept for future positioning)
     * @param screenHeight screen height (unused currently)
     * @return a reusable bitmap with Chinese text rendered over cleared JP regions
     */
    fun render(
        bitmap: Bitmap,
        instructions: List<RenderInstruction>,
        screenWidth: Int,
        screenHeight: Int
    ): Bitmap = renderInternal(bitmap, instructions, null)

    internal fun renderWithChoices(
        bitmap: Bitmap, instructions: List<RenderInstruction>, dialogueBounds: MutableList<Rect>? = null
    ): ChoiceRenderResult {
        val choices = mutableListOf<ChoiceRenderRegion>()
        return ChoiceRenderResult(renderInternal(bitmap, instructions, null, choices, dialogueBounds), choices)
    }

    /** Owns its final bitmap and small dialogue patches; no mutable renderer buffer escapes. */
    internal fun prepareDialoguePlayback(
        bitmap: Bitmap, instructions: List<RenderInstruction>, settings: DialoguePlaybackSettings
    ): DialoguePlaybackFrame {
        val panels = mutableListOf<DialoguePlaybackFrame.Panel>()
        val choices = mutableListOf<ChoiceRenderRegion>()
        var owned: Bitmap? = null
        try {
            val rendered = renderInternal(bitmap, instructions, panels, choices)
            owned = checkNotNull(rendered.copy(Bitmap.Config.ARGB_8888, false))
            return DialoguePlaybackFrame(owned, panels,
                instructions.filter { it.region.region != TextRegion.DIALOGUE_BOX }
                    .map { Rect(it.region.boundingBox) }, settings, choices)
        } catch (error: Throwable) {
            owned?.takeUnless { it.isRecycled }?.recycle()
            panels.forEach(DialoguePlaybackFrame::releasePanel)
            throw error
        }
    }

    private fun renderInternal(
        bitmap: Bitmap, instructions: List<RenderInstruction>, panels: MutableList<DialoguePlaybackFrame.Panel>?,
        choices: MutableList<ChoiceRenderRegion>? = null,
        dialogueBounds: MutableList<Rect>? = null
    ): Bitmap {
        FgoLogger.info(tag, "Rendering ${instructions.size} instructions onto ${bitmap.width}x${bitmap.height}")

        val result = obtainReusableBitmap(bitmap.width, bitmap.height)
        result.eraseColor(Color.TRANSPARENT)
        reusableCanvas.setBitmap(result)
        textPaint.apply {
            typeface = this@OverlayRenderer.typeface ?: Typeface.DEFAULT
            textAlign = Paint.Align.LEFT
            isFakeBoldText = false
            isSubpixelText = true
            isLinearText = true
            clearShadowLayer()
        }

        for (originalInstruction in instructions) {
            val annotated = EmphasisText.encode(originalInstruction.translatedText, originalInstruction.emphasisRanges)
            val instruction = originalInstruction.copy(translatedText = RubyRenderText.forDisplay(annotated,
                originalInstruction.showAnnotations))
            textPaint.typeface = FgoTypefaceProvider.storyTypeface(context, instruction.targetLocale)
            when (instruction.region.region) {
                TextRegion.DIALOGUE_BOX -> renderDialogueBox(bitmap, reusableCanvas, textPaint, instruction, panels, dialogueBounds)
                TextRegion.NAME_LABEL -> renderNameLabel(bitmap, reusableCanvas, textPaint, instruction)
                TextRegion.CHOICE_BUTTON -> renderChoiceButton(reusableCanvas, textPaint, instruction, choices)
            }
        }

        return result
    }

    fun renderedDialogueText(
        instruction: RenderInstruction,
        screenWidth: Int,
        screenHeight: Int
    ): String {
        // History retains the annotations even when the current display preference hides them.
        if (instruction.region.region != TextRegion.DIALOGUE_BOX) {
            return instruction.translatedText.trim()
        }
        val historyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = FgoTypefaceProvider.storyTypeface(context, instruction.targetLocale)
            textAlign = Paint.Align.LEFT
            isSubpixelText = true
            isLinearText = true
        }
        val scale = screenScale(screenWidth, screenHeight)
        return layoutDialogueText(instruction, historyPaint, scale)
            ?.lines?.joinToString("\n")?.trim() ?: instruction.translatedText.trim()
    }

    private fun obtainReusableBitmap(width: Int, height: Int): Bitmap {
        val current = reusableBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        reusableBitmap?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            reusableBitmap = it
            FgoLogger.info(tag, "Allocated reusable overlay bitmap: ${width}x$height")
        }
    }

    /** Used by the independent settings preview renderer, never the production renderer. */
    internal fun releaseBuffers() {
        reusableCanvas.setBitmap(null)
        reusableBitmap?.takeUnless { it.isRecycled }?.recycle()
        reusableBitmap = null
        reusableChoiceText?.recycle()
        reusableChoiceText = null
    }

    /**
     * Renders the dialogue box: clears the area, then paints multi-line CN text.
     */
    private fun renderDialogueBox(
        source: Bitmap,
        canvas: Canvas,
        paint: Paint,
        instruction: RenderInstruction,
        panels: MutableList<DialoguePlaybackFrame.Panel>? = null,
        dialogueBounds: MutableList<Rect>? = null
    ) {
        if (instruction.shouldRenderOriginalText()) {
            renderBilingualDialogueBox(source, canvas, paint, instruction, panels, dialogueBounds)
            return
        }

        val scale = screenScale(canvas)
        val textColor = instruction.textColor ?: FGO_TEXT_COLOR
        paint.color = textColor
        val layout = layoutDialogueText(instruction, paint, scale) ?: return
        // Add upper background/clip headroom after fitting so fonts, wrapping and baselines
        // remain exactly those of the existing single-language row plan.
        val panelBox = RectF(instruction.region.boundingBox)
        val clearBox = DialogueRenderGeometry.withUpperHeadroom(layout.clearBox.toDialogueRect(),
            panelBox.toDialogueRect(), scale).toRectF()
        val candidateDrawBox = StoryBackgroundStyle.dialogueDrawBox(clearBox, panelBox, scale)
        val viewport = FgoViewportLayout.viewportForScreen(canvas.width, canvas.height)
        val backgroundStyle = StoryBackgroundStyle.sampleDialogue(
            source, candidateDrawBox, panelBox, viewport.top.toFloat(), scale, viewport.left.toFloat()
        )
        val drawBox: RectF
        val opaqueCore: RectF
        if (backgroundStyle is StoryBackgroundStyle.Dialogue.Adaptive) {
            drawBox = candidateDrawBox
            opaqueCore = clearBox
        } else {
            drawBox = clearBox
            opaqueCore = clearBox
        }
        FgoLogger.debug(
            tag,
            "Dialogue render lines: count=${layout.lines.size}, " +
                "widths=${layout.lines.map { paint.measureRenderText(it).toInt() }}, " +
                "maxWidth=${layout.textArea.width().toInt()}, textSize=${paint.textSize}, " +
                "lines=${layout.lines.joinToString(" ⏎ ")}"
        )
        FgoLogger.debug(
            tag,
            "Dialogue render anchor: left=${drawBox.left.toInt()}, top=${drawBox.top.toInt()}, " +
                "right=${drawBox.right.toInt()}, bottom=${drawBox.bottom.toInt()}, " +
                "textLeft=${layout.textArea.left.toInt()}, textTop=${layout.textArea.top.toInt()}"
        )
        StoryBackgroundStyle.drawDialogueBackground(
            canvas, drawBox, opaqueCore, backgroundStyle, dialogueClearPaint, 12f * scale
        )

        val textArea = layout.textArea
        canvas.save()
        canvas.clipRect(drawBox)
        drawPlannedDialogueRows(canvas, paint, layout.plannedRows, textArea.left, textColor, layout.drawingScale)
        canvas.restore()
        dialogueBounds?.add(Rect().also(drawBox::roundOut))
        panels?.add(captureDialoguePlayback(drawBox, opaqueCore, backgroundStyle, instruction.region.boundingBox,
            layout.plannedRows, textArea.left, textColor, layout.drawingScale, paint, 12f * scale))
    }

    private data class DialogueTextLayout(
        val clearBox: RectF,
        val textArea: RectF,
        val lines: List<String>,
        val lineHeight: Float,
        val plannedRows: List<PlannedDialogueRow>,
        val drawingScale: Float
    )

    private data class PlannedDialogueRow(
        val body: String,
        val textSize: Float,
        val baseline: Float,
        val original: Boolean,
        val ink: RectF,
        val ruby: List<RubyTextPainter.PlannedAnnotation>,
        val rubyEnds: List<Int>
    )

    private data class BilingualDialogueTextLayout(
        val clearBox: RectF,
        val panelBox: RectF,
        val textArea: RectF,
        val translationLines: List<String>,
        val originalLines: List<String>,
        val rows: BilingualDialogueGeometry.Layout,
        val translationTextSize: Float,
        val originalTextSize: Float,
        val plannedRows: List<PlannedDialogueRow>,
        val drawingScale: Float
    )

    private data class BilingualLinePairFit(
        val translationLines: List<String>,
        val originalLines: List<String>,
        val rows: BilingualDialogueGeometry.Layout,
        val translationTextSize: Float,
        val originalTextSize: Float,
        val plannedRows: List<PlannedDialogueRow>,
        val drawingScale: Float
    )

    private data class DialogueRenderCandidates(
        val preferred: List<String>,
        val fallback: List<String>,
        val preserveExplicitLineBreaks: Boolean,
        val finalFallback: String
    ) {
        val groups: List<List<String>>
            get() = if (preserveExplicitLineBreaks) {
                listOf(preferred)
            } else {
                listOf(preferred, fallback)
            }

        val all: List<String>
            get() = groups.flatten()
    }

    private data class OriginalRenderCandidates(
        val all: List<String>,
        val finalFallback: String
    )

    private fun renderBilingualDialogueBox(
        source: Bitmap,
        canvas: Canvas,
        paint: Paint,
        instruction: RenderInstruction,
        panels: MutableList<DialoguePlaybackFrame.Panel>? = null,
        dialogueBounds: MutableList<Rect>? = null
    ) {
        val scale = screenScale(canvas)
        val textColor = instruction.textColor ?: FGO_TEXT_COLOR
        val originalPaint = japaneseOriginalPaint(paint)
        val layout = layoutBilingualDialogueText(instruction, paint, originalPaint, scale) ?: return

        val candidateDrawBox = StoryBackgroundStyle.dialogueDrawBox(layout.clearBox, layout.panelBox, scale)
        val viewport = FgoViewportLayout.viewportForScreen(canvas.width, canvas.height)
        val backgroundStyle = StoryBackgroundStyle.sampleDialogue(
            source, candidateDrawBox, layout.panelBox, viewport.top.toFloat(), scale, viewport.left.toFloat()
        )
        val drawBox: RectF
        val opaqueCore: RectF
        if (backgroundStyle is StoryBackgroundStyle.Dialogue.Adaptive) {
            drawBox = candidateDrawBox
            opaqueCore = layout.clearBox
        } else {
            drawBox = layout.clearBox
            opaqueCore = layout.clearBox
        }

        StoryBackgroundStyle.drawDialogueBackground(
            canvas, drawBox, opaqueCore, backgroundStyle, dialogueClearPaint, 12f * scale
        )

        canvas.save()
        // Bilingual ruby space stays available even on scenes without annotations.
        canvas.clipRect(drawBox)
        drawPlannedDialogueRows(canvas, paint, layout.plannedRows, layout.textArea.left,
            textColor, layout.drawingScale, originalPaint)
        canvas.restore()
        dialogueBounds?.add(Rect().also(drawBox::roundOut))
        panels?.add(captureDialoguePlayback(drawBox, opaqueCore, backgroundStyle, instruction.region.boundingBox,
            layout.plannedRows, layout.textArea.left, textColor, layout.drawingScale, paint, 12f * scale, originalPaint))
    }

    private fun japaneseOriginalPaint(translationPaint: Paint): Paint = Paint(translationPaint).apply {
        typeface = FgoTypefaceProvider.japaneseOriginalTypeface(context)
        textLocale = Locale.JAPAN
    }

    private fun layoutBilingualDialogueText(
        instruction: RenderInstruction,
        paint: Paint,
        originalPaint: Paint,
        scale: Float
    ): BilingualDialogueTextLayout? {
        val legacyPanel = RectF(instruction.region.boundingBox)
        val panelBox = BilingualDialogueGeometry.renderPlane(legacyPanel.toDialogueRect(), scale).toRectF()
        // Preserve the established first-row anchor and horizontal insets.
        val textArea = fixedBilingualDialogueTextArea(legacyPanel, scale).apply {
            bottom = panelBox.bottom
        }
        val fit = fitBilingualLinePairs(
            instruction = instruction,
            paint = paint,
            originalPaint = originalPaint,
            scale = scale,
            textArea = textArea,
            panelBox = panelBox
        ) ?: return null
        val baseClearBox = bilingualDialogueClearBoxForLayout(
            instruction = instruction,
            panelBox = panelBox,
            textArea = textArea,
            translationLines = fit.translationLines,
            originalLines = fit.originalLines,
            rows = fit.rows,
            translationTextSize = fit.translationTextSize,
            originalTextSize = fit.originalTextSize,
            paint = paint,
            originalPaint = originalPaint,
            scale = scale
        )

        return BilingualDialogueTextLayout(
            clearBox = coverPlannedRows(baseClearBox, fit.plannedRows, panelBox, fit.drawingScale),
            panelBox = panelBox,
            textArea = textArea,
            translationLines = fit.translationLines,
            originalLines = fit.originalLines,
            rows = fit.rows,
            translationTextSize = fit.translationTextSize,
            originalTextSize = fit.originalTextSize,
            plannedRows = fit.plannedRows,
            drawingScale = fit.drawingScale
        )
    }

    private fun layoutDialogueText(
        instruction: RenderInstruction,
        paint: Paint,
        scale: Float
    ): DialogueTextLayout? {
        val panel = RectF(instruction.region.boundingBox)
        val area = DialogueRenderGeometry.textArea(panel.toDialogueRect(), scale).toRectF()
        // A chapter-pack line can be the game's `[f large]` / `[f small]` line:
        // the preferred size moves, and ruby (0.40x of the body) follows it.
        val preferred = dialogueTextSize(instruction) * instruction.dialogueSize.scale * scale
        paint.textSize = preferred
        val candidates = instruction.dialogueRenderCandidates(paint, area.width()).all
        val fit = ProportionalDialogueFit.largest(preferred, viewportScale = scale) { sizes ->
            fitMonoDialogueAtSize(instruction, paint, scale, sizes, candidates, area, panel)
        }
        if (fit == null) {
            FgoLogger.warn(tag, "Dialogue has no complete fit at the physical ruby pixel limit; full text retained in history")
            return null
        }
        paint.textSize = fit.sizes.body
        return fit.value
    }

    private fun dialogueClearBoxForLayout(
        instruction: RenderInstruction,
        panelBox: RectF,
        textArea: RectF,
        lines: List<String>,
        lineHeight: Float,
        paint: Paint,
        scale: Float
    ): RectF {
        val originalBounds = originalTextBounds(instruction)?.let(::RectF)
        val textWidth = lines.maxOfOrNull { paint.measureRenderText(it) } ?: 0f
        val textBlockHeight = VisualTextMetrics.blockHeight(
            paint = paint,
            lineHeight = lineHeight,
            lineCount = lines.size.coerceAtLeast(1),
            targetLanguage = instruction.targetLocale
        )
        return DialogueRenderGeometry.clearBox(
            panel = panelBox.toDialogueRect(),
            textArea = textArea.toDialogueRect(),
            originalBounds = originalBounds?.toDialogueRect(),
            textWidth = textWidth,
            textBlockHeight = textBlockHeight,
            hasCountdownTail = instruction.hasCountdownDialogueTail(),
            scale = scale,
            englishTarget = instruction.isEnglishTarget()
        ).toRectF()
    }

    private fun bilingualDialogueClearBoxForLayout(
        instruction: RenderInstruction,
        panelBox: RectF,
        textArea: RectF,
        translationLines: List<String>,
        originalLines: List<String>,
        rows: BilingualDialogueGeometry.Layout,
        translationTextSize: Float,
        originalTextSize: Float,
        paint: Paint,
        originalPaint: Paint,
        scale: Float
    ): RectF {
        val originalBounds = originalTextBounds(instruction)?.let(::RectF)
        val clearInsetX = DialogueRenderGeometry.DYNAMIC_DIALOGUE_TEXT_HORIZONTAL_INSET * scale
        val clearLeftInsetX = DialogueRenderGeometry.DYNAMIC_DIALOGUE_TEXT_LEFT_INSET * scale
        val clearInsetY = DialogueRenderGeometry.DYNAMIC_DIALOGUE_TEXT_VERTICAL_INSET * scale
        val sourcePaddingX = DialogueRenderGeometry.DYNAMIC_DIALOGUE_HORIZONTAL_PADDING * scale
        val sourceLeftPaddingX = DialogueRenderGeometry.DYNAMIC_DIALOGUE_LEFT_PADDING * scale
        val sourcePaddingY = DialogueRenderGeometry.DYNAMIC_DIALOGUE_VERTICAL_PADDING * scale
        val translationWidth = measureMaxLineWidth(paint, translationTextSize, translationLines)
        val originalWidth = measureMaxLineWidth(originalPaint, originalTextSize, originalLines, RubyRenderText.Mode.INLINE)
        val textBottom = textArea.top + rows.bottom
        val sourceLeft = originalBounds?.left?.minus(sourceLeftPaddingX) ?: textArea.left
        val sourceRight = originalBounds?.right?.plus(sourcePaddingX) ?: textArea.left
        val sourceBottom = originalBounds?.bottom?.plus(sourcePaddingY) ?: textArea.top

        return boundedRect(
            left = minOf(sourceLeft, textArea.left - clearLeftInsetX),
            top = panelBox.top,
            right = maxOf(
                sourceRight,
                textArea.left + translationWidth + clearInsetX,
                textArea.left + originalWidth + clearInsetX
            ),
            bottom = maxOf(sourceBottom, textBottom + clearInsetY),
            bounds = panelBox
        )
    }

    private fun measureMaxLineWidth(
        paint: Paint,
        textSize: Float,
        lines: List<String>,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE
    ): Float {
        val previousTextSize = paint.textSize
        paint.textSize = textSize
        val width = lines.maxOfOrNull { paint.measureRenderText(it, rubyMode) } ?: 0f
        paint.textSize = previousTextSize
        return width
    }

    private fun RectF.toDialogueRect(): DialogueRect =
        DialogueRect(left, top, right, bottom)

    private fun DialogueRect.toRectF(): RectF =
        RectF(left, top, right, bottom)

    private fun boundedRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        bounds: RectF
    ): RectF {
        val safeLeft = left.coerceIn(bounds.left, (bounds.right - 1f).coerceAtLeast(bounds.left))
        val safeTop = top.coerceIn(bounds.top, (bounds.bottom - 1f).coerceAtLeast(bounds.top))
        val safeRight = right.coerceAtMost(bounds.right).coerceAtLeast(safeLeft + 1f)
        val safeBottom = bottom.coerceAtMost(bounds.bottom).coerceAtLeast(safeTop + 1f)
        return RectF(
            safeLeft,
            safeTop,
            safeRight,
            safeBottom
        )
    }

    private fun fixedBilingualDialogueTextArea(panelBox: RectF, scale: Float): RectF {
        return RectF(
            panelBox.left + DIALOGUE_TEXT_LEFT_INSET * scale,
            panelBox.top + BILINGUAL_DIALOGUE_TEXT_TOP_INSET * scale,
            panelBox.right - DIALOGUE_TEXT_RIGHT_INSET * scale,
            panelBox.bottom - BILINGUAL_DIALOGUE_TEXT_BOTTOM_INSET * scale
        )
    }

    /**
     * Renders the character name label with smaller text.
     */
    private fun renderNameLabel(
        source: Bitmap,
        canvas: Canvas,
        paint: Paint,
        instruction: RenderInstruction
    ) {
        val box = instruction.region.boundingBox
        val scale = screenScale(canvas)
        val name = instruction.translatedText.trim()

        val nameTextSize = NameRenderGeometry.textSize(instruction.targetLocale)
        paint.apply {
            color = instruction.textColor ?: FGO_TEXT_COLOR
            textSize = nameTextSize * scale
        }

        // The measured plate bounds OCR, but the original glyphs alone determine the painted width.
        // The name keeps a fixed text size, so the plate stays on the detected blue-plate width
        // when that is wide enough, and expands to the right only when the name needs more room.
        // If glyph measurement fails, keep the fixed left edge and use the raw OCR bounds.
        val originalNameBounds = instruction.region.sourceNameTextBounds
            ?: originalTextBounds(instruction)
            ?: return
        if (instruction.region.sourceNameTextBounds == null) {
            FgoLogger.debug(
                tag,
                "Name plate fallback using OCR bounds for ${instruction.sourceText}: $originalNameBounds"
            )
        }
        val detectedPlate = instruction.region.sourcePlateBounds ?: return
        val textLeft = box.left + NAME_TEXT_LEFT_INSET * scale
        val measuredNameWidth = paint.measureRenderText(name)
        val basePlateRight = minOf(
            originalNameBounds.right + NAME_SOURCE_COVER_PAD * scale,
            detectedPlate.right.toFloat(),
            canvas.width.toFloat()
        )
        val plateRight = NameRenderGeometry.plateRight(
            basePlateRight = basePlateRight,
            textLeft = textLeft,
            textWidth = measuredNameWidth,
            rightInset = NAME_TEXT_RIGHT_INSET * scale,
            maxRight = canvas.width.toFloat()
        )
        // The left edge is fixed to the render band plus the arrow inset, exactly like the previous
        // release: the plate must not start further left, and detected/undetected frames must not
        // shift by a few pixels. Only the right edge comes from the measurements.
        val plateLeft = box.left + NAME_PLATE_LEFT_INSET * scale
        if (plateRight <= textLeft + NAME_TEXT_RIGHT_INSET * scale) return

        val plateTop = box.top + 8f * scale
        val plateBottom = box.bottom - 8f * scale
        val nameplateStyle = StoryBackgroundStyle.sampleNameplate(
            source = source,
            plateLeft = plateLeft,
            plateTop = plateTop,
            plateRight = plateRight,
            plateBottom = plateBottom,
            detectedPlateRight = detectedPlate.right.toFloat(),
            scale = scale
        )
        val drawRect: RectF
        val opaqueCore: RectF
        if (nameplateStyle is StoryBackgroundStyle.Nameplate.Adaptive) {
            val drawRight = (plateRight + StoryBackgroundStyle.NAME_FEATHER_RIGHT_REF * scale)
                .coerceAtMost(maxOf(plateRight, minOf(box.right.toFloat(), canvas.width.toFloat())))
            val opaqueLeft = minOf(originalNameBounds.left - 3f * scale, textLeft - 2f * scale)
                .coerceIn(plateLeft, plateRight)
            val opaqueRight = maxOf(
                originalNameBounds.right + NAME_SOURCE_COVER_PAD * scale,
                textLeft + measuredNameWidth + 6f * scale
            ).coerceIn(opaqueLeft, plateRight)
            val verticalFeather = StoryBackgroundStyle.NAME_FEATHER_VERTICAL_REF * scale
            val opaqueTop = (plateTop + verticalFeather).coerceAtMost((plateTop + plateBottom) * 0.5f)
            val opaqueBottom = (plateBottom - verticalFeather).coerceAtLeast(opaqueTop)
            drawRect = RectF(plateLeft, plateTop, drawRight, plateBottom)
            opaqueCore = RectF(opaqueLeft, opaqueTop, opaqueRight, opaqueBottom)
        } else {
            drawRect = RectF(plateLeft, plateTop, plateRight, plateBottom)
            opaqueCore = drawRect
        }
        StoryBackgroundStyle.drawNameplateBackground(
            canvas = canvas,
            drawRect = drawRect,
            opaqueCore = opaqueCore,
            style = nameplateStyle,
            fallbackPaint = nameClearPaint,
            scale = scale
        )

        // FGO draws the speaker name inset from the arrow-shaped leading edge.
        val textArea = RectF(
            textLeft,
            box.top + NAME_TEXT_TOP_INSET * scale,
            (plateRight - NAME_TEXT_RIGHT_INSET * scale).coerceAtLeast(textLeft),
            box.bottom - NAME_TEXT_BOTTOM_INSET * scale
        )
        val nameBaseline = VisualTextMetrics.baselineForName(
            paint = paint,
            text = RubyRenderText.body(name),
            area = textArea,
            legacyOffset = NAME_TEXT_BASELINE_OFFSET * scale,
            targetLanguage = instruction.targetLocale
        )
        FgoLogger.debug(
            tag,
            "Name plate: name=$name, box=$box, sourceName=$originalNameBounds, " +
                "detectedPlate=${detectedPlate.flattenToString()}, " +
                "plate=${plateLeft.toInt()}..${plateRight.toInt()}, " +
                "textWidth=${measuredNameWidth.toInt()}, " +
                "textSize=${paint.textSize.toInt()}, baseline=${nameBaseline.toInt()}"
        )

        val resolvedTextColor = instruction.textColor ?: FGO_TEXT_COLOR
        canvas.save()
        canvas.clipRect(textArea)
        drawLines(
            canvas = canvas,
            paint = paint,
            lines = listOf(name),
            x = textArea.left,
            firstBaseline = nameBaseline,
            lineHeight = paint.textSize,
            textColor = resolvedTextColor,
            verticalSilverGradient = resolvedTextColor == FGO_TEXT_COLOR
        )
        canvas.restore()
    }

    private fun originalTextBounds(instruction: RenderInstruction): Rect? {
        val sourceLines = instruction.region.lines.filter {
            it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0
        }
        if (sourceLines.isEmpty()) return null

        val boundsLines = if (instruction.region.region == TextRegion.DIALOGUE_BOX) {
            dialogueSourceBoundsLines(sourceLines)
        } else {
            sourceLines
        }
        return unionTextBounds(boundsLines.ifEmpty { sourceLines })
    }

    private fun dialogueSourceBoundsLines(lines: List<OcrTextLine>): List<OcrTextLine> {
        if (lines.size < 2) return lines

        val sorted = lines.sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
        val heights = sorted.map { it.boundingBox.height().coerceAtLeast(1) }.sorted()
        val heightReference = heights[(heights.size * 3 / 4).coerceAtMost(heights.lastIndex)]
        val rubyCandidates = sorted
            .filter { isDialogueRubyBoundsCandidate(it, heightReference) }
            .toSet()
        if (rubyCandidates.isEmpty()) return sorted

        val mainCandidates = sorted.filterNot { it in rubyCandidates }
        if (mainCandidates.isEmpty()) return sorted

        val rubyLines = rubyCandidates.filter { ruby ->
            mainCandidates.any { main -> isDialogueRubyAboveMain(ruby, main, heightReference) }
        }.toSet()

        return sorted.filterNot { it in rubyLines }
    }

    private fun isDialogueRubyBoundsCandidate(line: OcrTextLine, heightReference: Int): Boolean {
        val text = line.text.trim()
        if (text.length !in 1..SOURCE_BOUNDS_RUBY_MAX_CHARS) return false
        if (text.none { it.isLetterOrDigit() || it.isJapaneseOrCjkTextChar() }) return false

        val height = line.boundingBox.height().coerceAtLeast(1)
        return height <= heightReference * SOURCE_BOUNDS_RUBY_HEIGHT_RATIO
    }

    private fun isDialogueRubyAboveMain(
        ruby: OcrTextLine,
        main: OcrTextLine,
        heightReference: Int
    ): Boolean {
        if (main.boundingBox.top < ruby.boundingBox.bottom - heightReference / 3) return false
        if (main.boundingBox.top - ruby.boundingBox.bottom > heightReference) return false
        return horizontalOverlap(ruby.boundingBox, main.boundingBox) >= ruby.boundingBox.width() / 4 ||
                ruby.boundingBox.centerX() in main.boundingBox.left..main.boundingBox.right
    }

    private fun unionTextBounds(lines: List<OcrTextLine>): Rect {
        val bounds = Rect(lines.first().boundingBox)
        lines.drop(1).forEach { line ->
            bounds.union(line.boundingBox)
        }
        return bounds
    }

    private fun horizontalOverlap(first: Rect, second: Rect): Int {
        return (minOf(first.right, second.right) - maxOf(first.left, second.left)).coerceAtLeast(0)
    }

    private fun Char.isJapaneseOrCjkTextChar(): Boolean {
        return this in '\u3040'..'\u30ff' ||
                this in '\u3400'..'\u9fff' ||
                this == '\u3005'
    }

    private fun RenderInstruction.hasCountdownDialogueTail(): Boolean {
        val sourceTail = region.lines
            .map { it.text.trim() }
            .lastOrNull { it.isNotBlank() }
            ?: return false
        return DialogueRenderGeometry.isCountdownTail(sourceTail)
    }

    private fun renderBilingualChoiceButton(
        canvas: Canvas,
        paint: Paint,
        instruction: RenderInstruction,
        choices: MutableList<ChoiceRenderRegion>? = null
    ) {
        val scale = screenScale(canvas)
        val box = fixedChoiceRenderBox(instruction.region.boundingBox, canvas, scale) ?: run {
            FgoLogger.debug(
                tag,
                "Skipping bilingual choice render with unexpected bounds: ${instruction.region.boundingBox.flattenToString()}"
            )
            return
        }
        // Clear the plate's own fill: the slot is wider than the plate, and the plate cuts its
        // top-left and bottom-right corners, so a plain rectangle covers artwork beside them
        // and blocks the plate's shape.
        val clearBox = ChoicePlateGeometry.overlayFill(box, canvas.width, canvas.height)
        val clearPath = ChoicePlateGeometry.fillPath(box, canvas.width, canvas.height)
        val fieldDestination = ChoicePlateGeometry.fieldDestination(box, canvas.width, canvas.height)
        val textArea = choiceTextArea(box, clearBox.centerX(), scale)
        val originalPaint = japaneseOriginalPaint(paint)
        val runs = fitBilingualChoice(instruction, paint, originalPaint, scale, textArea, clearBox) ?: return
        canvas.drawPath(clearPath, choiceClearPaint)
        ChoicePlateBackground.draw(canvas, clearPath, fieldDestination, choicePlateField)
        val textBounds = choicePaintBounds(clearPath)
        rasterizeChoiceText(canvas, textBounds, paint, scale, textArea, runs, clearBox, clearPath, originalPaint)
        val hitBounds = ChoicePlateGeometry.hitBounds(box, canvas.width, canvas.height)
        val pivotY = choiceTextPivotY(paint, originalPaint, runs, clearBox)
        choices?.add(choiceRenderRegion(hitBounds, scale, paint, textArea,
            runs, clearBox, clearPath, fieldDestination, originalPaint, textArea.centerX(), pivotY))
    }

    /**
     * Renders a choice button with horizontally centered text.
     */
    private fun renderChoiceButton(
        canvas: Canvas,
        paint: Paint,
        instruction: RenderInstruction,
        choices: MutableList<ChoiceRenderRegion>? = null
    ) {
        if (instruction.shouldRenderOriginalText()) {
            renderBilingualChoiceButton(canvas, paint, instruction, choices)
            return
        }

        val scale = screenScale(canvas)
        val box = fixedChoiceRenderBox(instruction.region.boundingBox, canvas, scale) ?: run {
            FgoLogger.debug(
                tag,
                "Skipping choice render with unexpected bounds: ${instruction.region.boundingBox.flattenToString()}"
            )
            return
        }
        // Clear the plate's own fill: the slot is wider than the plate, and the plate cuts its
        // top-left and bottom-right corners, so a plain rectangle covers artwork beside them
        // and blocks the plate's shape.
        val clearBox = ChoicePlateGeometry.overlayFill(box, canvas.width, canvas.height)
        val clearPath = ChoicePlateGeometry.fillPath(box, canvas.width, canvas.height)
        val fieldDestination = ChoicePlateGeometry.fieldDestination(box, canvas.width, canvas.height)

        canvas.drawPath(clearPath, choiceClearPaint)
        ChoicePlateBackground.draw(canvas, clearPath, fieldDestination, choicePlateField)

        // ── 2. Render choice text (center-aligned) ──
        val textArea = choiceTextArea(box, clearBox.centerX(), scale)
        val textColor = instruction.textColor ?: FGO_TEXT_COLOR
        paint.apply {
            color = textColor
        }
        val run = fitMonoChoiceRun(instruction, paint, box, clearBox, textArea, textColor, scale)
        val runs = listOf(run)
        drawChoiceRuns(canvas, paint, scale, textArea, runs, clearBox, clearPath)
        val hitBounds = ChoicePlateGeometry.hitBounds(box, canvas.width, canvas.height)
        val pivotY = choiceTextPivotY(paint, paint, runs, clearBox)
        choices?.add(choiceRenderRegion(hitBounds, scale, paint, textArea,
            runs, clearBox, clearPath, fieldDestination, pivotX = textArea.centerX(), pivotY = pivotY))
    }

    private fun fitMonoChoiceRun(
        instruction: RenderInstruction,
        paint: Paint,
        slot: RectF,
        clearBox: RectF,
        textArea: RectF,
        textColor: Int,
        scale: Float
    ): ChoiceTextRun {
        val rawText = instruction.toChoiceRenderText()
        val minimumSize = CHOICE_TEXT_MIN_SIZE * scale
        val fitted = fitSingleLine(
            text = rawText,
            paint = paint,
            initialTextSize = choiceTextSize(instruction) * scale,
            minimumTextSize = minimumSize,
            maxWidth = textArea.width(),
            scale = scale
        )
        var parsed = RubyRenderText.parse(fitted)
        var textWidth = paint.measureText(parsed.body)
        var x = textArea.centerX() - textWidth / 2f
        var y = VisualTextMetrics.baselineForChoice(
            paint = paint,
            slotCenterY = slot.centerY(),
            plateCenterY = clearBox.centerY(),
            scale = scale,
            targetLanguage = instruction.targetLocale
        )
        if (parsed.annotations.isEmpty()) {
            return ChoiceTextRun(parsed.body, x, y, paint.textSize, textColor, emptyList())
        }
        val rubyShadow = (2f + shadowOffset) * scale * RubyTextPainter.SIZE_RATIO
        val rubyBounds = RectF(
            clearBox.left + 8f * scale,
            clearBox.top,
            clearBox.right - 8f * scale - rubyShadow,
            clearBox.bottom
        )
        var annotations = RubyTextPainter.planChoice(
            paint, parsed, x, y, rubyBounds, paint.textSize * RubyTextPainter.GAP_RATIO
        )
        // Only shrink further when an annotation exceeds headroom or edge bounds at the fitted size.
        while (annotations == null && paint.textSize > minimumSize) {
            paint.textSize = (paint.textSize - 2f * scale).coerceAtLeast(minimumSize)
            val reFitted = ellipsize(rawText, paint, textArea.width())
            parsed = RubyRenderText.parse(reFitted)
            textWidth = paint.measureText(parsed.body)
            x = textArea.centerX() - textWidth / 2f
            y = VisualTextMetrics.baselineForChoice(
                paint = paint,
                slotCenterY = slot.centerY(),
                plateCenterY = clearBox.centerY(),
                scale = scale,
                targetLanguage = instruction.targetLocale
            )
            annotations = RubyTextPainter.planChoice(
                paint, parsed, x, y, rubyBounds, paint.textSize * RubyTextPainter.GAP_RATIO
            )
        }
        return ChoiceTextRun(
            text = parsed.body,
            x = x,
            baseline = y,
            textSize = paint.textSize,
            color = textColor,
            annotations = annotations ?: emptyList()
        )
    }

    private fun rasterizeChoiceText(
        canvas: Canvas,
        textBounds: Rect,
        paint: Paint,
        scale: Float,
        textArea: RectF,
        runs: List<ChoiceTextRun>,
        clearBox: RectF,
        clearPath: Path,
        originalPaint: Paint = paint
    ) {
        val current = reusableChoiceText
        val text = if (current?.width == textBounds.width() && current.height == textBounds.height()) {
            current.apply { eraseColor(Color.TRANSPARENT) }
        } else {
            current?.recycle()
            Bitmap.createBitmap(textBounds.width(), textBounds.height(), Bitmap.Config.ARGB_8888).apply {
                density = Bitmap.DENSITY_NONE
                reusableChoiceText = this
            }
        }
        // Rasterize at the same local pixel origin used by the selection echo.
        val textCanvas = Canvas(text)
        textCanvas.translate(-textBounds.left.toFloat(), -textBounds.top.toFloat())
        drawChoiceRuns(textCanvas, paint, scale, textArea, runs, clearBox, clearPath, originalPaint)
        canvas.drawBitmap(text, null, textBounds, null)
    }

    private fun choiceTextPivotY(
        paint: Paint,
        originalPaint: Paint,
        runs: List<ChoiceTextRun>,
        clearBox: RectF
    ): Float {
        val ink = Rect()
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (run in runs) {
            val runPaint = if (run.original) originalPaint else paint
            val previousSize = runPaint.textSize
            runPaint.textSize = run.textSize
            val body = if (run.annotations == null) RubyRenderText.body(run.text) else run.text
            runPaint.getTextBounds(body, 0, body.length, ink)
            runPaint.textSize = previousSize
            if (!ink.isEmpty) {
                top = minOf(top, run.baseline + ink.top)
                bottom = maxOf(bottom, run.baseline + ink.bottom)
            }
        }
        return if (top < bottom) (top + bottom) / 2f else clearBox.centerY()
    }

    private fun choiceTextArea(slot: RectF, plateCenterX: Float, scale: Float): RectF {
        val halfWidth = slot.width() / 2f - 70f * scale
        val verticalInset = 12f * scale
        return RectF(plateCenterX - halfWidth, slot.top + verticalInset,
            plateCenterX + halfWidth, slot.bottom - verticalInset)
    }

    private data class ChoiceTextRun(
        val text: String, val x: Float, val baseline: Float, val textSize: Float, val color: Int,
        val annotations: List<RubyTextPainter.PlannedAnnotation>? = null,
        val original: Boolean = false
    )

    private fun drawChoiceRuns(
        canvas: Canvas, paint: Paint, scale: Float, textArea: RectF,
        runs: List<ChoiceTextRun>, clearBox: RectF, clearPath: Path, originalPaint: Paint = paint
    ) {
        canvas.save()
        if (runs.first().annotations == null) {
            clipTextAndRuby(canvas, textArea, clearBox, clearPath, listOf(runs.first().text))
        } else {
            canvas.clipPath(clearPath)
        }
        for (run in runs) {
            val runPaint = if (run.original) originalPaint else paint
            runPaint.textSize = run.textSize
            val rubyMode = if (run.annotations == null) RubyRenderText.Mode.ABOVE_BASE else RubyRenderText.Mode.INLINE
            drawShadowedText(
                canvas = canvas,
                paint = runPaint,
                text = run.text,
                x = run.x,
                y = run.baseline,
                textColor = run.color,
                scale = scale,
                rubyMode = rubyMode,
                verticalSilverGradient = !run.original && run.color == FGO_TEXT_COLOR
            )
            run.annotations?.let { RubyTextPainter.drawPlanned(canvas, runPaint, it, run.color, scale) }
        }
        canvas.restore()
    }

    private fun choicePaintBounds(clearPath: Path): Rect {
        // Includes antialiasing at the clear plane's edge, plus every clipped annotation and shadow.
        val outline = RectF()
        clearPath.computeBounds(outline, true)
        return Rect().also {
            RectF(outline.left - 1f, outline.top - 1f, outline.right + 1f, outline.bottom + 1f).roundOut(it)
        }
    }

    private fun choiceRenderRegion(
        hitBounds: Rect, scale: Float, sourcePaint: Paint, textArea: RectF,
        runs: List<ChoiceTextRun>, clearBox: RectF, clearPath: Path, fieldDestination: RectF,
        sourceOriginalPaint: Paint? = null,
        pivotX: Float? = null,
        pivotY: Float? = null
    ): ChoiceRenderRegion {
        val paintBounds = choicePaintBounds(clearPath)
        val frozenPaint = Paint(sourcePaint)
        val frozenOriginalPaint = sourceOriginalPaint?.let(::Paint)
        val frozenClearPaint = Paint(choiceClearPaint)
        val frozenClearBox = RectF(clearBox)
        val frozenPath = Path(clearPath)
        val frozenTextArea = RectF(textArea)
        val frozenFieldDestination = RectF(fieldDestination)
        val frozenRuns = runs.toList()
        val visual = ChoiceSelectionVisualPlan(frozenClearBox, CHOICE_CLEAR_RADIUS * scale,
            drawBackground = { target ->
                target.drawPath(frozenPath, frozenClearPaint)
                ChoicePlateBackground.draw(target, frozenPath, frozenFieldDestination, choicePlateField)
            },
            drawText = { target ->
                val paint = Paint(frozenPaint)
                drawChoiceRuns(target, paint, scale, frozenTextArea, frozenRuns, frozenClearBox, frozenPath,
                    frozenOriginalPaint?.let(::Paint) ?: paint)
            },
            clearPath = frozenPath,
            pivotX = pivotX,
            pivotY = pivotY)
        return ChoiceRenderRegion(Rect(hitBounds), paintBounds, visual)
    }

    private fun fixedChoiceRenderBox(rawBox: Rect, canvas: Canvas, scale: Float): RectF? {
        return fixedChoiceRenderBox(rawBox, canvas.width, canvas.height, scale)
    }

    private fun fixedChoiceRenderBox(
        rawBox: Rect,
        canvasWidth: Int,
        canvasHeight: Int,
        scale: Float
    ): RectF? {
        val expectedWidth = CHOICE_REFERENCE_WIDTH * scale
        val rawWidth = rawBox.width().toFloat()
        val rawHeight = rawBox.height().toFloat()
        if (rawWidth !in expectedWidth * CHOICE_MIN_WIDTH_RATIO..expectedWidth * CHOICE_MAX_WIDTH_RATIO ||
            rawHeight <= 0f
        ) {
            return null
        }

        nearestChoiceSlot(rawBox, canvasWidth, canvasHeight)?.let { fixedSlot ->
            return RectF(
                fixedSlot.left.toFloat(),
                fixedSlot.top.toFloat(),
                fixedSlot.right.toFloat(),
                fixedSlot.bottom.toFloat()
            )
        }

        val expectedHeight = CHOICE_REFERENCE_HEIGHT * scale
        val left = (rawBox.centerX() - expectedWidth / 2f)
            .coerceIn(0f, (canvasWidth - expectedWidth).coerceAtLeast(0f))
        val top = rawBox.top.toFloat()
            .coerceIn(0f, (canvasHeight - expectedHeight).coerceAtLeast(0f))
        return RectF(
            left,
            top,
            left + expectedWidth,
            top + expectedHeight
        ).takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun nearestChoiceSlot(rawBox: Rect, canvasWidth: Int, canvasHeight: Int): Rect? {
        val screenRegions = FgoViewportLayout.regionsForScreen(canvasWidth, canvasHeight)
        val rawCenterY = rawBox.centerY()
        return screenRegions.choiceSlotLayouts
            .flatten()
            .mapNotNull { slot ->
                val horizontalOverlap = overlapRatio(rawBox.left, rawBox.right, slot.left, slot.right)
                if (horizontalOverlap < CHOICE_MIN_WIDTH_RATIO) return@mapNotNull null
                val verticalOverlap = overlapRatio(rawBox.top, rawBox.bottom, slot.top, slot.bottom)
                val centerDistance = kotlin.math.abs(rawCenterY - slot.centerY())
                if (verticalOverlap < 0.20f && centerDistance > slot.height()) return@mapNotNull null
                val score = verticalOverlap * 1000f - centerDistance.toFloat() / slot.height().coerceAtLeast(1)
                ChoiceSlotRenderMatch(slot, score)
            }
            .maxByOrNull { it.score }
            ?.slot
    }

    private data class ChoiceSlotRenderMatch(
        val slot: Rect,
        val score: Float
    )

    private fun overlapRatio(firstStart: Int, firstEnd: Int, secondStart: Int, secondEnd: Int): Float {
        val overlap = minOf(firstEnd, secondEnd) - maxOf(firstStart, secondStart)
        if (overlap <= 0) return 0f
        return overlap.toFloat() / minOf(firstEnd - firstStart, secondEnd - secondStart).coerceAtLeast(1)
    }

    private val latinTokenPunctuation = setOf('_', '.', '-', '—', '–', '/', '&', '\'', '’')
    private val latinTokenBreakSeparators = setOf('-', '—', '–', '/', '.')

    private fun Char.isLatinTokenChar(): Boolean =
        code <= 0x7F && (isLetterOrDigit() || this in latinTokenPunctuation)

    /**
     * Rewrites a cut that would land inside a Latin/number token so the token is never split
     * mid-word: break after the last internal separator that still fits, otherwise move the
     * whole token to the next line. A token wider than the whole line keeps the hard break.
     * CJK text is unaffected because CJK characters are not Latin token characters.
     */
    private fun adjustBreakForLatinToken(text: String, count: Int): Int {
        if (count <= 0 || count >= text.length) return count
        if (!text[count - 1].isLatinTokenChar() || !text[count].isLatinTokenChar()) return count

        var tokenStart = count
        while (tokenStart > 0 && text[tokenStart - 1].isLatinTokenChar()) tokenStart--

        for (index in count - 1 downTo tokenStart) {
            if (text[index] in latinTokenBreakSeparators) return index + 1
        }
        if (tokenStart > 0) return tokenStart
        return count
    }

    private fun wrapText(
        text: String,
        paint: Paint,
        maxWidth: Float,
        wordWrap: Boolean = false,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE
    ): List<String> {
        val ruby = RubyRenderText.parse(text, rubyMode)
        if (ruby.annotations.isNotEmpty()) {
            return ruby.annotateLines(wrapRubyBody(ruby, paint, maxWidth, wordWrap))
        }
        val wrapped = mutableListOf<String>()
        text.lines().filter { it.isNotBlank() }.forEach { paragraph ->
            if (wordWrap) {
                wrapped += wrapEnglishParagraph(paragraph.trim(), paint, maxWidth, rubyMode)
            } else {
                var remaining = paragraph.trim()
                while (remaining.isNotEmpty()) {
                    val count = adjustBreakForLatinToken(
                        remaining,
                        paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
                    )
                    wrapped.add(remaining.take(count))
                    remaining = remaining.drop(count).trimStart()
                }
            }
        }
        return wrapped
    }

    private fun wrapEnglishParagraph(
        paragraph: String,
        paint: Paint,
        maxWidth: Float,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE
    ): List<String> {
        if (paragraph.isBlank()) return emptyList()
        val lines = mutableListOf<String>()
        val words = paragraph.split(Regex("\\s+")).filter { it.isNotBlank() }
        var current = ""
        words.forEach { word ->
            val candidate = if (current.isBlank()) word else "$current $word"
            if (paint.measureRenderText(candidate, rubyMode) <= maxWidth ||
                (current.isBlank() && paint.measureRenderText(word, rubyMode) <= maxWidth)) {
                current = candidate
            } else {
                if (current.isNotBlank()) {
                    lines += current
                    current = ""
                }
                if (paint.measureRenderText(word, rubyMode) <= maxWidth) {
                    current = word
                } else {
                    var remaining = word
                    while (remaining.isNotEmpty()) {
                        val count = adjustBreakForLatinToken(
                            remaining,
                            paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
                        )
                        lines += remaining.take(count)
                        remaining = remaining.drop(count)
                    }
                }
            }
        }
        if (current.isNotBlank()) lines += current
        return lines
    }

    private fun fitMonoDialogueAtSize(
        instruction: RenderInstruction,
        paint: Paint,
        viewportScale: Float,
        sizes: ProportionalDialogueFit.Sizes,
        candidates: List<String>,
        area: RectF,
        panel: RectF
    ): DialogueTextLayout? {
        paint.textSize = sizes.body
        for (candidate in distinctDialogueCandidates(candidates)) {
            for (lines in completeDialogueLineCandidates(candidate, paint, area.width(), instruction.isEnglishTarget(),
                panel.left - area.left)) {
                if (lines.isEmpty() || lines.size > DIALOGUE_MAX_LINES) continue
                val metrics = bilingualMetrics(paint, sizes.body,
                    BILINGUAL_ORIGINAL_MAX_TEXT_SIZE * sizes.drawingScale, sizes.drawingScale,
                    instruction.targetLocale, lines, emptyList())
                // The normal pitch is a minimum, not a reason to shrink ruby alone or
                // reject every font size when a body descender and a reading share the gap.
                val lineHeight = maxOf(sizes.body * DialogueRenderGeometry.lineHeightMultiplier(instruction.targetLocale),
                    metrics.translation.inkBottom - metrics.translation.inkTop + metrics.rubyHeight +
                        sizes.body * RubyTextPainter.GAP_RATIO + sizes.drawingScale)
                val firstBaseline = VisualTextMetrics.baselineForMonoDialogueTop(
                    paint, area.top, instruction.targetLocale
                )
                val rows = mutableListOf<PlannedDialogueRow>()
                var minimumTop = panel.top
                for ((index, line) in lines.withIndex()) {
                    val row = planDialogueRow(paint, line, false, sizes.body, area.left,
                        firstBaseline + index * lineHeight, area.width(), panel, minimumTop,
                        sizes.body * RubyTextPainter.GAP_RATIO, sizes.drawingScale) ?: break
                    rows += row
                    minimumTop = row.ink.bottom + sizes.drawingScale
                }
                if (rows.size != lines.size || rows.last().ink.bottom > area.bottom) continue
                paint.textSize = sizes.body
                val clear = dialogueClearBoxForLayout(instruction, panel, area, lines, lineHeight, paint, viewportScale)
                return DialogueTextLayout(coverPlannedRows(clear, rows, panel, sizes.drawingScale),
                    area, lines, lineHeight, rows, sizes.drawingScale)
            }
        }
        return null
    }

    /** Complete wrapping alternatives only: no take(), ellipsis, or discarded readings. */
    private fun completeDialogueLineCandidates(
        text: String, paint: Paint, maxWidth: Float, wordWrap: Boolean, minimumLeft: Float,
        preserveRows: Boolean = false
    ): Sequence<List<String>> = sequence {
        val flat = text.lines().joinToString(if (wordWrap) " " else "") { it.trim() }
        val ruby = RubyRenderText.parse(flat)
        val variants = mutableListOf(text)
        // A whole annotated word can move to the other row when its reading would overlap.
        if (!preserveRows) {
            variants += flat
            for (annotation in ruby.annotations.filterNot { it.emphasis }) {
                for (offset in listOf(annotation.start, annotation.end)) {
                    if (offset > 0 && offset < ruby.body.length) {
                        variants += ruby.annotate(ruby.body.take(offset).trimEnd() + "\n" + ruby.body.drop(offset).trimStart())
                    }
                }
            }
        }
        val rubyPaint = Paint(paint).apply { textSize = paint.textSize * RubyTextPainter.SIZE_RATIO }
        val ink = Rect()
        for (variant in variants.distinct()) {
            val expected = RubyRenderText.parse(variant)
            fun complete(lines: List<String>): Boolean {
                val actual = RubyRenderText.parse(lines.joinToString("\n"))
                return actual.body.filterNot(Char::isWhitespace) == expected.body.filterNot(Char::isWhitespace) &&
                    actual.annotations.map { it.reading } == expected.annotations.map { it.reading }
            }
            var lines = wrapText(variant, paint, maxWidth, wordWrap)
            if (complete(lines)) yield(lines)
            if (expected.annotations.isEmpty() || lines.size > DIALOGUE_MAX_LINES) continue
            // Rare adjacent long readings need horizontal room even after a common shrink.
            // Add only the missing render spaces, then wrap and validate the full text again.
            repeat(3) {
                val padded = lines.map { line ->
                    RubySpanSpacing.padLine(line, minimumLeft, paint.textSize * 0.05f, paint.measureText(" "),
                        baseEndpoint = { body, start, end ->
                            paint.getTextBounds(body, start, end, ink)
                            paint.getRunAdvance(body, 0, body.length, 0, body.length, false, start) + ink.right
                        },
                        readingWidth = { reading ->
                            rubyPaint.getTextBounds(reading, 0, reading.length, ink)
                            ink.width().toFloat()
                        })
                }
                if (padded != lines) {
                    lines = wrapText(padded.joinToString("\n"), paint, maxWidth, wordWrap)
                    if (complete(lines)) yield(lines)
                }
            }
        }
    }.distinct()

    private fun planDialogueRow(
        paint: Paint, text: String, original: Boolean, textSize: Float, x: Float, baseline: Float,
        maxWidth: Float, panel: RectF, minimumRubyTop: Float, rubyGap: Float, drawingScale: Float
    ): PlannedDialogueRow? {
        paint.textSize = textSize
        val parsed = RubyRenderText.parse(text, if (original) RubyRenderText.Mode.INLINE else RubyRenderText.Mode.ABOVE_BASE)
        if (paint.measureText(parsed.body) > maxWidth + 0.01f) return null
        val ink = Rect()
        paint.getTextBounds(parsed.body, 0, parsed.body.length, ink)
        val bodyInk = RectF(x + ink.left, baseline + ink.top, x + ink.right, baseline + ink.bottom)
        val shadow = 4f * drawingScale
        if (bodyInk.left < panel.left || bodyInk.top < panel.top ||
            bodyInk.right + shadow > panel.right || bodyInk.bottom + shadow > panel.bottom) return null
        val ruby = RubyTextPainter.planExact(paint, parsed, x, baseline, panel, minimumRubyTop, rubyGap) ?: return null
        if (ruby.any { it.right + shadow * RubyTextPainter.SIZE_RATIO > panel.right }) return null
        return PlannedDialogueRow(parsed.body, textSize, baseline, original, bodyInk, ruby, parsed.annotations.map { it.end })
    }

    private fun coverPlannedRows(
        base: RectF, rows: List<PlannedDialogueRow>, panel: RectF, drawingScale: Float
    ): RectF {
        val cover = RectF(base)
        val shadow = 4f * drawingScale
        for (row in rows) {
            cover.union(row.ink.left, row.ink.top, row.ink.right + shadow, row.ink.bottom + shadow)
            for (ruby in row.ruby) {
                cover.union(ruby.left, ruby.top - drawingScale, ruby.right + shadow, ruby.bottom + shadow)
            }
        }
        cover.intersect(panel)
        return cover
    }

    private fun fitBilingualLinePairs(
        instruction: RenderInstruction,
        paint: Paint,
        originalPaint: Paint,
        scale: Float,
        textArea: RectF,
        panelBox: RectF
    ): BilingualLinePairFit? {
        val preferred = bilingualTranslationPreferredSize(instruction.dialogueSize, scale, instruction.targetLocale)
        val preferredOriginal = bilingualOriginalPreferredSize(instruction.dialogueSize, scale)
        paint.textSize = preferred
        val translations = distinctDialogueCandidates(instruction.dialogueRenderCandidates(paint, textArea.width()).all)
        originalPaint.textSize = preferredOriginal
        val originals = distinctOriginalCandidates(instruction.originalRenderCandidates(originalPaint, textArea.width()).all)
        fun fit(sizes: ProportionalDialogueFit.Sizes) = fitBilingualLinePairsAtSizeOrNull(
            translations, originals, paint, originalPaint, sizes, textArea, panelBox, instruction.targetLocale
        )
        fit(ProportionalDialogueFit.sizes(preferred, preferredOriginal, scale, 1f))?.let { return it }
        // Keep the Japanese original fixed at its normal bilingual size while fitting translation
        // size (e.g. LARGE/EXTRA_LARGE markers or long translated lines).
        val minTranslation = minOf(preferred, ProportionalDialogueFit.MINIMUM_BODY_PIXELS)
        PreciseTextSizeSearch.largestFitting(minTranslation, preferred, 0.25f * scale) { translatedSize ->
            fit(ProportionalDialogueFit.sizes(translatedSize, preferredOriginal, scale, 1f))
        }?.let { return it.value }
        val sharedStart = minOf(preferred, BILINGUAL_LARGE_DIALOGUE_FIT_START * scale)
        return ProportionalDialogueFit.largest(sharedStart, preferredOriginal, scale, ::fit)?.value
            .also { if (it == null) FgoLogger.warn(tag, "Bilingual dialogue has no complete fit at the physical pixel limit") }
    }

    private fun fitBilingualLinePairsAtSizeOrNull(
        translationCandidates: List<String>, originalCandidates: List<String>, paint: Paint, originalPaint: Paint,
        sizes: ProportionalDialogueFit.Sizes, area: RectF, panel: RectF, targetLanguage: String
    ): BilingualLinePairFit? {
        val originalSize = sizes.original
        if (originalSize < 1f) return null
        originalPaint.textSize = originalSize
        val sourceRows = originalCandidates.mapNotNull { source ->
            wrapText(source, originalPaint, area.width(), false, RubyRenderText.Mode.INLINE)
                .takeIf { it.isNotEmpty() && it.size <= DIALOGUE_MAX_LINES }
        }
        if (sourceRows.isEmpty()) return null
        for (translationCandidate in translationCandidates) {
            paint.textSize = sizes.body
            for (translationLines in completeDialogueLineCandidates(translationCandidate, paint, area.width(),
                VisualTextMetrics.isEnglishTarget(targetLanguage), panel.left - area.left,
                preserveRows = '\n' in translationCandidate)) {
                if (translationLines.isEmpty() || translationLines.size > DIALOGUE_MAX_LINES) continue
                for (originalLines in sourceRows) {
                    val metrics = bilingualMetrics(paint, sizes.body, originalSize, sizes.drawingScale,
                        targetLanguage, translationLines, originalLines, originalPaint)
                    val rows = BilingualDialogueGeometry.layout(translationLines.size, originalLines.size,
                        metrics, panel.top - area.top)
                    if (rows.bottom > area.height()) continue
                    val planned = mutableListOf<PlannedDialogueRow>()
                    for (row in rows.rows) {
                        val raw = if (row.original) originalLines[row.lineIndex] else translationLines[row.lineIndex]
                        val rowPaint = if (row.original) originalPaint else paint
                        val prepared = planDialogueRow(rowPaint, raw, row.original,
                            if (row.original) originalSize else sizes.body, area.left, area.top + row.baseline,
                            area.width(), panel, area.top + row.minimumRubyTop,
                            metrics.rubyGap, sizes.drawingScale) ?: break
                        planned += prepared
                    }
                    if (planned.size != rows.rows.size) continue
                    return BilingualLinePairFit(translationLines, originalLines, rows,
                        sizes.body, originalSize, planned, sizes.drawingScale)
                }
                // Resuming the lazy translation-wrapper sequence must use the body paint.
                paint.textSize = sizes.body
            }
        }
        return null
    }

    private fun fitBilingualChoice(
        instruction: RenderInstruction,
        paint: Paint,
        originalPaint: Paint,
        scale: Float,
        area: RectF,
        plate: RectF
    ): List<ChoiceTextRun>? {
        val translationSource = RubyRenderText.transform(instruction.toChoiceRenderText()) {
            it.lines().joinToString(" ") { line -> line.trim() }
        }
        val translation = RubyRenderText.parse(translationSource)
        val original = instruction.originalSingleLineText()
        val shadow = (2f + shadowOffset) * scale
        val ink = Rect()
        fun widthFit(runPaint: Paint, text: String, preferred: Float, minimum: Float): Float? {
            return PreciseTextSizeSearch.largestFitting(minOf(preferred, minimum), preferred, 0.25f * scale) { size ->
                runPaint.textSize = size
                val width = runPaint.measureText(text)
                val x = area.centerX() - width / 2f
                runPaint.getTextBounds(text, 0, text.length, ink)
                size.takeIf { width <= area.width() && x + ink.left >= area.left && x + ink.right + shadow <= area.right }
            }?.textSize
        }
        val preferredBody = (if (instruction.isEnglishTarget()) BILINGUAL_ENGLISH_TEXT_SIZE else BILINGUAL_CHOICE_TEXT_SIZE) * scale
        val body = widthFit(paint, translation.body, preferredBody, ProportionalDialogueFit.MINIMUM_BODY_PIXELS) ?: return null
        val source = widthFit(originalPaint, original, BILINGUAL_CHOICE_ORIGINAL_SIZE * scale, 1f) ?: return null
        fun fit(sizes: ProportionalDialogueFit.Sizes, allowAdaptiveRuby: Boolean = false) =
            planBilingualChoice(
                instruction, translationSource, translation, original, paint, originalPaint,
                sizes, area, plate, allowAdaptiveRuby
            )
        fit(ProportionalDialogueFit.sizes(body, source, scale, 1f))?.let { return it }
        // Keep Japanese fixed at its fitted target while adjusting translation size if ruby/height needs room.
        val minTranslation = minOf(body, ProportionalDialogueFit.MINIMUM_BODY_PIXELS)
        PreciseTextSizeSearch.largestFitting(minTranslation, body, 0.25f * scale) { translatedSize ->
            fit(ProportionalDialogueFit.sizes(translatedSize, source, scale, 1f))
        }?.let { return it.value }
        ProportionalDialogueFit.largest(body, source, scale) { fit(it) }?.let { return it.value }
        if (translation.annotations.isNotEmpty()) {
            return ProportionalDialogueFit.largest(body, source, scale) {
                fit(it, allowAdaptiveRuby = true)
            }?.value
        }
        return null
    }

    private fun planBilingualChoice(
        instruction: RenderInstruction, translationSource: String, translation: RubyRenderText.Text, original: String,
        paint: Paint, originalPaint: Paint, sizes: ProportionalDialogueFit.Sizes, area: RectF, plate: RectF,
        allowAdaptiveRuby: Boolean = false
    ): List<ChoiceTextRun>? {
        if (sizes.original < 1f) return null
        val rowShadow = (2f + shadowOffset) * sizes.drawingScale
        val metrics = bilingualMetrics(
            paint = paint,
            translationTextSize = sizes.body,
            originalTextSize = sizes.original,
            scale = sizes.drawingScale,
            targetLanguage = instruction.targetLocale,
            translationLines = listOf(translationSource),
            originalLines = listOf(original),
            originalPaint = originalPaint
        )
        val layout = BilingualChoiceGeometry.layout(plate.top, plate.bottom, rowShadow, metrics) ?: return null

        val translatedInk = Rect()
        paint.textSize = sizes.body
        val translatedX = area.centerX() - paint.measureText(translation.body) / 2f
        paint.getTextBounds(translation.body, 0, translation.body.length, translatedInk)

        val originalInk = Rect()
        originalPaint.textSize = sizes.original
        val originalX = area.centerX() - originalPaint.measureText(original) / 2f
        originalPaint.getTextBounds(original, 0, original.length, originalInk)
        if (translatedInk.isEmpty || originalInk.isEmpty) return null

        if (layout.translationBaseline + translatedInk.top < plate.top ||
            layout.originalBaseline + originalInk.bottom + rowShadow > plate.bottom ||
            translatedX + translatedInk.left < area.left || translatedX + translatedInk.right + rowShadow > area.right ||
            originalX + originalInk.left < area.left || originalX + originalInk.right + rowShadow > area.right
        ) return null

        val rubyShadow = rowShadow * RubyTextPainter.SIZE_RATIO
        // Admit edge annotations into the wider covered plate, not just the inset body area.
        val rubyArea = RectF(
            plate.left + 8f * sizes.drawingScale,
            plate.top,
            plate.right - 8f * sizes.drawingScale - rubyShadow,
            plate.bottom
        )
        paint.textSize = sizes.body
        val annotations = if (allowAdaptiveRuby) {
            RubyTextPainter.planChoice(
                paint, translation, translatedX, layout.translationBaseline,
                rubyArea, metrics.rubyGap
            )
        } else {
            RubyTextPainter.planExact(
                paint, translation, translatedX, layout.translationBaseline,
                rubyArea, layout.minimumRubyTop, metrics.rubyGap
            )
        } ?: return null
        return listOf(
            ChoiceTextRun(translation.body, translatedX, layout.translationBaseline, sizes.body,
                instruction.textColor ?: FGO_TEXT_COLOR, annotations),
            ChoiceTextRun(original, originalX, layout.originalBaseline, sizes.original, ORIGINAL_TEXT_COLOR,
                emptyList(), original = true)
        )
    }



    private fun distinctDialogueCandidates(candidates: List<String>): List<String> {
        return candidates
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { listOf("") }
    }

    private fun distinctOriginalCandidates(candidates: List<String>): List<String> {
        return candidates
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { listOf("") }
    }

    private fun bilingualMetrics(
        paint: Paint,
        translationTextSize: Float,
        originalTextSize: Float,
        scale: Float,
        targetLanguage: String,
        translationLines: List<String>,
        originalLines: List<String>,
        originalPaint: Paint? = null
    ): BilingualDialogueGeometry.Metrics {
        val previousTextSize = paint.textSize
        val originalProbe = "日本あア"
        val translationProbe = when (SettingsRepository.normalizeTargetLanguage(targetLanguage)) {
            SettingsRepository.TARGET_LANGUAGE_ENGLISH -> "Hg"
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> "國漢永"
            else -> "国汉永"
        }
        fun measure(rowPaint: Paint, size: Float, probe: String, visibleText: String, alignInk: Boolean = false): BilingualDialogueGeometry.TextMetrics {
            rowPaint.textSize = size
            val baseline = if (alignInk) VisualTextMetrics.baselineForInkTop(rowPaint, 0f, probe)
                else VisualTextMetrics.baselineForTop(rowPaint, 0f, targetLanguage, probe)
            val ink = Rect()
            rowPaint.getTextBounds(probe, 0, probe.length, ink)
            // A Latin name or other taller visible glyph still needs its real extent.
            // Translation readings are omitted here so ruby cannot move the body rows.
            val actualInk = Rect()
            rowPaint.getTextBounds(visibleText, 0, visibleText.length, actualInk)
            ink.union(actualInk)
            return BilingualDialogueGeometry.TextMetrics(baseline, baseline + ink.top,
                baseline + ink.bottom)
        }
        val translation = measure(paint, translationTextSize, translationProbe,
            RubyRenderText.body(translationLines.joinToString("")))
        val original = measure(originalPaint ?: paint, originalTextSize, originalProbe,
            originalLines.joinToString(""), alignInk = originalPaint != null)
        paint.textSize = translationTextSize * RubyTextPainter.SIZE_RATIO
        // Ruby can contain Latin names even for a Chinese target. Reserve that full
        // readable height on every scene while keeping main-row measurements script-specific.
        val rubyProbe = translationProbe + "Hg"
        val rubyInk = Rect()
        paint.getTextBounds(rubyProbe, 0, rubyProbe.length, rubyInk)
        var rubyHeight = rubyInk.height().toFloat()
        for (annotation in RubyRenderText.parse(translationLines.joinToString("\n")).annotations) {
            paint.getTextBounds(annotation.reading, 0, annotation.reading.length, rubyInk)
            rubyHeight = maxOf(rubyHeight, rubyInk.height().toFloat())
        }
        paint.textSize = previousTextSize
        return BilingualDialogueGeometry.Metrics(translation, original,
            rubyHeight = rubyHeight + scale,
            rubyGap = BilingualDialogueGeometry.RUBY_BASE_GAP * scale,
            translationToOriginalGap = BilingualDialogueGeometry.TRANSLATION_TO_ORIGINAL_GAP * scale,
            beforeRubyGap = BilingualDialogueGeometry.BEFORE_RUBY_GAP * scale)
    }

    private fun dialogueTextSize(instruction: RenderInstruction): Float =
        if (instruction.isEnglishTarget()) DIALOGUE_TEXT_SIZE_EN else DIALOGUE_TEXT_SIZE

    private fun choiceTextSize(instruction: RenderInstruction): Float =
        if (instruction.isEnglishTarget()) CHOICE_TEXT_SIZE_EN else CHOICE_TEXT_SIZE

    private fun RenderInstruction.isEnglishTarget(): Boolean {
        return SettingsRepository.normalizeTargetLanguage(targetLocale) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH
    }

    private fun RenderInstruction.dialogueRenderCandidates(
        paint: Paint,
        maxWidth: Float
    ): DialogueRenderCandidates {
        val canonicalText = translatedText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        // Normalise the whole text once, before splitting it into lines: a quote opened on one line
        // and closed on the next has to pair up, otherwise the per-line bracket-noise repair deletes
        // the closing quote and the drawn text silently loses its last character.
        val normalizedLines = RubyRenderText.transform(canonicalText) {
            it.normalizeDialogueSymbolsAndSpacing(targetLocale)
        }
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val preserveExplicitLineBreaks = normalizedLines.size >= DIALOGUE_MAX_LINES
        val planned = planRubyLines(
            lines = normalizedLines,
            maxWidth = maxWidth,
            measureText = { paint.measureRenderText(it) },
            wordBoundaryMode = isEnglishTarget()
        )
        if (normalizedLines.size > DIALOGUE_MAX_LINES) {
            FgoLogger.debug(
                tag,
                "Dialogue line planner collapsed ${normalizedLines.size} explicit lines " +
                    "into 2-line candidates=${planned.size}"
            )
        }

        val englishTarget = isEnglishTarget()
        val linePreserved = planned.firstOrNull().orEmpty().trim()
        val lineSeparator = if (englishTarget) " " else WIDE_RENDER_SPACE
        val flattened = normalizedLines.joinToString(lineSeparator) { it.trim() }
            .replace(Regex("[ \\t]+"), " ")
            .trim()
        val compact = if (englishTarget) {
            flattened
        } else {
            RubyRenderText.transform(flattened) {
                it.replace(Regex("[\\s$WIDE_RENDER_SPACE]+"), "").trim()
            }
        }

        val preferred = buildList {
            planned.forEach { candidate ->
                if (wideTextSpacing) add(candidate.toFgoWideRenderText())
                add(candidate)
            }
        }
        val fallback = buildList {
            add(flattened)
            if (wideTextSpacing) add(flattened.toFgoWideRenderText())
            add(compact)
        }
        return DialogueRenderCandidates(
            preferred = preferred,
            fallback = fallback,
            preserveExplicitLineBreaks = preserveExplicitLineBreaks,
            finalFallback = if (preserveExplicitLineBreaks) linePreserved else compact
        )
    }

    private fun RenderInstruction.shouldRenderOriginalText(): Boolean {
        return showOriginalText &&
                region.region in setOf(TextRegion.DIALOGUE_BOX, TextRegion.CHOICE_BUTTON) &&
                sourceText.trim().isNotBlank()
    }

    private fun RenderInstruction.originalRenderCandidates(
        paint: Paint,
        maxWidth: Float
    ): OriginalRenderCandidates {
        val candidates = BilingualOriginalText.candidates(sourceText, DIALOGUE_MAX_LINES) { lines ->
            planRubyLines(
                lines = lines,
                maxWidth = maxWidth,
                measureText = { paint.measureRenderText(it, RubyRenderText.Mode.INLINE) },
                rubyMode = RubyRenderText.Mode.INLINE
            )
        }
        return OriginalRenderCandidates(
            all = candidates,
            finalFallback = candidates.firstOrNull().orEmpty()
        )
    }

    private fun RenderInstruction.originalSingleLineText(): String {
        return sourceText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotBlank() }
            .joinToString(WIDE_RENDER_SPACE)
            .trim()
    }

    private fun RenderInstruction.toChoiceRenderText(): String {
        val normalized = RubyRenderText.transform(translatedText.trim()) {
            it.normalizeDialogueSymbolsAndSpacing(targetLocale).replace(Regex("[ \\t]+"), " ")
        }
        return if (wideTextSpacing) normalized.toFgoWideRenderText() else normalized
    }

    private fun String.normalizeDialogueSymbolsAndSpacing(targetLocale: String): String {
        return com.fgogotran.translation.TranslationPunctuationNormalizer.normalize(this, targetLocale).trim()
    }

    private fun String.toFgoWideRenderText(): String {
        if (RubyRenderText.hasRuby(this)) return RubyRenderText.transform(this) { it.toFgoWideRenderText() }
        return lines().joinToString("\n") { line ->
            line.spaceCjkRunsForFgo()
        }
    }

    private fun String.spaceCjkRunsForFgo(): String {
        val out = StringBuilder()
        val run = StringBuilder()

        fun flushRun() {
            if (run.isNotEmpty()) {
                out.append(splitWideCjkRun(run.toString()).joinToString(WIDE_RENDER_SPACE))
                run.clear()
            }
        }

        for (char in this) {
            if (char.isCjkRenderChar()) {
                run.append(char)
            } else {
                flushRun()
                out.append(char)
            }
        }
        flushRun()
        return out.toString()
            .replace(Regex("[ \\t]+"), " ")
            .trim()
    }

    private fun splitWideCjkRun(text: String): List<String> {
        val segments = mutableListOf<String>()
        val content = StringBuilder()
        var index = 0

        fun flushContent() {
            if (content.isNotEmpty()) {
                val raw = content.toString()
                val chunkSize = if (raw.length <= 10) 5 else 4
                segments.addAll(raw.chunked(chunkSize))
                content.clear()
            }
        }

        while (index < text.length) {
            val connector = WIDE_RENDER_CONNECTORS.firstOrNull { text.startsWith(it, index) }
            if (connector != null) {
                flushContent()
                segments.add(connector)
                index += connector.length
            } else {
                content.append(text[index])
                index++
            }
        }
        flushContent()
        return segments.filter { it.isNotBlank() }
    }

    private fun Char.isCjkRenderChar(): Boolean {
        return this in '\u3400'..'\u9FFF'
    }

    private fun fitSingleLine(
        text: String,
        paint: Paint,
        initialTextSize: Float,
        minimumTextSize: Float,
        maxWidth: Float,
        scale: Float
    ): String {
        paint.textSize = initialTextSize
        while (paint.measureRenderText(text) > maxWidth && paint.textSize > minimumTextSize) {
            paint.textSize = (paint.textSize - 2f * scale).coerceAtLeast(minimumTextSize)
        }
        return ellipsize(text, paint, maxWidth)
    }

    private fun ellipsize(
        text: String,
        paint: Paint,
        maxWidth: Float,
        terminalSourceText: String = text,
        forceTruncationMarker: Boolean = false,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE
    ): String {
        val ruby = RubyRenderText.parse(text, rubyMode)
        if (ruby.annotations.isNotEmpty()) {
            return ruby.annotate(ellipsize(ruby.body, paint, maxWidth,
                RubyRenderText.body(terminalSourceText), forceTruncationMarker))
        }
        if (!forceTruncationMarker && paint.measureRenderText(text, rubyMode) <= maxWidth) return text
        // A closing inline reading bracket belongs to its annotation, not the sentence suffix.
        val terminalSuffix = FgoDialogueSymbols.terminalDisplaySuffix(RubyRenderText.body(terminalSourceText))
        val suffix = if (terminalSuffix.startsWith('…')) {
            terminalSuffix
        } else {
            FgoDialogueSymbols.PAUSE_ELLIPSIS + terminalSuffix
        }
        val visibleTerminalSuffix = FgoDialogueSymbols.terminalDisplaySuffix(RubyRenderText.body(text))
        val body = if (visibleTerminalSuffix.isNotEmpty()) {
            text.dropLast(visibleTerminalSuffix.length)
        } else {
            text
        }
        val count = paint.breakText(
            body,
            true,
            (maxWidth - paint.measureRenderText(suffix, rubyMode)).coerceAtLeast(1f),
            null
        )
        val prefix = if (rubyMode == RubyRenderText.Mode.INLINE) {
            RubyRenderText.inlinePrefix(body, count)
        } else {
            body.take(count)
        }
        return prefix.trimEnd() + suffix
    }

    private fun drawShadowedText(
        canvas: Canvas,
        paint: Paint,
        text: String,
        x: Float,
        y: Float,
        textColor: Int,
        scale: Float,
        minimumRubyTop: Float? = null,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE,
        rubyGap: Float = paint.textSize * RubyTextPainter.GAP_RATIO,
        verticalSilverGradient: Boolean = false
    ) {
        val ruby = RubyRenderText.parse(text, rubyMode)
        paint.shader = null
        paint.setShadowLayer(2f * scale, shadowOffset * scale, shadowOffset * scale, Color.BLACK)
        paint.color = textColor
        canvas.drawText(ruby.body, x, y, paint)
        paint.clearShadowLayer()
        paint.color = textColor
        if (verticalSilverGradient && paint.textSize > 0f && ruby.body.isNotEmpty()) {
            val ink = Rect()
            paint.getTextBounds(ruby.body, 0, ruby.body.length, ink)
            if (StoryBackgroundStyle.shouldApplyVerticalSilverGradient(
                    y + ink.top, y + ink.bottom, y, paint.textSize
                )
            ) {
                paint.shader = StoryBackgroundStyle.verticalSilverShader(y, paint.textSize)
            }
        }
        canvas.drawText(ruby.body, x, y, paint)
        paint.shader = null
        if (ruby.annotations.isNotEmpty()) {
            val clip = RectF(canvas.clipBounds)
            RubyTextPainter.drawAnnotations(canvas, paint, ruby, x, y, textColor, clip,
                minimumRubyTop ?: clip.top, scale, rubyGap)
        }
    }

    /** Rasterize once in full-frame coordinates, then retain only the affected pixel rectangles. */
    private fun captureDialoguePlayback(
        drawBox: RectF, opaqueCore: RectF, backgroundStyle: StoryBackgroundStyle.Dialogue,
        hitBounds: Rect, rows: List<PlannedDialogueRow>, x: Float,
        textColor: Int, drawingScale: Float, sourcePaint: Paint, cornerRadius: Float,
        sourceOriginalPaint: Paint? = null
    ): DialoguePlaybackFrame.Panel {
        val panelBounds = Rect().also(drawBox::roundOut)
        val allocated = mutableListOf<Bitmap>()
        val paint = Paint(sourcePaint)
        val originalPaint = sourceOriginalPaint?.let(::Paint) ?: paint
        fun layer(bounds: RectF, draw: (Canvas) -> Unit): DialoguePlaybackFrame.Layer {
            val clipped = RectF(bounds)
            check(clipped.intersect(drawBox))
            val pixels = Rect().also(clipped::roundOut)
            val image = Bitmap.createBitmap(pixels.width().coerceAtLeast(1), pixels.height().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            allocated += image
            val canvas = Canvas(image)
            canvas.translate(-pixels.left.toFloat(), -pixels.top.toFloat())
            canvas.clipRect(drawBox)
            draw(canvas)
            return DialoguePlaybackFrame.Layer(image, pixels.left, pixels.top)
        }
        try {
            val blank = layer(drawBox) { canvas ->
                StoryBackgroundStyle.drawDialogueBackground(
                    canvas, drawBox, opaqueCore, backgroundStyle, dialogueClearPaint, cornerRadius
                )
            }
            fun captureRow(row: PlannedDialogueRow): DialoguePlaybackFrame.Row {
                val rowPaint = if (row.original) originalPaint else paint
                val bounds = RectF(row.ink).apply { inset(-8f * drawingScale, -8f * drawingScale) }
                val bodyLayer = layer(bounds) { canvas ->
                    drawPlannedDialogueRows(canvas, rowPaint, listOf(row.copy(ruby = emptyList(), rubyEnds = emptyList())),
                        x, textColor, drawingScale)
                }
                rowPaint.textSize = row.textSize
                val ends = DialoguePlaybackCharacters.ends(row.body, inlineRuby = row.original)
                val advances = FloatArray(ends.size) { index ->
                    rowPaint.getRunAdvance(row.body, 0, row.body.length, 0, row.body.length, false, ends[index])
                }
                val readings = row.ruby.mapIndexed { index, annotation ->
                    val boundsWithShadow = RectF(annotation.left, annotation.top, annotation.right, annotation.bottom)
                        .apply { inset(-8f * drawingScale, -8f * drawingScale) }
                    DialoguePlaybackFrame.Reading(row.rubyEnds[index], layer(boundsWithShadow) { canvas ->
                        rowPaint.textSize = row.textSize
                        RubyTextPainter.drawPlanned(canvas, rowPaint, listOf(annotation), textColor, drawingScale)
                    })
                }
                return DialoguePlaybackFrame.Row(row.body, x, ends, advances, bodyLayer, readings)
            }
            val body = rows.filterNot { it.original }.map(::captureRow)
            val original = rows.filter { it.original }.map(::captureRow)
            return DialoguePlaybackFrame.Panel(panelBounds, Rect(hitBounds), blank, body, original)
        } catch (error: Throwable) {
            allocated.forEach { if (!it.isRecycled) it.recycle() }
            throw error
        }
    }

    private fun drawPlannedDialogueRows(
        canvas: Canvas, paint: Paint, rows: List<PlannedDialogueRow>, x: Float, translationColor: Int, drawingScale: Float,
        originalPaint: Paint = paint
    ) {
        for (row in rows) {
            val rowPaint = if (row.original) originalPaint else paint
            rowPaint.textSize = row.textSize
            rowPaint.color = if (row.original) ORIGINAL_TEXT_COLOR else translationColor
            rowPaint.shader = null
            rowPaint.setShadowLayer(2f * drawingScale, shadowOffset * drawingScale, shadowOffset * drawingScale, Color.BLACK)
            canvas.drawText(row.body, x, row.baseline, rowPaint)
            rowPaint.clearShadowLayer()
            if (!row.original &&
                translationColor == FGO_TEXT_COLOR &&
                StoryBackgroundStyle.shouldApplyVerticalSilverGradient(
                    row.ink.top, row.ink.bottom, row.baseline, row.textSize
                )
            ) {
                rowPaint.shader = StoryBackgroundStyle.verticalSilverShader(row.baseline, row.textSize)
            }
            canvas.drawText(row.body, x, row.baseline, rowPaint)
            rowPaint.shader = null
            RubyTextPainter.drawPlanned(canvas, rowPaint, row.ruby, rowPaint.color, drawingScale)
        }
    }

    private fun drawLines(
        canvas: Canvas,
        paint: Paint,
        lines: List<String>,
        x: Float,
        firstBaseline: Float,
        lineHeight: Float,
        textColor: Int,
        minimumRubyTop: Float = canvas.clipBounds.top.toFloat(),
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE,
        verticalSilverGradient: Boolean = false
    ): Float {
        val scale = screenScale(canvas)
        var nextRubyTop = minimumRubyTop
        for ((index, line) in lines.withIndex()) {
            val y = firstBaseline + index * lineHeight
            drawShadowedText(
                canvas = canvas,
                paint = paint,
                text = line,
                x = x,
                y = y,
                textColor = textColor,
                scale = scale,
                minimumRubyTop = nextRubyTop,
                rubyMode = rubyMode,
                verticalSilverGradient = verticalSilverGradient
            )
            nextRubyTop = RubyTextPainter.bodyBottom(paint, line, y, rubyMode) + scale
        }
        return nextRubyTop
    }

    private fun Paint.measureRenderText(
        text: String,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE
    ): Float = measureText(RubyRenderText.body(text, rubyMode))

    private fun clipTextAndRuby(
        canvas: Canvas, textArea: RectF, clearBox: RectF, clearPath: Path, lines: List<String>
    ) {
        canvas.clipPath(clearPath)
        if (lines.none(RubyRenderText::hasRuby)) {
            canvas.clipRect(textArea)
        } else {
            // Admit annotations into the already covered space; never move the body baseline.
            canvas.clipRect(RectF(clearBox.left, clearBox.top, maxOf(textArea.right, clearBox.right), textArea.bottom))
        }
    }

    private fun planRubyLines(
        lines: List<String>,
        maxWidth: Float,
        measureText: (String) -> Float,
        wordBoundaryMode: Boolean = false,
        rubyMode: RubyRenderText.Mode = RubyRenderText.Mode.ABOVE_BASE
    ): List<String> {
        val ruby = RubyRenderText.parse(lines.joinToString("\n"), rubyMode)
        val planned = DialogueLinePlanner.plan(ruby.body.lines(), maxWidth, measureText, wordBoundaryMode)
        return if (ruby.annotations.isEmpty()) planned else planned.map(ruby::annotate)
    }

    private fun wrapRubyBody(ruby: RubyRenderText.Text, paint: Paint, maxWidth: Float, wordWrap: Boolean): List<String> {
        val result = mutableListOf<String>()
        var paragraphOffset = 0
        ruby.body.split('\n').forEach { paragraph ->
            var start = 0
            while (start < paragraph.length) {
                while (start < paragraph.length && paragraph[start].isWhitespace()) start++
                if (start >= paragraph.length) break
                val remaining = paragraph.substring(start)
                var count = adjustBreakForLatinToken(remaining,
                    paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1))
                if (wordWrap && count < remaining.length) {
                    val space = remaining.substring(0, count).indexOfLast(Char::isWhitespace)
                    if (space > 0) count = space
                }
                val offset = paragraphOffset + start + count
                ruby.annotations.firstOrNull { offset > it.start && offset < it.end }?.let { annotation ->
                    // An over-wide whole base rejects this size during joint fitting. Splitting
                    // it would attach the reading only to the final fragment and lose its extent.
                    count = if (annotation.start > paragraphOffset + start) {
                        annotation.start - paragraphOffset - start
                    } else {
                        annotation.end - paragraphOffset - start
                    }
                }
                result += remaining.take(count)
                start += count
            }
            paragraphOffset += paragraph.length + 1
        }
        return result
    }

    private fun screenScale(canvas: Canvas): Float {
        return screenScale(canvas.width, canvas.height)
    }

    private fun screenScale(screenWidth: Int, screenHeight: Int): Float {
        return FgoViewportLayout.viewportScaleForScreen(screenWidth, screenHeight)
    }
}



