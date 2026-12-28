package com.belajar.biliar

import kotlin.math.*

// Deteksi meja dan bola. Sengaja tanpa kelas Android supaya bisa diuji di komputer.

/** Gambar layar RGBA, tata letaknya sama dengan buffer ImageReader. */
class Frame(val px: ByteArray, val w: Int, val h: Int, val stride: Int)

class Table(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Float, y: Float) = x >= left && x <= right && y >= top && y <= bottom
}

class Ball(val x: Float, val y: Float, val r: Float,
           val red: Float, val green: Float, val blue: Float, val white: Float)

/** hue 0..360, saturasi 0..1, kecerahan 0..1 */
fun hsv(r: Int, g: Int, b: Int): FloatArray {
    val mx = max(r, max(g, b))
    val d = mx - min(r, min(g, b))
    var h = 0f
    if (d > 0) {
        h = when (mx) {
            r -> 60f * (g - b) / d
            g -> 60f * (b - r) / d + 120f
            else -> 60f * (r - g) / d + 240f
        }
        if (h < 0) h += 360f
    }
    return floatArrayOf(h, if (mx == 0) 0f else d.toFloat() / mx, mx / 255f)
}

private fun hueDiff(a: Float, b: Float): Float {
    val d = abs(a - b) % 360f
    return if (d > 180f) 360f - d else d
}

/** Warna kain meja sebagai tabel siap pakai 32x32x32. */
class Felt(val hue: Float) {
    private val lut = BooleanArray(32768) { k ->
        val c = hsv((k shr 10) * 8 + 4, ((k shr 5) and 31) * 8 + 4, (k and 31) * 8 + 4)
        c[1] >= .5f && c[2] >= .25f && hueDiff(c[0], hue) <= 13f
    }

    fun at(f: Frame, x: Int, y: Int): Boolean {
        val i = y * f.stride + x * 4
        return lut[((f.px[i].toInt() and 255) shr 3 shl 10) or
            ((f.px[i + 1].toInt() and 255) shr 3 shl 5) or
            ((f.px[i + 2].toInt() and 255) shr 3)]
    }

    /** Bagian area yang berwarna kain (dicek per 6 piksel). */
    fun coverage(f: Frame, t: Table): Float {
        var all = 0
        var felt = 0
        var y = max(0, t.top.toInt())
        while (y < min(f.h, t.bottom.toInt())) {
            var x = max(0, t.left.toInt())
            while (x < min(f.w, t.right.toInt())) {
                all++
                if (at(f, x, y)) felt++
                x += 6
            }
            y += 6
        }
        return if (all == 0) 0f else felt.toFloat() / all
    }
}

object TableDetector {
    /** Warna-warna dominan di dalam area, yang paling banyak lebih dulu. */
    private fun hues(f: Frame, x0: Int, y0: Int, x1: Int, y1: Int): List<Float> {
        val count = IntArray(72)
        val sum = FloatArray(72)
        for (y in y0 until y1 step 4) for (x in x0 until x1 step 4) {
            val i = y * f.stride + x * 4
            val c = hsv(f.px[i].toInt() and 255, f.px[i + 1].toInt() and 255, f.px[i + 2].toInt() and 255)
            if (c[1] >= .5f && c[2] >= .25f) {
                val b = (c[0] / 5).toInt() % 72
                count[b]++
                sum[b] += c[0]
            }
        }
        fun around(b: Int) = count[(b + 71) % 72] + count[b] + count[(b + 1) % 72]
        val out = ArrayList<Float>()
        for (b in (0 until 72).sortedByDescending { around(it) }) {
            if (out.size >= 3 || count[b] == 0) continue
            // rata-rata tiga kelompok yang bersebelahan (hindari lompatan 360 -> 0)
            var n = 0
            var s = 0f
            for (d in -1..1) {
                val k = (b + d + 72) % 72
                if (count[k] == 0) continue
                var hue = sum[k] / count[k]
                if (hue - b * 5 > 180) hue -= 360f
                if (b * 5 - hue > 180) hue += 360f
                s += hue * count[k]
                n += count[k]
            }
            val hue = (s / n + 360f) % 360f
            if (out.none { hueDiff(it, hue) < 15f }) out.add(hue)
        }
        return out
    }

    /** Untuk mode manual: pakai warna kain paling dominan di dalam kotak. */
    fun feltInside(f: Frame, t: Table): Felt? = hues(f,
        t.left.toInt().coerceIn(0, f.w), t.top.toInt().coerceIn(0, f.h),
        t.right.toInt().coerceIn(0, f.w), t.bottom.toInt().coerceIn(0, f.h))
        .firstOrNull()?.let { Felt(it) }

