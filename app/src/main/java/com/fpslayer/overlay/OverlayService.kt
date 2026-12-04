package com.fpslayer.overlay

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

class GraphView(c: android.content.Context) : View(c) {
    private val data = FloatArray(60)
    private var idx = 0
    private var count = 0
    var maxValue = 60f
    var lineColor = Color.GREEN
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }

    fun push(v: Float) {
        data[idx] = v; idx = (idx + 1) % data.size
        if (count < data.size) count++
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (count < 2) return
        val path = Path()
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 0 until count) {
            val v = data[(idx - count + i + data.size * 2) % data.size]
            val x = w * i / (data.size - 1)
            val y = h - (v / maxValue).coerceIn(0f, 1f) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        paint.color = lineColor
        canvas.drawPath(path, paint)
    }
}

/**
 * Glass FPS overlay: FPS (+graph, colour by FPS), RAM / battery / power / temperature + heat,
 * and a small round Telegram icon that opens the contact link.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.fpslayer.overlay.OVERLAY_STOP"
        @Volatile var running = false
    }

    private lateinit var wm: WindowManager
    private var root: View? = null
    private lateinit var fpsText: TextView
    private lateinit var statsText: TextView
    private var graph: GraphView? = null
    private val ui = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private var interval = 500L
    private var refreshHz = 60f
    private var colorByFps = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopSelf()
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        val n = buildNotification("overlay", "FPS overlay", "FPS Layer overlay", "Overlay running", ACTION_STOP, OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(8, n)

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        interval = Prefs.getInt(this, Prefs.INTERVAL, 500).toLong()
        colorByFps = Prefs.getBool(this, Prefs.COLOR, true)
        refreshHz = wm.defaultDisplay.refreshRate
        val textSp = Prefs.getInt(this, Prefs.TEXT, 16).toFloat()
        val opacity = Prefs.getInt(this, Prefs.OPACITY, 54)
        val locked = Prefs.getBool(this, Prefs.LOCK, false)

        FpsEngine.source = if (useSurfaceFlinger()) FpsEngine.Source.SF else FpsEngine.Source.COUNTER
        FpsEngine.reset()

        fpsText = TextView(this).apply {
            text = "-- FPS"; textSize = textSp * 1.5f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.telegram_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2AABEE.toInt()) }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setOnClickListener { openTelegram(this@OverlayService) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(fpsText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(10) })
        }
        statsText = TextView(this).apply { textSize = textSp * 0.7f; setTextColor(0xDDFFFFFF.toInt()) }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val alpha = opacity * 255 / 100
            background = glass(18, (alpha shl 24) or 0x101828, 0x66FFFFFF)
            setPadding(dp(12), dp(8), dp(12), dp(10))
            addView(top)
            if (Prefs.getBool(this@OverlayService, Prefs.GRAPH, true)) {
                val g = GraphView(this@OverlayService).apply { maxValue = maxOf(60f, refreshHz) }
                graph = g
                addView(g, LinearLayout.LayoutParams(dp(130), dp(36)).apply { topMargin = dp(4) })
            }
            addView(statsText, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        }

        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (locked) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(-2, -2, type, flags, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.TOP or Gravity.START; x = dp(16); y = dp(80) }

        if (!locked) {
            var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
            pill.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = sx + (e.rawX - tx).toInt(); lp.y = sy + (e.rawY - ty).toInt()
                        wm.updateViewLayout(pill, lp)
                    }
                }
                true
            }
        }
        try {
            wm.addView(pill, lp)
        } catch (e: Exception) { stopSelf(); return }
        root = pill
        running = true
        ui.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (FpsEngine.source == FpsEngine.Source.SF && busy.compareAndSet(false, true)) {
                Thread {
                    try { FpsEngine.sfFps = maxOf(0f, SfReader.read(packageName)) } finally { busy.set(false) }
                }.start()
            }
            render(FpsEngine.sample())
            ui.postDelayed(this, interval)
        }
    }

    private fun render(fps: Float) {
        fpsText.text = "${Math.round(fps)} FPS"
        val col = if (!colorByFps) Color.WHITE else {
            val r = fps / refreshHz
            when { r >= 0.9f -> 0xFF4CAF50.toInt(); r >= 0.55f -> 0xFFFFC107.toInt(); else -> 0xFFF44336.toInt() }
        }
        fpsText.setTextColor(col)
        graph?.let { it.lineColor = col; it.push(fps) }
        statsText.text = Stats.lines(this).joinToString("\n")
    }

    override fun onDestroy() {
        running = false
        ui.removeCallbacksAndMessages(null)
        root?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        FpsEngine.source = FpsEngine.Source.NONE
        super.onDestroy()
    }
}
