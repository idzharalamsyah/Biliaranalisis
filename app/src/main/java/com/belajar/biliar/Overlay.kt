package com.belajar.biliar

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.*
import android.widget.*
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class Overlay : Service() {
    private lateinit var wm: WindowManager
    private lateinit var view: TableView
    private lateinit var panel: LinearLayout
    private lateinit var params: WindowManager.LayoutParams
    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var size = Pair(0, 0)
    private val analyzer = Analyzer()
    private val main = Handler(Looper.getMainLooper())
    private var data = ByteArray(0)
    private var last: Frame? = null

    // Layar berhenti berubah: bola dianggap diam. Bila meja belum ketemu, coba sekali lagi.
    private val idle = Runnable {
        val f = last
        if (f != null && analyzer.table == null) handle(f, System.nanoTime() / 1e9, false)
        else if (analyzer.tracker.settle()) view.invalidate()
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i == null || projection != null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("ov", "Overlay", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "ov").setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Analisis Biliar aktif").build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, note)
        val mp = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra<Intent>("data")!!)!!
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, main)
        projection = mp
        wm = getSystemService(WindowManager::class.java)
        addViews()
        capture()
        return START_NOT_STICKY
    }

    private fun window(s: Int, flags: Int) = WindowManager.LayoutParams(
        s, s, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)

    private fun addViews() {
        view = TableView(this, analyzer) { touch(false) }
        params = window(-1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        params.alpha = 0.8f // Android 12+: agar sentuhan tembus ke aplikasi di bawah
        if (Build.VERSION.SDK_INT >= 28) params.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wm.addView(view, params)

        panel = LinearLayout(this)
        val bar = window(-2, 0)
        bar.gravity = Gravity.TOP
        fun button(label: String, act: () -> Unit) {
            val b = Button(this)
            b.text = label
            b.textSize = 12f
            b.minWidth = 0
            b.minimumWidth = 0
            b.setOnClickListener { act() }
            panel.addView(b)
        }
        button("Auto") { analyzer.auto(); touch(false); view.begin(0); say("Mencari meja…") }
        button("Meja") { capture(); touch(true); view.begin(1); say("Ketuk pojok kiri atas, lalu kanan bawah") }
        button("Bola") { if (analyzer.table != null) { touch(true); view.begin(2); say("Ketuk bola yang dianalisis") } }
        button("Hapus") { analyzer.tracker.clear(); view.invalidate() }
        button("Pindah") {
            bar.gravity = if (bar.gravity == Gravity.TOP) Gravity.BOTTOM else Gravity.TOP
            wm.updateViewLayout(panel, bar)
        }
        button("Tutup") { stopSelf() }
        wm.addView(panel, bar)
    }

    private fun touch(on: Boolean) {
        val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        params.flags = if (on) params.flags and f.inv() else params.flags or f
        params.alpha = if (on) 1f else 0.8f
        wm.updateViewLayout(view, params)
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // Tangkapan layar pada setengah resolusi
    private fun capture() {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        val w = m.widthPixels / 2
        val h = m.heightPixels / 2
        if (size == Pair(w, h)) return
        size = Pair(w, h)
        val next = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        next.setOnImageAvailableListener({ src ->
            val img = src.acquireLatestImage()
            if (img != null) {
                val p = img.planes[0]
                val buf = p.buffer
                if (data.size != buf.remaining()) data = ByteArray(buf.remaining())
                buf.get(data)
                val frame = Frame(data, w, h, p.rowStride)
                val time = img.timestamp / 1e9
                img.close()
                handle(frame, time, true)
            }
        }, main)
        val cur = vd
        if (cur == null) {
            vd = projection!!.createVirtualDisplay("cap", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, next.surface, null, null)
        } else {
            cur.resize(w, h, m.densityDpi)
            cur.setSurface(next.surface)
        }
        reader?.close()
        reader = next
        last = null
        analyzer.auto()
        view.invalidate()
    }

    private fun handle(f: Frame, time: Double, retry: Boolean) {
        main.removeCallbacks(idle)
        last = f
        val had = analyzer.table != null
        if (analyzer.process(f, time)) view.invalidate()
        if (!had && analyzer.table != null && !analyzer.manual) say("Meja terdeteksi")
        if (retry) main.postDelayed(idle, 500)
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        if (vd != null) capture()
    }

    override fun onDestroy() {
        main.removeCallbacks(idle)
        vd?.release()
        reader?.close()
        projection?.stop()
        if (::panel.isInitialized) { wm.removeView(view); wm.removeView(panel) }
        super.onDestroy()
    }
}

class TableView(ctx: Context, private val a: Analyzer, private val done: () -> Unit) : View(ctx) {
    private var mode = 0
    private var corner: PointF? = null
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f; textSize = 14f }
    private val dash = DashPathEffect(floatArrayOf(8f, 5f), 0f)
    private val loc = IntArray(2)

    fun begin(m: Int) { mode = m; corner = null; invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_DOWN || mode == 0) return true
        val x = e.rawX / 2
        val y = e.rawY / 2
        val c = corner
        if (mode == 1 && c == null) {
            corner = PointF(x, y)
        } else {
            if (mode == 1) a.setManual(Table(min(c!!.x, x), min(c.y, y), max(c.x, x), max(c.y, y)))
            else if (!a.tracker.pick(x, y)) Toast.makeText(context, "Tidak ada bola di situ", Toast.LENGTH_SHORT).show()
            mode = 0
            corner = null
            done()
        }
        invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        getLocationOnScreen(loc)
        c.translate(-loc[0].toFloat(), -loc[1].toFloat())
        c.scale(2f, 2f)
        pen.style = Paint.Style.STROKE
        pen.pathEffect = null
        pen.color = Color.YELLOW
        corner?.let { c.drawCircle(it.x, it.y, 6f, pen) }
        val tb = a.table ?: return
        brackets(c, tb)

        val tracker = a.tracker
        val target = tracker.target()
        val balls = tracker.tracks.filter { tracker.visible(it) }

        if (mode == 2) {
            pen.color = Color.GREEN
            for (b in balls) c.drawCircle(b.x, b.y, 1.5f * b.r, pen)
        }
        // jejak: semua bola tipis, bola yang dianalisis berwarna sian
        for (tr in tracker.tracks) {
            pen.color = if (tr === target) Color.CYAN else Color.argb(120, 255, 255, 255)
            for (i in 1 until tr.trail.size) {
                val p = tr.trail[i - 1]
                val q = tr.trail[i]
                // jangan menggambar di atas bola agar pelacakan tidak terganggu
                if (balls.none { hypot(q.x - it.x, q.y - it.y) <= 2 * it.r }) c.drawLine(p.x, p.y, q.x, q.y, pen)
            }
        }
        if (target == null) return

        // Panduan belajar sebelum pukulan: garis bidik, arah bola sasaran,
        // dan komponen gerak bola putih setelah tumbukan.
        val g = a.guide
        if (g != null) {
            val rayLen = min(tb.width, tb.height) * .22f
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = 2.5f
            pen.pathEffect = dash
            pen.color = Color.WHITE
            c.drawLine(g.cueX, g.cueY, g.contactX, g.contactY, pen)
            pen.pathEffect = null
            pen.color = Color.YELLOW
            c.drawCircle(g.contactX, g.contactY, 5f, pen)
            pen.color = Color.rgb(255, 190, 40)
            c.drawLine(g.targetX, g.targetY,
                g.targetX + g.objectDx * rayLen, g.targetY + g.objectDy * rayLen, pen)
            pen.color = Color.CYAN
            if (hypot(g.cueDx, g.cueDy) > .01f) {
                c.drawLine(g.contactX, g.contactY,
                    g.contactX + g.cueDx * rayLen, g.contactY + g.cueDy * rayLen, pen)
            }
            pen.style = Paint.Style.FILL
            pen.textSize = 13f
            pen.color = Color.WHITE
            c.drawText("Garis bidik", g.cueX + 8f, g.cueY - 12f, pen)
            pen.color = Color.rgb(255, 190, 40)
            c.drawText("Bola sasaran", g.targetX + 8f, g.targetY - 10f, pen)
            pen.color = Color.CYAN
            if (hypot(g.cueDx, g.cueDy) > .01f)
                c.drawText("Bola putih", g.contactX + g.cueDx * rayLen * .45f,
                    g.contactY + g.cueDy * rayLen * .45f - 8f, pen)
            pen.color = Color.WHITE
            c.drawText("Estimasi geometri ${(g.confidence * 100).toInt()}%", tb.left + 8f, tb.top + 18f, pen)
        }

        if (tracker.visible(target)) {
            pen.color = Color.GREEN
            c.drawCircle(target.x, target.y, 1.7f * target.r, pen)
        }
        if (target.moving) {
            val path = Path()
            val pts = tracker.predict(tb, target)
            for (i in pts.indices) {
                if (i == 0) path.moveTo(pts[i].x, pts[i].y) else path.lineTo(pts[i].x, pts[i].y)
            }
            pen.color = Color.MAGENTA
            pen.pathEffect = dash
            c.drawPath(path, pen)
            pen.pathEffect = null
        }
        pen.color = Color.rgb(255, 140, 0)
        for ((i, h) in target.hits.withIndex()) {
            pen.style = Paint.Style.STROKE
            c.drawCircle(h.x, h.y, 5f, pen)
            pen.style = Paint.Style.FILL
            c.drawText("${i + 1}: ${h.inDeg}°→${h.outDeg}° ${h.keep}%", min(h.x + 8, tb.right - 100), h.y - 8, pen)
        }
    }

    // Sudut meja digambar sedikit di LUAR area kain supaya tidak mengganggu deteksi
    private fun brackets(c: Canvas, t: Table) {
        val l = t.left - 5
        val u = t.top - 5
        val r = t.right + 5
        val d = t.bottom + 5
        val n = 22f
        for ((x, sx) in listOf(l to 1f, r to -1f)) for ((y, sy) in listOf(u to 1f, d to -1f)) {
            c.drawLine(x, y, x + n * sx, y, pen)
            c.drawLine(x, y, x, y + n * sy, pen)
        }
    }
}
