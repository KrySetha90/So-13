package com.fpslayer.overlay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings

object Config {
    const val TELEGRAM_URL = "https://t.me/heloimal"
    /** Recordings: /storage/emulated/0/Download/Screen_record_Fazk.me/ */
    const val FOLDER = "Screen_record_Fazk.me"
    const val ADB_CMD = "adb shell pm grant com.fpslayer.overlay android.permission.DUMP"
}

object Prefs {
    const val MODE = "mode"          // 0 auto, 1 record+fps layer, 2 screen capture, 3 surfaceflinger
    const val QUALITY = "quality"    // 720 / 1080 / 1440
    const val FPS = "fps"            // 30 / 60 / 120 (forced recording fps)
    const val MIC = "mic"
    const val INTERVAL = "interval"  // ms
    const val TEXT = "text"          // sp
    const val OPACITY = "opacity"    // %
    const val GRAPH = "graph"
    const val COLOR = "color"
    const val LOCK = "lock"
    const val RAM = "ram"
    const val BATT = "batt"
    const val POWER = "power"
    const val TEMP = "temp"

    private fun sp(c: Context) = c.getSharedPreferences("fpslayer", Context.MODE_PRIVATE)
    fun getInt(c: Context, k: String, d: Int) = sp(c).getInt(k, d)
    fun getBool(c: Context, k: String, d: Boolean) = sp(c).getBoolean(k, d)
    fun set(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun set(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** Frosted-glass look: translucent fill + light border + rounded corners. */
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

fun Context.hasPerm(p: String) =
    Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

fun Context.overlayGranted() = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)

fun Context.dumpGranted() =
    packageManager.checkPermission(Manifest.permission.DUMP, packageName) == PackageManager.PERMISSION_GRANTED

/** Auto and SurfaceFlinger modes use the exact SurfaceFlinger layer when DUMP was granted over ADB. */
fun Context.useSurfaceFlinger(): Boolean {
    val m = Prefs.getInt(this, Prefs.MODE, 0)
    return (m == 0 || m == 3) && dumpGranted()
}

fun Context.startFg(i: Intent) {
    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
}

@Suppress("DEPRECATION")
fun Service.buildNotification(
    channel: String, channelName: String, title: String, text: String,
    stopAction: String?, stopTarget: Class<*>
): Notification {
    if (Build.VERSION.SDK_INT >= 26) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_LOW))
    }
    val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
    b.setSmallIcon(android.R.drawable.presence_video_online)
        .setContentTitle(title).setContentText(text).setOngoing(true)
    if (stopAction != null) {
        val pi = PendingIntent.getService(
            this, stopAction.hashCode(), Intent(this, stopTarget).setAction(stopAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        b.addAction(android.R.drawable.ic_media_pause, "Stop", pi)
    }
    return b.build()
}
