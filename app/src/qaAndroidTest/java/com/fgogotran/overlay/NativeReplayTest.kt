package com.fgogotran.overlay

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.fgogotran.accessibility.FgoAccessibilityService
import com.fgogotran.runner.FgoRunnerService
import com.fgogotran.runner.RunnerSessionContext
import com.fgogotran.terminology.TermDatabase
import com.fgogotran.translation.TranslationMode
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

/** Only included in the isolated instrumentation APK. The player has the pixels alone. */
class NativeReplayTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val automation by lazy {
        inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    }
    private val player = "com.fgogotran.replay"
    private val folder by lazy { File(app.filesDir, "qa-output") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    @Test fun replay() = runBlocking {
        check(app.packageName == "com.fgogotran.qa" && TermDatabase.hasUsableDb(app))
        val cases = JSONArray(File(app.filesDir, "qa.json").readText())
        check(cases.length() > 0 && folder.mkdir())
        File(folder, "renders").mkdir()
        File(folder, "display").mkdir()
        val component = app.packageName + "/" + FgoAccessibilityService::class.java.name
        shell("settings put secure enabled_accessibility_services $component")
        shell("settings put secure accessibility_enabled 1")
        val service = withTimeout(20000) {
            while (FgoAccessibilityService.instance == null) delay(100)
            requireNotNull(FgoAccessibilityService.instance)
        }
        service.settingsRepository.setForegroundTestOverrideEnabled(true)
        val gate = FgoRunnerService.sessionGate
        val token = gate.beginSession()
        val scans = NativeScans(service)
        try {
            withContext(Dispatchers.Main) {
                // The shipping service ignores its own package. The QA suffix would
                // otherwise make the overlay look like a change of foreground app.
                service.serviceInfo = service.serviceInfo.apply { packageNames = arrayOf(player) }
                service.startRunnerSession(token)
            }
            val stamp = scans.field(service, "runnerContext") as RunnerSessionContext
            // Block competing automatic polling. Drive each scan once with the bound session.
            withTimeout(15000) {
                while (scans.field(service, "detectionJob") == null) delay(50)
                (scans.field(service, "detectionJob") as Job).cancelAndJoin()
            }
            withContext(stamp + Dispatchers.Default) {
                service.ocrEngine.warmUp()
                runCases(cases, service, scans)
            }
        } finally {
            withContext(Dispatchers.Main) { service.stopRunnerSession(token) }
            gate.endSession(token)
            shell("wm size reset")
        }
        Unit
    }

    private suspend fun runCases(cases: JSONArray, service: FgoAccessibilityService, scans: NativeScans) {
        val measurements = JSONArray()
        val decisions = JSONArray()
        val drawing = NativeDrawing(service)
        val renderer = OverlayRenderer(service)
        var currentSize = 2340 to 1080
        try {
            for (i in 0 until cases.length()) {
                val case = cases.getJSONObject(i)
                val id = case.getString("id")
                val index = case.getInt("frame")
                android.util.Log.i("FgoQaFrame", "start $i $id")
                val size = case.getJSONArray("size")
                val targetSize = size.getInt(0) to size.getInt(1)
                if (currentSize != targetSize) {
                    currentSize = targetSize
                    shell("wm size ${targetSize.second}x${targetSize.first}")
                    delay(900)
                }
                val original = capture(index, scans, service, case)
                try {
                    val row = JSONObject().put("id", id)
                    decisions.put(row)
                    scans.scan(original, row, TranslationMode.AUTO)
                    scans.scan(original, row, TranslationMode.SEMI_AUTO)
                    val measurement = drawing.measure(original, case, folder, index)
                    measurements.put(measurement)
                    if (case.getJSONArray("regions").length() > 0) {
                        val manual = scans.scan(original, row, TranslationMode.MANUAL)
                        try {
                            val expectsManual = case.getInt("count") > 0 || case.optBoolean("diamond", true)
                            val instructions = if (expectsManual) {
                                scans.instructions(original, requireNotNull(manual), case)
                            } else {
                                check(manual == null) { "Manual scan must skip dialogue without continue diamond" }
                                emptyList()
                            }
                            display(service, renderer, original, instructions, id)
                            measurement.put("display", if (instructions.isEmpty()) "unchanged" else "overlay")
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            measurement.put("displayError", e.javaClass.simpleName)
                            android.util.Log.e("FgoQaFrame", "display failed $id", e)
                        } finally {
                            withContext(Dispatchers.Main) { service.translationOverlay.hide() }
                        }
                    }
                } finally { original.recycle() }
            }
            scans.correct(decisions)
            File(folder, "results.json").writeText(measurements.toString())
            File(folder, "android-results.json").writeText(decisions.toString())
        } finally {
            renderer.releaseBuffers()
            drawing.release()
        }
    }

    private suspend fun capture(index: Int, scans: NativeScans, service: FgoAccessibilityService, case: JSONObject): Bitmap {
        val expected = app.createPackageContext(player, 0).assets.open("frames/$index.img").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            if (case.optBoolean("tap")) {
                shell("input tap 650 380")
            } else {
                val list = case.optJSONArray("playlist") ?: JSONArray().put(index)
                val frames = (0 until list.length()).joinToString(",") { list.getInt(it).toString() }
                shell("am start -n $player/.ReplayActivity --eia frames $frames")
            }
            delay(150)
            var error = Double.MAX_VALUE
            repeat(8) {
                val frame = scans.capture() ?: return@repeat
                val foreground = requireNotNull(scans.field(service, "foregroundTestOverride"))
                error = difference(expected, frame)
                if (error <= 0.6 && scans.field(foreground, "externalPackageName") == player &&
                    automation.rootInActiveWindow?.packageName?.toString() == player) {
                    return frame
                }
                frame.recycle()
            }
            error("Accessibility capture mismatch at $index, RGB error $error, foreground=" +
                scans.field(requireNotNull(scans.field(service, "foregroundTestOverride")), "externalPackageName"))
        } finally { expected.recycle() }
    }

    private suspend fun display(service: FgoAccessibilityService, renderer: OverlayRenderer,
                                source: Bitmap, instructions: List<RenderInstruction>, id: String) {
        val expected = source.copy(Bitmap.Config.ARGB_8888, true)
        try {
            val tolerance = if (instructions.isEmpty()) {
                // Punctuation-only story text must leave the underlying game untouched.
                check(!service.translationOverlay.isShowing())
                0.15
            } else {
                val dialogue = mutableListOf<Rect>()
                val result = renderer.renderWithChoices(source, instructions, dialogue)
                withContext(Dispatchers.Main) {
                    check(service.translationOverlay.updateStoryImage(result.bitmap, result.choices,
                        instructions.size > result.choices.size, dialogue))
                }
                Canvas(expected).drawBitmap(result.bitmap, null, Rect(0, 0, source.width, source.height), null)
                val change = difference(source, expected)
                check(change > 0.02)
                minOf(change * 0.2, 0.8)
            }
            repeat(5) {
                delay(110)
                val screen = automation.takeScreenshot() ?: return@repeat
                try {
                    val error = difference(expected, screen)
                    if (it == 4) android.util.Log.e("FgoQaFrame", "composition error $error, tolerance $tolerance")
                    if (error < tolerance) {
                        File(folder, "display/$id.jpg").outputStream().buffered().use {
                            check(screen.compress(Bitmap.CompressFormat.JPEG, 95, it))
                        }
                        return
                    }
                } finally { screen.recycle() }
            }
            error("Overlay missing or shifted")
        } finally { expected.recycle() }
    }

    private fun difference(a: Bitmap, b: Bitmap): Double {
        if (a.width != b.width || a.height != b.height) return Double.MAX_VALUE
        var count = 0
        var total = 0L
        for (y in 4 until a.height step 11) for (x in 4 until a.width step 11) {
            val first = a.getPixel(x, y)
            val second = b.getPixel(x, y)
            for (shift in 0..16 step 8) {
                total += abs((first shr shift and 255) - (second shr shift and 255))
                count++
            }
        }
        return total.toDouble() / count
    }
}
