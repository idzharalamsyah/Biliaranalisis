package com.belajar.biliar

import kotlin.math.*

/** Melacak semua bola yang terdeteksi, lalu mencatat jejak dan pantulannya. */
class Tracker {
    class P(val x: Float, val y: Float, val t: Double)
    class Hit(val x: Float, val y: Float, val t: Double, val inDeg: Int, val outDeg: Int, val keep: Int, val rail: Int)

    class Track(val id: Int, var x: Float, var y: Float, var r: Float,
                var red: Float, var green: Float, var blue: Float, var white: Float) {
        var seen = 0.0
        var moved = -1e9
        var moving = false
        var vx = 0f
        var vy = 0f
        val trail = ArrayList<P>()
        val hits = ArrayList<Hit>()
    }

    private class Pairing(val cost: Float, val track: Track, val ball: Int)

    val tracks = ArrayList<Track>()
    var now = 0.0
        private set
    private var selected = -1
    private var nextId = 0
    private var lastMotion = -1e9

    fun visible(tr: Track) = now - tr.seen < .15

    fun reset() {
        tracks.clear()
        selected = -1
        lastMotion = -1e9
    }

    fun clear() {
        tracks.removeAll { !visible(it) }
        for (tr in tracks) {
            tr.trail.clear()
            tr.hits.clear()
        }
    }

    fun settle(): Boolean {
        var changed = false
        for (tr in tracks) if (tr.moving) {
            tr.moving = false
            changed = true
        }
        return changed
    }

    /** Bola yang dianalisis: pilihan pengguna; kalau tidak ada, bola putih. */
    fun target(): Track? = tracks.firstOrNull { it.id == selected }
        ?: tracks.filter { it.white > .6f }.maxByOrNull { it.white + (if (visible(it)) 1f else 0f) }

    fun pick(x: Float, y: Float): Boolean {
        val tr = tracks.filter { visible(it) }.minByOrNull { hypot(it.x - x, it.y - y) } ?: return false
        if (hypot(tr.x - x, tr.y - y) > tr.r * 2.5f) return false
        selected = tr.id
        return true
    }

    private fun colorDiff(tr: Track, b: Ball) = abs(tr.red - b.red) + abs(tr.green - b.green) + abs(tr.blue - b.blue)

    fun update(table: Table, balls: List<Ball>, t: Double): Boolean {
        val before = now
        now = t
        val used = BooleanArray(balls.size)
        val match = LinkedHashMap<Track, Ball>()
        var changed = false

        // 1. bola yang tetap di tempat dipasangkan lebih dulu
        for (tr in tracks) {
            var best = -1
            var bestDist = tr.r * .4f
            for (i in balls.indices) {
                val d = hypot(balls[i].x - tr.x, balls[i].y - tr.y)
                if (!used[i] && d <= bestDist && colorDiff(tr, balls[i]) < 100f) {
                    best = i
                    bestDist = d
                }
            }
            if (best >= 0) {
                used[best] = true
                match[tr] = balls[best]
            }
        }

        // 2. sisanya bola bergerak: pasangan yang paling masuk akal lebih dulu
        val pairs = ArrayList<Pairing>()
        for (tr in tracks) {
            val gap = (t - tr.seen).toFloat()
            if (tr in match || gap > .35f) continue
            val speed = hypot(tr.vx, tr.vy)
            val ahead = if (tr.moving) gap else 0f
            val gate = if (tr.moving) speed * gap * 1.6f + tr.r * 3 else tr.r * 14
            for (i in balls.indices) {
                if (used[i]) continue
                val b = balls[i]
                val color = colorDiff(tr, b)
                val d = min(hypot(b.x - tr.x - tr.vx * ahead, b.y - tr.y - tr.vy * ahead),
                    hypot(b.x - tr.x, b.y - tr.y) + tr.r)
                if (d <= gate && color < 130f) pairs.add(Pairing(d / gate + color / 130f, tr, i))
            }
        }
        pairs.sortBy { it.cost }
        for (p in pairs) {
            if (p.track in match || used[p.ball]) continue
            used[p.ball] = true
            match[p.track] = balls[p.ball]
        }

        for ((tr, b) in match) {
            tr.seen = t
            tr.red += (b.red - tr.red) * .2f
            tr.green += (b.green - tr.green) * .2f
            tr.blue += (b.blue - tr.blue) * .2f
            tr.white += (b.white - tr.white) * .2f
            val need = if (tr.moving) 1f else max(2f, tr.r * .25f)
            if (hypot(b.x - tr.x, b.y - tr.y) >= need) {
                if (!tr.moving) {
                    // semua sudah lama diam, lalu ada yang bergerak = pukulan baru
                    if (tracks.none { it.moving } && t - lastMotion > .8) clear()
                    tr.trail.add(P(tr.x, tr.y, max(before, t - 1.0 / 30)))
                    tr.moving = true
                }
                tr.x = b.x
                tr.y = b.y
                tr.trail.add(P(b.x, b.y, t))
                if (tr.trail.size > 600) tr.trail.removeAt(0)
                velocity(tr)
                tr.moved = t
                lastMotion = t
                bounce(table, tr)
                changed = true
            } else if (tr.moving && t - tr.moved > .2) {
                tr.moving = false
                changed = true
            }
        }

        // 3. bola yang baru terlihat
        for (i in balls.indices) {
            val b = balls[i]
            if (used[i] || tracks.any { visible(it) && hypot(it.x - b.x, it.y - b.y) < it.r * 1.2f }) continue
            tracks.add(Track(nextId++, b.x, b.y, b.r, b.red, b.green, b.blue, b.white).also { it.seen = t })
            changed = true
        }

        // 4. bola hilang (masuk lubang): jejaknya disimpan sampai pukulan berikutnya
        for (tr in tracks) if (tr.moving && t - tr.seen > .35) {
            tr.moving = false
            changed = true
        }
        if (tracks.removeAll { t - it.seen > .5 && it.trail.size < 2 }) changed = true
        return changed
    }

