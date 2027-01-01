package com.fgogotran.overlay

import android.graphics.Bitmap
import com.fgogotran.accessibility.FgoAccessibilityService
import com.fgogotran.story.StoryFramePixels
import com.fgogotran.translation.FgoDialogueSymbols
import com.fgogotran.translation.GlossaryOcrCorrection
import com.fgogotran.translation.SceneTranslateInput
import com.fgogotran.translation.TextNormalizer
import com.fgogotran.translation.TranslationMode
import com.fgogotran.translation.TranslationTrigger
import com.fgogotran.translation.Translator
import com.fgogotran.util.framePixels
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.fgogotran.translation.SceneTranslateResult
import com.fgogotran.translation.TranslateResult
import org.json.JSONArray
import org.json.JSONObject

internal class NativeScans(private val service: FgoAccessibilityService) {
    private val type = FgoAccessibilityService::class.java
    private val detector get() = service.backgroundDetector
    private fun method(name: String) = type.declaredMethods.single { it.name == name }.apply { isAccessible = true }
    private val fallback by lazy { method("dialogueCompleteWithFallback") }
    private val auto by lazy { method("scanAutoScene") }
    private val semi by lazy { method("scanSemiAutoStoryScene") }
    private val manual by lazy { method("scanManualScene") }

    suspend fun correct(rows: JSONArray) {
        val translator = service.translator
        fun sourceMethod(name: String) = Translator::class.java.declaredMethods.single { it.name == name }
            .apply { isAccessible = true }
        val player = sourceMethod("correctPlayerNameOcr")
        val correct = sourceMethod("correctGlossaryOcrSource")
        suspend fun corrected(id: String, source: String): String {
            var text = TextNormalizer.normalizeForTranslation(source)
            if (id == "dialogue") {
                text = FgoDialogueSymbols.normalizePauseDots(FgoDialogueSymbols.normalizeLeadingOcrDash(text))
            }
            val input = player.invoke(translator, text, "", id) as String
            val result = suspendCoroutineUninterceptedOrReturn<GlossaryOcrCorrection> { continuation ->
                correct.invoke(translator, input, "", id, id == "name", continuation)
            }
            return TextNormalizer.stripRubyAnnotations(result.text)
        }
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            for (mode in TranslationMode.entries) {
                val scan = row.optJSONObject(mode.name) ?: continue
                val result = JSONObject()
                scan.put("corrected", result)
                val source = scan.optJSONObject("source") ?: continue
                for (key in source.keys()) result.put(key, corrected(key, source.getString(key)))
            }
        }
    }

    fun field(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    suspend fun capture(): Bitmap? = suspendCoroutineUninterceptedOrReturn { continuation ->
        method("takeScreenshotCompat").invoke(service, "QA", false, continuation)
    }

    suspend fun scan(source: Bitmap, row: JSONObject, mode: TranslationMode): Any? =
        withContext(Dispatchers.Main) { scanOnMain(source, row, mode) }

    private suspend fun scanOnMain(source: Bitmap, row: JSONObject, mode: TranslationMode): Any? {
        val regions = FgoViewportLayout.regionsForScreen(source.width, source.height)
        val result = JSONObject()
        val attempts = JSONArray()
        row.put(mode.name, result.put("attempts", attempts))
        val version = withContext(Dispatchers.Main) {
            method("cancelCurrentTranslation").invoke(service, false)
            TranslationTrigger.setTranslationMode(mode)
            field(service, "stopVersion") as Long
        }
        var sceneFound: Any? = null
        val start = System.nanoTime()
        try {
            val isAuto = mode != TranslationMode.MANUAL
            for (index in 1..(if (isAuto) 3 else 1)) {
                val pixels = source.framePixels()
                val frame = StoryFramePixels(pixels)
                val marker = detector.dialogueCompleteMarkerReport(source, regions.dialogueComplete, pixels)
                val recovered = isAuto && !marker.shapeVisible &&
                    fallback.invoke(service, source, regions, marker, pixels) as Boolean
                val attempt = JSONObject().put("strict", marker.shapeVisible)
                    .put("evidence", marker.evidence).put("fallback", recovered)
                attempts.put(attempt)
                val outcome = try {
                    suspendCoroutineUninterceptedOrReturn<Any> { continuation ->
                        when (mode) {
                            TranslationMode.AUTO -> auto.invoke(service, source, regions, source.width, source.height,
                                marker.shapeVisible || recovered, recovered, version, frame, null, continuation)
                            TranslationMode.SEMI_AUTO -> semi.invoke(service, source, regions, source.width,
                                source.height, marker.shapeVisible || recovered, recovered, frame, continuation)
                            TranslationMode.MANUAL -> manual.invoke(service, source, regions, marker.shapeVisible, frame, continuation)
                        }
                    }
                } finally {
                    frame.clear()
                }
                val status = outcome.javaClass.simpleName
                attempt.put("result", status)
                if (isAuto && status != "Ready") {
                    if (status == "Waiting" && !marker.shapeVisible && marker.evidence && !recovered) continue
                    break
                }
                val scene = field(outcome, "sceneSource") ?: break
                val request = field(scene, "input") as SceneTranslateInput
                val text = JSONObject()
                val body = JSONObject()
                fun record(id: String, value: String?) {
                    if (value == null) return
                    text.put(id, value)
                    body.put(id, TextNormalizer.stripRubyAnnotations(value))
                }
                record("name", request.name)
                record("dialogue", request.dialogue)
                request.choices.forEachIndexed { i, s -> record("choice" + (i + 1), s) }
                sceneFound = scene
                result.put("source", text).put("body", body)
                break
            }
        } finally {
            result.put("ms", (System.nanoTime() - start) / 1_000_000.0)
        }
        return sceneFound
    }

    @Suppress("UNCHECKED_CAST")
    fun instructions(image: Bitmap, scene: Any, case: JSONObject): List<RenderInstruction> {
        val request = field(scene, "input") as SceneTranslateInput
        val regions = case.getJSONArray("regions")
        val fixed = List(regions.length()) { regions.getJSONObject(it) }.associate {
            it.getString("id") to TranslateResult(it.getJSONObject("translations").getString("zh-Hant"),
                "fixture", false, "zh-Hant")
        }
        val count = case.getInt("count")
        require(request.choices.size == count) { "Incorrect choice count" }
        val isChoiceCase = count > 0
        val result = if (isChoiceCase) {
            check(request.name == null && request.dialogue == null) { "Manual choice scan leaked dialogue or name" }
            SceneTranslateResult(null, null,
                request.choices.indices.map { fixed.getValue("choice" + (it + 1)) })
        } else {
            SceneTranslateResult(fixed["name"], fixed["dialogue"], emptyList())
        }
        val instructions = method("buildRenderInstructions").invoke(service, image, scene, result) as List<RenderInstruction>
        // Judge region coverage against the strict manual target, independently of the OCR result.
        val expected = List(regions.length()) { regions.getJSONObject(it) }
            .filter { if (isChoiceCase) it.getString("id").startsWith("choice") else !it.getString("id").startsWith("choice") }
            .filter { it.getString("text").any(Char::isLetterOrDigit) }
        val choices = expected.count { it.getString("id").startsWith("choice") }
        val dialogue = expected.any { it.getString("id") == "dialogue" }
        check(instructions.count { it.region.region == TextRegion.CHOICE_BUTTON } == choices)
        check(instructions.any { it.region.region == TextRegion.DIALOGUE_BOX } == dialogue)
        if (choices == 0 && !dialogue) {
            check(instructions.isEmpty() && method("sceneHasRequiredTranslation").invoke(service, scene) == false)
        }
        return instructions
    }
}