    fun detect(f: Frame): Pair<Table, Felt>? {
        for (hue in hues(f, 0, 0, f.w, f.h)) {
            val felt = Felt(hue)
            val table = find(f, felt)
            if (table != null) return Pair(table, felt)
        }
        return null
    }

    private fun longestRun(v: IntArray, gap: Int): Pair<Int, Int>? {
        var peak = 0
        for (n in v) peak = max(peak, n)
        if (peak == 0) return null
        val need = peak / 4
        var best: Pair<Int, Int>? = null
        var start = -1
        var last = -1
        for (i in v.indices) {
            if (v[i] <= need) continue
            if (start < 0 || i - last > gap) start = i
            last = i
            val b = best
            if (b == null || last - start > b.second - b.first) best = Pair(start, last)
        }
        return best
    }

    private fun value(f: Frame, x: Int, y: Int): Int {
        val i = y.coerceIn(0, f.h - 1) * f.stride + x.coerceIn(0, f.w - 1) * 4
        return max(f.px[i].toInt() and 255, max(f.px[i + 1].toInt() and 255, f.px[i + 2].toInt() and 255))
    }

    // Dari tepi luar ke dalam, cari lompatan kecerahan terbesar = batas bantalan dan kain
    private fun edge(f: Frame, vertical: Boolean, from: Int, dir: Int, a0: Int, a1: Int, depth: Int): Int? {
        val found = ArrayList<Int>()
        for (k in 1..19) {
            val a = a0 + (a1 - a0) * k / 20
            var best = 0
            var pos = from
            for (d in 3 until depth) {
                val p = from + dir * d
                val step = if (vertical) abs(value(f, p + dir, a) - value(f, p - dir, a))
                else abs(value(f, a, p + dir) - value(f, a, p - dir))
                if (step > best) {
                    best = step
                    pos = p
                }
            }
            if (best > 40) found.add(pos)
        }
        if (found.size < 7) return null
        found.sort()
        return found[found.size / 2]
    }

    private fun find(f: Frame, felt: Felt): Table? {
        val cols = IntArray(f.w)
        val mask = BooleanArray(f.w * f.h)
        for (y in 0 until f.h) for (x in 0 until f.w) if (felt.at(f, x, y)) {
            mask[y * f.w + x] = true
            cols[x]++
        }
        val cx = longestRun(cols, max(8, f.w / 50)) ?: return null
        val rows = IntArray(f.h)
        for (y in 0 until f.h) for (x in cx.first..cx.second) if (mask[y * f.w + x]) rows[y]++
        val cy = longestRun(rows, max(8, f.h / 30)) ?: return null
        val (x0, x1) = cx
        val (y0, y1) = cy
        if (x1 - x0 < f.w * .3f || y1 - y0 < 40) return null

        val depth = max(6, (x1 - x0) / 14)
        val sides = arrayOf(
            edge(f, true, x0, 1, y0, y1, depth), edge(f, true, x1, -1, y0, y1, depth),
            edge(f, false, y0, 1, x0, x1, depth), edge(f, false, y1, -1, x0, x1, depth))
        // layar polos satu warna tidak punya tepi bantalan, jadi bukan meja
        if (sides.count { it != null } < 3) return null
        val t = Table((sides[0] ?: x0).toFloat(), (sides[2] ?: y0).toFloat(),
            (sides[1] ?: x1).toFloat(), (sides[3] ?: y1).toFloat())

        // meja biliar kira-kira 2 : 1 dan sebagian besar berupa kain
        val ratio = t.width / t.height
        if (t.width < f.w * .3f || ratio < 1.65f || ratio > 2.4f) return null
        if (felt.coverage(f, t) < .7f) return null
        return t
    }
}

/**
 * Bola = gumpalan bulat yang BUKAN warna kain, di dalam meja. Warna bola tidak dipakai
 * untuk menemukannya, sehingga rel merah di luar meja tidak mengganggu. Garis bidik,
 * tongkat, dan garis lain terlalu tipis untuk lolos.
 */
object BallDetector {
    private var dist = IntArray(0)

    fun radiusFor(t: Table) = t.width * .0174f

