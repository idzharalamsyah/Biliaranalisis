package com.belajar.biliar

import kotlin.math.*

/** Estimasi geometri edukatif dari garis bidik putih yang terlihat di layar. */
data class GuideResult(
    val cueX: Float, val cueY: Float,
    val targetX: Float, val targetY: Float,
    val contactX: Float, val contactY: Float,
    val objectDx: Float, val objectDy: Float,
    val cueDx: Float, val cueDy: Float,
    val confidence: Float
)

object GuideDetector {
    private fun isGuideWhite(f: Frame, x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= f.w || y >= f.h) return false
        val i = y * f.stride + x * 4
        val r = f.px[i].toInt() and 255
        val g = f.px[i + 1].toInt() and 255
        val b = f.px[i + 2].toInt() and 255
        val hi = max(r, max(g, b))
        val lo = min(r, min(g, b))
        return hi >= 205 && lo >= 145 && hi - lo <= 90
    }

    fun detect(f: Frame, table: Table, tracks: List<Tracker.Track>): GuideResult? {
        val cue = tracks.filter { it.white > .62f }.maxByOrNull { it.white } ?: return null
        val others = tracks.filter { it !== cue }
        if (others.isEmpty()) return null
        var bestAngle = -1
        var bestRun = 0
        for (deg in 0 until 360 step 2) {
            val a = Math.toRadians(deg.toDouble())
            val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
            val tx = if (dx > 0f) (table.right - cue.x) / dx else if (dx < 0f) (table.left - cue.x) / dx else Float.MAX_VALUE
            val ty = if (dy > 0f) (table.bottom - cue.y) / dy else if (dy < 0f) (table.top - cue.y) / dy else Float.MAX_VALUE
            val maxRay = min(tx, ty).coerceAtLeast(0f)
            var run = 0; var longest = 0; var misses = 0
            var s = cue.r * 1.15f
            while (s < maxRay) {
                val fx = cue.x + dx * s; val fy = cue.y + dy * s
                if (others.any { hypot(it.x - fx, it.y - fy) < it.r * .9f }) break
                val x = fx.roundToInt(); val y = fy.roundToInt()
                var hit = false
                for (off in -1..1) {
                    if (isGuideWhite(f, (x - dy * off).roundToInt(), (y + dx * off).roundToInt())) {
                        hit = true; break
                    }
                }
                if (hit) { run++; misses = 0; longest = max(longest, run) }
                else { misses++; if (misses > 2) run = 0 }
                s += 1f
            }
            if (longest > bestRun) { bestRun = longest; bestAngle = deg }
        }
        if (bestAngle < 0 || bestRun < max(5, (cue.r * 2.2f).toInt())) return null
        val a = Math.toRadians(bestAngle.toDouble())
        val dx = cos(a).toFloat(); val dy = sin(a).toFloat()

        var target: Tracker.Track? = null
        var projectionBest = Float.MAX_VALUE
        var perpBest = 0f
        for (ball in others) {
            val rx = ball.x - cue.x; val ry = ball.y - cue.y
            val projection = rx * dx + ry * dy
            if (projection <= cue.r) continue
            val perp = abs(rx * dy - ry * dx)
            if (perp <= cue.r + ball.r && projection < projectionBest) {
                target = ball; projectionBest = projection; perpBest = perp
            }
        }
        val obj = target ?: return null
        val sumR = cue.r + obj.r
        val travel = (projectionBest - sqrt((sumR * sumR - perpBest * perpBest).coerceAtLeast(0f))).coerceAtLeast(cue.r)
        val cx = cue.x + dx * travel; val cy = cue.y + dy * travel
        var nx = obj.x - cx; var ny = obj.y - cy
        val nLen = hypot(nx, ny)
        if (nLen < .001f) return null
        nx /= nLen; ny /= nLen
        val dot = dx * nx + dy * ny
        val tx = dx - dot * nx; val ty = dy - dot * ny
        val tLen = hypot(tx, ty)
        val confidence = (bestRun / (cue.r * 5f)).coerceIn(0f, 1f)
        return GuideResult(cue.x, cue.y, obj.x, obj.y, cx, cy, nx, ny,
            if (tLen > .001f) tx / tLen else 0f,
            if (tLen > .001f) ty / tLen else 0f, confidence)
    }
}
