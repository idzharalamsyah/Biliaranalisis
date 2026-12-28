package com.belajar.biliar

import kotlin.math.*

/** Menggabungkan deteksi meja (otomatis atau manual) dengan pelacakan bola. */
class Analyzer {
    val tracker = Tracker()
    var table: Table? = null
        private set
    var manual = false
        private set
    var guide: GuideResult? = null
        private set
    private var felt: Felt? = null
    private var lastSearch = -1e9
    private var lastCheck = 0.0
    private var lostSince = -1.0

    fun auto() {
        manual = false
        table = null
        felt = null
        lastSearch = -1e9
        lostSince = -1.0
        tracker.reset()
        guide = null
    }

    fun setManual(t: Table) {
        auto()
        manual = true
        table = t
    }

    /** true bila overlay perlu digambar ulang */
    fun process(f: Frame, t: Double): Boolean {
        val tb = table
        if (tb == null) {
            if (t - lastSearch < .4) return false
            lastSearch = t
            val found = TableDetector.detect(f) ?: return false
            table = found.first
            felt = found.second
            lastCheck = t
            tracker.update(found.first, BallDetector.detect(f, found.second, found.first), t)
            guide = GuideDetector.detect(f, found.first, tracker.tracks.filter { tracker.visible(it) })
            return true
        }
        val color = felt ?: TableDetector.feltInside(f, tb)?.also { felt = it } ?: return false
        if (!manual) {
            // meja tertutup atau adegan berganti
            if (color.coverage(f, tb) < .55f) {
                if (lostSince < 0) lostSince = t
                if (t - lostSince < .5) return false
                auto()
                return true
            }
            lostSince = -1.0
            // saat semua diam, sesekali pastikan posisi mejanya masih sama
            if (t - lastCheck > 3 && tracker.tracks.none { it.moving }) {
                lastCheck = t
                val found = TableDetector.detect(f)
                if (found != null) {
                    val n = found.first
                    val limit = tb.width * .03f
                    if (abs(n.left - tb.left) > limit || abs(n.right - tb.right) > limit ||
                        abs(n.top - tb.top) > limit || abs(n.bottom - tb.bottom) > limit) {
                        table = n
                        felt = found.second
                        tracker.reset()
                        return true
                    }
                }
            }
        }
        val changed = tracker.update(tb, BallDetector.detect(f, color, tb), t)
        val nextGuide = GuideDetector.detect(f, tb, tracker.tracks.filter { tracker.visible(it) })
        val guideChanged = nextGuide != guide
        guide = nextGuide
        return changed || guideChanged
    }
}