    private fun velocity(tr: Track) {
        val n = tr.trail.size
        val c = tr.trail[n - 1]
        val b = tr.trail[n - 2]
        var from = b
        if (n >= 3) {
            val a = tr.trail[n - 3]
            val x1 = b.x - a.x
            val y1 = b.y - a.y
            val x2 = c.x - b.x
            val y2 = c.y - b.y
            // rata-ratakan dua ruas hanya bila arahnya hampir sama (bukan pantulan)
            if (x1 * x2 + y1 * y2 > .95f * hypot(x1, y1) * hypot(x2, y2)) from = a
        }
        val dt = (c.t - from.t).toFloat()
        if (dt > 0f) {
            tr.vx = (c.x - from.x) / dt
            tr.vy = (c.y - from.y) / dt
        }
    }

    private fun vel(trail: List<P>, j: Int, k: Int): FloatArray {
        val d = (trail[k].t - trail[j].t).toFloat()
        return floatArrayOf((trail[k].x - trail[j].x) / d, (trail[k].y - trail[j].y) / d)
    }

    // pantulan = titik balik arah di dekat bantalan (0 = kiri/kanan, 1 = atas/bawah)
    private fun bounce(tb: Table, tr: Track) {
        val trail = tr.trail
        val i = trail.size - 4
        if (i < 2) return
        val a = vel(trail, max(0, i - 3), i - 1)
        val b = vel(trail, i + 1, i + 3)
        val p = trail[i]
        for (k in 0..1) {
            fun at(j: Int) = if (k == 0) trail[j].x else trail[j].y
            val v = at(i)
            val low = v - (if (k == 0) tb.left else tb.top) < tr.r * 3
            val high = (if (k == 0) tb.right else tb.bottom) - v < tr.r * 3
            if (!(low || high) || a[k] * b[k] >= 0) continue
            val edge = if (low) minOf(at(i - 1), v, at(i + 1)) else maxOf(at(i - 1), v, at(i + 1))
            if (v != edge) continue
            val prev = tr.hits.lastOrNull()
            if (prev != null && prev.rail == k && p.t - prev.t < .2) continue
            fun deg(s: FloatArray) = Math.toDegrees(atan2(abs(s[1 - k]), abs(s[k])).toDouble()).roundToInt()
            val keep = (100 * hypot(b[0], b[1]) / hypot(a[0], a[1])).roundToInt()
            tr.hits.add(Hit(p.x, p.y, p.t, deg(a), deg(b), keep, k))
        }
    }

    // pantulan cermin ideal dari gerak saat ini, untuk dibandingkan dengan gerak asli
    fun predict(tb: Table, tr: Track): List<P> {
        var x = tr.x
        var y = tr.y
        var dx = tr.vx
        var dy = tr.vy
        val len = hypot(dx, dy)
        if (len == 0f) return emptyList()
        val r = tr.r
        val out = ArrayList<P>()
        out.add(P(x + dx / len * 2 * r, y + dy / len * 2 * r, 0.0))
        for (n in 1..4) {
            val tx = if (dx == 0f) Float.MAX_VALUE else ((if (dx > 0) tb.right - r else tb.left + r) - x) / dx
            val ty = if (dy == 0f) Float.MAX_VALUE else ((if (dy > 0) tb.bottom - r else tb.top + r) - y) / dy
            val s = max(0f, min(tx, ty))
            x += dx * s
            y += dy * s
            out.add(P(x, y, 0.0))
            if (tx < ty) dx = -dx else dy = -dy
        }
        return out
    }
}
