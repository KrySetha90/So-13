package com.fpslayer.overlay

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** Single place the overlay reads FPS from. */
object FpsEngine {
    enum class Source { NONE, COUNTER, SF }

    @Volatile var source = Source.NONE
    /** Incremented by the capture / record pipelines for every distinct frame the screen produced. */
    val frames = AtomicLong(0)
    @Volatile var sfFps = 0f
    private var lastCount = 0L
    private var lastNs = 0L

    @Synchronized fun reset() { lastCount = frames.get(); lastNs = 0L; sfFps = 0f }

    @Synchronized fun sample(): Float {
        return when (source) {
            Source.SF -> sfFps
            Source.NONE -> 0f
            Source.COUNTER -> {
                val now = System.nanoTime()
                val c = frames.get()
                if (lastNs == 0L) { lastNs = now; lastCount = c; 0f }
                else {
                    val dt = now - lastNs
                    val f = if (dt > 0) (c - lastCount) * 1e9f / dt else 0f
                    lastNs = now; lastCount = c
                    f
                }
            }
        }
    }
}

/** Exact per-game FPS from `dumpsys SurfaceFlinger --latency` (needs DUMP granted once over ADB, no root). */
object SfReader {
    private var layer: String? = null
    private var layerAt = 0L

    private fun run(cmd: List<String>): String? = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out
    } catch (e: Exception) { null }

    private fun findLayer(pkg: String): String? {
        val out = run(listOf("dumpsys", "SurfaceFlinger", "--list")) ?: return null
        val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.contains(pkg) }
        val sv = lines.filter { it.contains("SurfaceView") && !it.contains("Background for") }
        if (sv.isNotEmpty()) return sv.last()
        val skip = listOf("StatusBar", "NavigationBar", "Wallpaper", "ScreenDecor", "Dim", "InputMethod", "Splash", "Display")
        return lines.lastOrNull { it.contains("#") && skip.none { k -> it.contains(k) } }
    }

    /** Returns fps, or -1 if unavailable. */
    fun read(pkg: String): Float {
        val now = SystemClock.elapsedRealtime()
        if (layer == null || now - layerAt > 3000) { layer = findLayer(pkg); layerAt = now }
        val l = layer ?: return -1f
        val out = run(listOf("dumpsys", "SurfaceFlinger", "--latency", l)) ?: return -1f
        val times = ArrayList<Long>()
        out.lines().drop(1).forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 3) {
                val t = parts[1].toLongOrNull()
                if (t != null && t > 0 && t != Long.MAX_VALUE) times.add(t)
            }
        }
        if (times.isEmpty()) { layer = null; return 0f }
        val maxT = times.max()
        if (System.nanoTime() - maxT > 1_500_000_000L) return 0f
        return times.count { it > maxT - 1_000_000_000L }.toFloat()
    }
}

object Stats {
    fun lines(c: Context): List<String> {
        val out = ArrayList<String>()
        val bat = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val tempC = (bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val mv = bat?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0

        if (Prefs.getBool(c, Prefs.RAM, true)) {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            out += "RAM %.1f / %.1f GB".format((mi.totalMem - mi.availMem) / 1e9, mi.totalMem / 1e9)
        }
        if (Prefs.getBool(c, Prefs.BATT, true)) {
            out += "BAT ${if (level >= 0) level * 100 / scale else 0}%"
        }
        if (Prefs.getBool(c, Prefs.POWER, true)) {
            val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            var i = Math.abs(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).toLong())
            if (i in 1..19999) i *= 1000          // some devices report mA instead of uA
            out += if (i == 0L || mv == 0) "PWR --" else "PWR %.1f W".format(i / 1e6 * mv / 1000.0)
        }
        if (Prefs.getBool(c, Prefs.TEMP, true)) {
            val heat = if (Build.VERSION.SDK_INT >= 29) {
                when ((c.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus) {
                    0 -> "None"; 1 -> "Light"; 2 -> "Moderate"; 3 -> "Severe"; 4 -> "Critical"; else -> "Emergency"
                }
            } else when {
                tempC < 37 -> "Cool"; tempC < 41 -> "Warm"; tempC < 45 -> "Hot"; else -> "Very hot"
            }
            out += "%.1f°C · %s".format(tempC, heat)
        }
        return out
    }
}
