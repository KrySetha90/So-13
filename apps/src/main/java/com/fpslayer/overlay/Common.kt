package com.fpslayer.overlay

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri

object Config {
    const val TELEGRAM_URL = "https://t.me/heloimal"
    /** Recordings go to /storage/emulated/0/Download/Screen_record_Fazk.me/ */
    const val FOLDER = "Screen_record_Fazk.me"
}

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("fpslayer", Context.MODE_PRIVATE)
    fun quality(c: Context) = sp(c).getInt("quality", 1080)      // short side in px: 720 / 1080 / 1440
    fun fps(c: Context) = sp(c).getInt("fps", 60)                // 30 / 60 / 120
    fun audio(c: Context) = sp(c).getBoolean("audio", false)
    fun setQuality(c: Context, v: Int) = sp(c).edit().putInt("quality", v).apply()
    fun setFps(c: Context, v: Int) = sp(c).edit().putInt("fps", v).apply()
    fun setAudio(c: Context, v: Boolean) = sp(c).edit().putBoolean("audio", v).apply()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** Frosted-glass look: translucent white fill + light border + rounded corners. */
fun Context.glass(radiusDp: Int, fill: Int = 0x33FFFFFF, stroke: Int = 0x66FFFFFF): GradientDrawable =
    GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

fun openTelegram(c: Context) {
    val i = Intent(Intent.ACTION_VIEW, Uri.parse(Config.TELEGRAM_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { c.startActivity(i) } catch (_: Exception) { }
}
