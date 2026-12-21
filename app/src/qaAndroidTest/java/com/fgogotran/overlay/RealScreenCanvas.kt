package com.fgogotran.overlay

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject

/**
 * Record sizes in physical pixels at the actual Android draw calls. Shadow and
 * foreground passes share geometry, so record each adjacent identical pair once.
 * Do not retain any rendered strings in the report.
 */
internal class RealScreenCanvas : Canvas() {
    var faces: Map<Typeface, String> = emptyMap()
    private val strings = mutableMapOf<Int, String>()
    var draws = JSONArray()
        private set
    private var previous: String? = null

    fun resetDraws() {
        draws = JSONArray()
        strings.clear()
        previous = null
    }

    override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
        record("text", x, y, paint, paint.measureText(text), text)
        super.drawText(text, x, y, paint)
    }

    override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
        record("dot", cx, cy, paint, radius * 2)
        super.drawCircle(cx, cy, radius, paint)
    }

    private fun record(kind: String, x: Float, y: Float, paint: Paint, width: Float, text: String? = null) {
        val entry = JSONObject().put("kind", kind).put("x", x.toDouble()).put("y", y.toDouble())
            .put("fontPx", paint.textSize.toDouble()).put("width", width.toDouble())
            .put("color", "#%06X".format(paint.color and 0xffffff))
        if (text != null) {
            val bounds = Rect()
            paint.getTextBounds(text, 0, text.length, bounds)
            entry.put("face", faces[paint.typeface] ?: "unknown")
                .put("glyphBox", JSONArray(listOf(x + bounds.left, y + bounds.top, x + bounds.right, y + bounds.bottom)))
                .put("missingGlyph", text.codePoints().anyMatch { cp ->
                    !Character.isWhitespace(cp) && !paint.hasGlyph(String(Character.toChars(cp)))
                })
        }
        val key = entry.toString() + text
        if (previous != key) {
            if (text != null) strings[draws.length()] = text
            draws.put(entry)
        }
        previous = key
    }

    // Check content after line wrapping without persisting the drawn strings.
    fun matches(bounds: Rect, color: String, expected: String): Boolean {
        val actual = strings.keys.sorted().joinToString("") { i ->
            val draw = draws.getJSONObject(i)
            if (draw.getString("color") == color &&
                bounds.contains(draw.getInt("x"), draw.getInt("y"))) strings.getValue(i) else ""
        }
        return actual.filterNot { it.isWhitespace() } == expected.filterNot { it.isWhitespace() }
    }

    // Bilingual choices rasterize onto a separate small bitmap before compositing.
    // Inspect their frozen selection echo commands on a detached canvas, never
    // drawing over the overlay that the renderer just produced.
    fun observeBilingualChoices(choices: List<ChoiceRenderRegion>) {
        if (choices.isEmpty()) return
        val field = ChoiceSelectionVisualPlan::class.java.getDeclaredField("drawText").apply { isAccessible = true }
        val detached = RealScreenCanvas().also { it.faces = faces }
        for (choice in choices) {
            @Suppress("UNCHECKED_CAST")
            val replay = field.get(checkNotNull(choice.selectionVisual)) as (Canvas) -> Unit
            replay(detached)
        }
        for (i in 0 until detached.draws.length()) {
            detached.strings[i]?.let { strings[draws.length()] = it }
            draws.put(detached.draws.getJSONObject(i).put("source", "selectionEcho"))
        }
    }
}