    fun detect(f: Frame, felt: Felt, t: Table): List<Ball> {
        val x0 = ceil(t.left).toInt().coerceIn(0, f.w - 1)
        val y0 = ceil(t.top).toInt().coerceIn(0, f.h - 1)
        val w = t.right.toInt().coerceIn(0, f.w - 1) - x0 + 1
        val h = t.bottom.toInt().coerceIn(0, f.h - 1) - y0 + 1
        if (w < 10 || h < 10) return emptyList()
        if (dist.size < w * h) dist = IntArray(w * h)
        val d = dist

        // jarak tiap piksel ke kain atau tepi meja (chamfer 3-4, dua kali sapuan)
        for (y in 0 until h) for (x in 0 until w) {
            val k = y * w + x
            if (felt.at(f, x0 + x, y0 + y)) {
                d[k] = 0
                continue
            }
            var v = min(if (x > 0) d[k - 1] + 3 else 3, if (y > 0) d[k - w] + 3 else 3)
            v = min(v, if (x > 0 && y > 0) d[k - w - 1] + 4 else 4)
            v = min(v, if (x < w - 1 && y > 0) d[k - w + 1] + 4 else 4)
            d[k] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val k = y * w + x
            if (d[k] == 0) continue
            var v = min(d[k], if (x < w - 1) d[k + 1] + 3 else 3)
            v = min(v, if (y < h - 1) d[k + w] + 3 else 3)
            v = min(v, if (x < w - 1 && y < h - 1) d[k + w + 1] + 4 else 4)
            v = min(v, if (x > 0 && y < h - 1) d[k + w - 1] + 4 else 4)
            d[k] = v
        }

        val re = radiusFor(t)
        val low = (re * .62f * 3).toInt()
        val peaks = ArrayList<IntArray>()
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val k = y * w + x
            val v = d[k]
            if (v < low) continue
            if (v < d[k - 1] || v < d[k + 1] || v < d[k - w] || v < d[k + w] ||
                v < d[k - w - 1] || v < d[k - w + 1] || v < d[k + w - 1] || v < d[k + w + 1]) continue
            peaks.add(intArrayOf(x, y, v))
        }
        peaks.sortByDescending { it[2] }

        val used = ArrayList<IntArray>()
        val out = ArrayList<Ball>()
        for (p in peaks) {
            if (used.any { hypot((it[0] - p[0]).toFloat(), (it[1] - p[1]).toFloat()) < re * 1.5f }) continue
            used.add(p)
            if (p[2] / 3f > re * 1.45f) continue // terlalu besar: tumpukan bola atau jendela pop-up
            ball(f, felt, t, (x0 + p[0]).toFloat(), (y0 + p[1]).toFloat(), re)?.let { out.add(it) }
        }
        return out
    }

    private fun ball(f: Frame, felt: Felt, t: Table, px: Float, py: Float, re: Float): Ball? {
        var cx = px
        var cy = py
        // perhalus titik tengah memakai piksel bukan kain di dalam radius bola
        repeat(2) {
            var sx = 0f
            var sy = 0f
            var n = 0
            disk(f, t, cx, cy, re * .95f) { x, y ->
                if (!felt.at(f, x, y)) {
                    sx += x
                    sy += y
                    n++
                }
            }
            if (n > 0) {
                cx = sx / n
                cy = sy / n
            }
        }

        var all = 0
        var solid = 0
        var red = 0f
        var green = 0f
        var blue = 0f
        var white = 0
        disk(f, t, cx, cy, re * .7f) { x, y ->
            all++
            if (!felt.at(f, x, y)) solid++
            val i = y * f.stride + x * 4
            val r = f.px[i].toInt() and 255
            val g = f.px[i + 1].toInt() and 255
            val b = f.px[i + 2].toInt() and 255
            red += r
            green += g
            blue += b
            val mx = max(r, max(g, b))
            if (mx > 130 && mx - min(r, min(g, b)) < mx * .3f) white++
        }
        if (all == 0 || solid < all * .85f) return null

        // di sekeliling bola harus sebagian besar kain
        var ring = 0
        var open = 0
        for (k in 0 until 32) {
            val a = k * (2 * PI.toFloat() / 32)
            val x = (cx + cos(a) * re * 1.5f).roundToInt()
            val y = (cy + sin(a) * re * 1.5f).roundToInt()
            if (x < 0 || y < 0 || x >= f.w || y >= f.h || !t.contains(x.toFloat(), y.toFloat())) continue
            ring++
            if (felt.at(f, x, y)) open++
        }
        if (ring < 8 || open < ring * .5f) return null
        return Ball(cx, cy, re, red / all, green / all, blue / all, white.toFloat() / all)
    }

    private inline fun disk(f: Frame, t: Table, cx: Float, cy: Float, rad: Float, act: (Int, Int) -> Unit) {
        val r2 = rad * rad
        for (y in (cy - rad).toInt()..(cy + rad).toInt() + 1) {
            for (x in (cx - rad).toInt()..(cx + rad).toInt() + 1) {
                if (x < 0 || y < 0 || x >= f.w || y >= f.h || !t.contains(x.toFloat(), y.toFloat())) continue
                if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r2) act(x, y)
            }
        }
    }
}
