package com.fgogotran.overlay

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Procedural replica of native FGO's tap diamond burst (emerald 8-diamond hollow ring transitioning
 * into layered cyan/cobalt/indigo diamonds with additive blending), drawn clipped strictly inside
 * opaque choice plates so tapping a translated choice does not swallow the game's tap feedback.
 */
internal class ChoiceTapEffect(
    val centerX: Float,
    val centerY: Float,
    val scale: Float,
    seed: Int = 0
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        blendMode = BlendMode.PLUS
    }
    private val perimeterShift = ((seed and 0xFF) / 256f) * 4f
    private val effectiveScale = scale.coerceAtLeast(0.25f)
    private val maxRadiusPx = MAX_RADIUS_REF * effectiveScale

    fun isActive(elapsedMs: Long): Boolean = elapsedMs in 0L until DURATION_MS

    fun intersects(bounds: RectF): Boolean =
        centerX + maxRadiusPx > bounds.left &&
            centerX - maxRadiusPx < bounds.right &&
            centerY + maxRadiusPx > bounds.top &&
            centerY - maxRadiusPx < bounds.bottom

    fun draw(canvas: Canvas, elapsedMs: Long, alphaScale: Float = 1f) {
        if (!isActive(elapsedMs)) return
        val clampedScale = alphaScale.coerceIn(0f, 1f)
        if (clampedScale <= 0.004f) return

        drawSoftAura(canvas, elapsedMs, clampedScale)
        drawGreenDiamondRing(canvas, elapsedMs, clampedScale)
        drawBlueScatteredDiamonds(canvas, elapsedMs, clampedScale)
    }

    private fun drawSoftAura(canvas: Canvas, elapsedMs: Long, alphaScale: Float) {
        if (elapsedMs > AURA_DURATION_MS) return
        val u = elapsedMs.toFloat() / AURA_DURATION_MS.toFloat()
        val eased = 1f - (1f - u) * (1f - u)
        val half = lerp(38f, 64f, eased) * effectiveScale
        val alpha = (38f * (1f - u) * alphaScale).roundToInt().coerceIn(0, 255)
        drawDiamond(canvas, centerX, centerY, half, 10, 225, 115, alpha)
    }

    private fun drawGreenDiamondRing(canvas: Canvas, elapsedMs: Long, alphaScale: Float) {
        if (elapsedMs > GREEN_RING_DURATION_MS) return
        val u = elapsedMs.toFloat() / GREEN_RING_DURATION_MS.toFloat()
        val eased = 1f - (1f - u).toDouble().pow(1.8).toFloat()
        val radius = lerp(25f, 78f, eased) * effectiveScale
        val half = lerp(12.5f, 11.0f, u) * effectiveScale
        val r: Int
        val g: Int
        val b: Int
        val baseAlpha: Float
        if (u < 0.35f) {
            val p = u / 0.35f
            r = lerp(6f, 16f, p).roundToInt()
            g = lerp(245f, 205f, p).roundToInt()
            b = lerp(92f, 110f, p).roundToInt()
            baseAlpha = lerp(235f, 205f, p)
        } else {
            val p = (u - 0.35f) / 0.65f
            r = lerp(16f, 12f, p).roundToInt()
            g = lerp(205f, 110f, p).roundToInt()
            b = lerp(110f, 108f, p).roundToInt()
            baseAlpha = 205f * (1f - p).toDouble().pow(1.5).toFloat()
        }
        val alpha = (baseAlpha * alphaScale).roundToInt().coerceIn(0, 255)
        if (alpha <= 0) return

        val diag = radius * 0.5f
        drawDiamond(canvas, centerX, centerY - radius, half, r, g, b, alpha)
        drawDiamond(canvas, centerX + radius, centerY, half, r, g, b, alpha)
        drawDiamond(canvas, centerX, centerY + radius, half, r, g, b, alpha)
        drawDiamond(canvas, centerX - radius, centerY, half, r, g, b, alpha)
        drawDiamond(canvas, centerX + diag, centerY - diag, half, r, g, b, alpha)
        drawDiamond(canvas, centerX + diag, centerY + diag, half, r, g, b, alpha)
        drawDiamond(canvas, centerX - diag, centerY + diag, half, r, g, b, alpha)
        drawDiamond(canvas, centerX - diag, centerY - diag, half, r, g, b, alpha)
    }

    private fun drawBlueScatteredDiamonds(canvas: Canvas, elapsedMs: Long, alphaScale: Float) {
        for (spec in BLUE_DIAMONDS) {
            val dt = elapsedMs - spec.birthMs
            if (dt < 0L || dt >= spec.lifeMs) continue
            val u = dt.toFloat() / spec.lifeMs.toFloat()
            val easedR = 1f - (1f - u).toDouble().pow(1.6).toFloat()
            val radius = lerp(spec.rStart, spec.rEnd, easedR) * effectiveScale
            val s = (spec.perimeterPos + perimeterShift) % 4f
            val dx: Float
            val dy: Float
            when {
                s < 1f -> { dx = radius * s; dy = -radius * (1f - s) }
                s < 2f -> { val t = s - 1f; dx = radius * (1f - t); dy = radius * t }
                s < 3f -> { val t = s - 2f; dx = -radius * t; dy = radius * (1f - t) }
                else -> { val t = s - 3f; dx = -radius * (1f - t); dy = -radius * t }
            }
            val px = centerX + dx
            val py = centerY + dy

            val grow = (u / 0.42f).coerceAtMost(1f).toDouble().pow(0.7).toFloat()
            val half = spec.maxHalf * lerp(0.28f, 1f, grow) * lerp(1f, 1.15f, u) * effectiveScale

            val r: Float
            val g: Float
            val b: Float
            val baseAlpha: Float
            when {
                u < 0.28f -> {
                    val p = u / 0.28f
                    r = lerp(105f, 76f, p)
                    g = lerp(198f, 102f, p)
                    b = lerp(255f, 232f, p)
                    baseAlpha = lerp(90f, 198f, p)
                }
                u < 0.62f -> {
                    val p = (u - 0.28f) / 0.34f
                    r = lerp(76f, 62f, p)
                    g = lerp(102f, 66f, p)
                    b = lerp(232f, 205f, p)
                    baseAlpha = lerp(198f, 158f, p)
                }
                else -> {
                    val p = (u - 0.62f) / 0.38f
                    r = lerp(62f, 38f, p)
                    g = lerp(66f, 28f, p)
                    b = lerp(205f, 130f, p)
                    baseAlpha = 158f * (1f - p).toDouble().pow(1.6).toFloat()
                }
            }
            val outerAlpha = (baseAlpha * 0.52f * alphaScale).roundToInt().coerceIn(0, 255)
            val innerAlpha = (baseAlpha * 0.72f * alphaScale).roundToInt().coerceIn(0, 255)
            drawDiamond(canvas, px, py, half, r.roundToInt(), g.roundToInt(), b.roundToInt(), outerAlpha)
            drawDiamond(
                canvas, px, py, half * 0.60f,
                lerp(r, 195f, 0.32f).roundToInt(),
                lerp(g, 222f, 0.32f).roundToInt(),
                lerp(b, 255f, 0.32f).roundToInt(),
                innerAlpha
            )
        }
    }

    private fun drawDiamond(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        half: Float,
        r: Int,
        g: Int,
        b: Int,
        alpha: Int
    ) {
        if (alpha <= 0 || half < 0.75f) return
        paint.color = Color.argb(alpha, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(45f)
        canvas.drawRect(-half, -half, half, half, paint)
        canvas.restore()
    }

    private class DiamondSpec(
        val perimeterPos: Float,
        val rStart: Float,
        val rEnd: Float,
        val birthMs: Long,
        val lifeMs: Long,
        val maxHalf: Float
    )

    companion object {
        const val DURATION_MS = 360L
        private const val AURA_DURATION_MS = 130L
        private const val GREEN_RING_DURATION_MS = 165L
        private const val MAX_RADIUS_REF = 130f

        // Organically clustered along the 4 edges of the 45-deg diamond (0..4 perimeter) so
        // nearby pairs overlap additively just like native FGO's blue-violet diamond burst.
        private val BLUE_DIAMONDS = arrayOf(
            DiamondSpec(0.18f, 66f, 88f, 15L, 285L, 14.5f),
            DiamondSpec(0.32f, 74f, 98f, 35L, 305L, 17.5f),
            DiamondSpec(0.76f, 64f, 84f, 22L, 280L, 13.5f),
            DiamondSpec(1.16f, 70f, 94f, 42L, 295L, 16.5f),
            DiamondSpec(1.58f, 68f, 90f, 26L, 290L, 14.0f),
            DiamondSpec(1.74f, 76f, 100f, 52L, 305L, 18.0f),
            DiamondSpec(2.24f, 66f, 88f, 18L, 280L, 13.5f),
            DiamondSpec(2.68f, 72f, 96f, 45L, 295L, 17.0f),
            DiamondSpec(3.12f, 68f, 92f, 30L, 290L, 15.5f),
            DiamondSpec(3.30f, 76f, 98f, 60L, 300L, 16.5f),
            DiamondSpec(3.78f, 66f, 88f, 38L, 285L, 14.5f)
        )

        private fun lerp(start: Float, end: Float, t: Float): Float = start + (end - start) * t
    }
}
