package com.fpslayer.overlay

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Small draggable glass pill: live FPS text + a tiny round Telegram icon that opens the contact link.
 * NOTE: the FPS shown is the display's frame rate as seen by this overlay (Choreographer),
 * not another app's render rate.
 */
class OverlayService : Service(), Choreographer.FrameCallback {

    companion object { @Volatile var running = false }

    private lateinit var wm: WindowManager
    private var root: View? = null
    private lateinit var fpsText: TextView
    private var frames = 0
    private var lastNs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        fpsText = TextView(this).apply {
            text = "-- FPS"; textSize = 13f; setTextColor(Color.WHITE)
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
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glass(20, 0x66101828, 0x66FFFFFF)
            setPadding(dp(12), dp(6), dp(8), dp(6))
            addView(fpsText)
            addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(8) })
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(16); y = dp(80) }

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
        wm.addView(pill, lp)
        root = pill
        running = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        frames++
        if (lastNs == 0L) lastNs = frameTimeNanos
        val dt = frameTimeNanos - lastNs
        if (dt >= 1_000_000_000L) {
            fpsText.text = "${Math.round(frames * 1e9 / dt)} FPS"
            frames = 0; lastNs = frameTimeNanos
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDestroy() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        root?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        super.onDestroy()
    }
}
