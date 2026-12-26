package com.fgogotran.ocr

import com.fgogotran.text.EmphasisRange
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.fgogotran.data.SettingsRepository
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** One recognized line from a fixed story band, with the model's mean confidence. */
data class StoryBandText(val text: String, val confidence: Float)

/**
 * A single recognized text line with spatial position and confidence.
 * @property boundingBox pixel coordinates of the line in the input bitmap
 * @property confidence OCR recognition confidence (0.0 – 1.0)
 */
data class OcrTextLine(
    val text: String,
    val boundingBox: Rect,
    val confidence: Float,
    // Choice-only provenance: the formatter must not rejoin independent recovered groups.
    val isRecoveredRubyGroup: Boolean = false,
    // Fixed Paddle JP dialogue supplies row ownership; providers may retain character anchors.
    val dialogueRow: Int? = null,
    val isDialogueRuby: Boolean = false,
    val characterPositions: List<OcrCharacterPosition> = emptyList(),
    val emphasisRanges: List<EmphasisRange> = emptyList()
)

data class OcrCharacterPosition(val text: String, val centerX: Float)

enum class OcrEngineId {
    PADDLE_OCR,
    UNKNOWN
}

enum class OcrContentKind {
    GENERAL,
    DIALOGUE,
    FIXED_JP_DIALOGUE,
    CHOICE
}

/**
 * Complete OCR result for one screenshot.
 * @property lines individual text lines with bounding boxes (for region classification)
 * @property fullText concatenated all-text result (for hashing/dedup and crop fallback)
 * @property engine OCR provider that produced this result
 */
data class OcrResult(
    val lines: List<OcrTextLine>,
    val fullText: String,
    val engine: OcrEngineId
)

internal interface OcrProvider {
    val preferredInputScale: OcrInputScale
        get() = OcrInputScale.X1
    suspend fun warmUp()
    suspend fun recognize(bitmap: Bitmap): OcrResult
    suspend fun recognize(bitmap: Bitmap, contentKind: OcrContentKind): OcrResult = recognize(bitmap)
    suspend fun recognizeChoices(bitmap: Bitmap, buttons: List<Rect>): OcrResult {
        val context = ChoiceOcrContext.create(bitmap, buttons)
        val prepared = context.recognitionBitmap(bitmap)
        return try {
            context.recover(recognize(prepared, OcrContentKind.CHOICE))
        } finally {
            if (prepared !== bitmap && !prepared.isRecycled) prepared.recycle()
        }
    }
    fun close()
}

/**
 * Local OCR facade backed by PaddleOCR PP-OCRv6.
 *
 * The accessibility pipeline depends on this class only so mode-specific OCR
 * handling keeps using the existing [OcrResult] contract.
 */
@Singleton
class OcrEngine @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val diagnosticEventStore: DiagnosticEventStore
) {
    private val tag = "OCR"
    private val providerMutex = Mutex()
    private var activeEngine = ""
    private var activeProvider: OcrProvider? = null

    suspend fun warmUp() {
        try {
            providerMutex.withLock {
                selectedProviderLocked().warmUp()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordOcrFailure(
                level = DiagnosticEventStore.LEVEL_WARNING,
                eventId = "ocr_warmup_failed",
                title = "OCR 预载失败",
                error = e
            )
            throw e
        }
    }

    suspend fun recognize(
        bitmap: Bitmap,
        inputScale: OcrInputScale = OcrInputScale.X1,
        contentKind: OcrContentKind = OcrContentKind.GENERAL,
        choiceBounds: List<Rect> = emptyList()
    ): OcrResult {
        return try {
            providerMutex.withLock {
                require(!bitmap.isRecycled) { "OCR bitmap has been recycled" }
                val provider = selectedProviderLocked()
                val requestedScale = OcrScalePolicy.requestedAdditionalScale(
                    preferredScale = provider.preferredInputScale,
                    inputScale = inputScale
                )
                val additionalScale = OcrScalePolicy.additionalScale(
                    preferredScale = provider.preferredInputScale,
                    inputScale = inputScale,
                    width = bitmap.width,
                    height = bitmap.height
                )
                if (requestedScale > additionalScale) {
                    FgoLogger.warn(
                        tag,
                        "OCR 2x input skipped by pixel budget: " +
                            "engine=$activeEngine input=${bitmap.width}x${bitmap.height} " +
                            "maxPixels=${OcrScalePolicy.MAX_PREPARED_PIXEL_COUNT}"
                    )
                }

                val preparedBitmap = if (additionalScale > 1) {
                    val startedAt = System.currentTimeMillis()
                    Bitmap.createScaledBitmap(
                        bitmap,
                        bitmap.width * additionalScale,
                        bitmap.height * additionalScale,
                        true
                    ).also { prepared ->
                        FgoLogger.debug(
                            tag,
                            "OCR input prepared: engine=$activeEngine " +
                                "${bitmap.width}x${bitmap.height} -> " +
                                "${prepared.width}x${prepared.height}, " +
                                "elapsed=${System.currentTimeMillis() - startedAt}ms"
                        )
                    }
                } else {
                    bitmap
                }

                try {
                    val result = if (contentKind == OcrContentKind.CHOICE && choiceBounds.isNotEmpty()) {
                        provider.recognizeChoices(preparedBitmap, choiceBounds.map { bounds ->
                            Rect(bounds.left * additionalScale, bounds.top * additionalScale,
                                bounds.right * additionalScale, bounds.bottom * additionalScale)
                        })
                    } else provider.recognize(preparedBitmap, contentKind)
                    if (additionalScale > 1) {
                        result.toInputCoordinates(
                            scale = additionalScale,
                            inputWidth = bitmap.width,
                            inputHeight = bitmap.height
                        )
                    } else {
                        result
                    }
                } finally {
                    if (preparedBitmap !== bitmap && !preparedBitmap.isRecycled) {
                        preparedBitmap.recycle()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordOcrFailure(
                level = DiagnosticEventStore.LEVEL_ERROR,
                eventId = "ocr_recognize_failed",
                title = "OCR 识别失败",
                error = e
            )
            throw e
        }
    }

    /**
     * Story Library fast path: one recognition call over fixed bands, with no detection,
     * repair passes, or retries.
     *
     * Returns null when the selected engine cannot do band recognition, when the model
     * fails, or when the read is unusable; the caller then keeps the full pipeline.
     */
    suspend fun recognizeStoryBands(bitmap: Bitmap, bands: List<Rect>): List<StoryBandText?>? {
        if (bands.isEmpty()) return null
        return withContext(Dispatchers.Default) {
            try {
                providerMutex.withLock {
                    require(!bitmap.isRecycled) { "OCR bitmap has been recycled" }
                    val provider = selectedProviderLocked() as? PaddleOcrProvider ?: return@withLock null
                    provider.recognizeStoryBands(bitmap, bands, coroutineContext)
                        .map { result -> result?.let { StoryBandText(it.text, it.confidence) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordOcrFailure(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    eventId = "ocr_story_band_failed",
                    title = "Story OCR 快速识别失败",
                    error = e
                )
                null
            }
        }
    }

    private fun OcrResult.toInputCoordinates(
        scale: Int,
        inputWidth: Int,
        inputHeight: Int
    ): OcrResult {
        return copy(
            lines = lines.map { line ->
                line.copy(
                    boundingBox = Rect(
                        OcrScalePolicy.scaleDownStart(line.boundingBox.left, scale, inputWidth),
                        OcrScalePolicy.scaleDownStart(line.boundingBox.top, scale, inputHeight),
                        OcrScalePolicy.scaleDownEnd(line.boundingBox.right, scale, inputWidth),
                        OcrScalePolicy.scaleDownEnd(line.boundingBox.bottom, scale, inputHeight)
                    ),
                    characterPositions = line.characterPositions.map { it.copy(centerX = it.centerX / scale) }
                )
            }
        )
    }

    private fun selectedProviderLocked(): OcrProvider {
        val existingProvider = activeProvider
        if (existingProvider != null) {
            return existingProvider
        }

        val engine = SettingsRepository.OCR_ENGINE_PADDLE
        val nextProvider = PaddleOcrProvider(appContext)
        activeEngine = engine
        activeProvider = nextProvider
        FgoLogger.info(
            tag,
            "OCR engine selected: ${SettingsRepository.ocrEngineDisplayName(engine)}"
        )
        return nextProvider
    }

    private fun recordOcrFailure(
        level: String,
        eventId: String,
        title: String,
        error: Exception
    ) {
        diagnosticEventStore.record(
            level = level,
            category = DiagnosticEventStore.CATEGORY_OCR,
            eventId = eventId,
            title = title,
            message = error.message.orEmpty().ifBlank { error::class.java.simpleName },
            mode = activeEngine.ifBlank { "unknown" },
            errorCode = error::class.java.simpleName,
            throwable = error
        )
    }
}
