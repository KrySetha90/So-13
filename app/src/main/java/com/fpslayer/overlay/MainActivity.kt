package com.fpslayer.overlay

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private enum class Pending { NONE, CAPTURE, RECORD }

    private val REQ_PROJ = 42
    private val REQ_PERMS = 43
    private var pending = Pending.NONE
    private var afterPerms: (() -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var status: TextView
    private lateinit var btnRecOff: TextView
    private lateinit var btnRecOn: TextView
    private lateinit var btnStopRec: TextView
    private lateinit var btnStartOv: TextView
    private lateinit var btnStopOv: TextView

    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        setupBackdrop()
        setContentView(buildUi())
        handleAuto(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuto(intent)
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    /** Real frosted glass over the wallpaper on Android 12+, dark gradient elsewhere. */
    private fun setupBackdrop() {
        if (Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled) {
            window.setBackgroundBlurRadius(100)
            window.setBackgroundDrawable(ColorDrawable(0x66000000))
        } else {
            window.setBackgroundDrawable(
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF0B1020.toInt(), 0xFF1B2A4A.toInt()))
            )
        }
    }

    // ---- UI helpers --------------------------------------------------------------------------
    private fun text(s: String, sizeSp: Float, bold: Boolean = false, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = s; textSize = sizeSp; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun card(title: String, vararg content: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(22)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            addView(text(title, 13f, true, 0xCCFFFFFF.toInt()))
            content.forEach {
                addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }

    private fun button(label: String, onClick: () -> Unit) = text(label, 16f, true).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, dp(14))
        background = glass(18, 0x33FFFFFF, 0x77FFFFFF)
        setOnClickListener { onClick() }
    }

    private fun tint(v: TextView, fill: Int) { v.background = glass(18, fill, 0xAAFFFFFF.toInt()) }

    private fun segmented(labels: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val views = mutableListOf<TextView>()
        fun paint(sel: Int) = views.forEachIndexed { i, v ->
            v.background = if (i == sel) glass(14, 0x99FFFFFF.toInt(), 0xCCFFFFFF.toInt()) else glass(14, 0x1AFFFFFF, 0x33FFFFFF)
            v.setTextColor(if (i == sel) Color.BLACK else Color.WHITE)
        }
        labels.forEachIndexed { i, l ->
            val v = text(l, 15f, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(12))
                setOnClickListener { paint(i); onSelect(i) }
            }
            views += v
            row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
        paint(selected)
        return row
    }

    private fun checkRow(label: String, key: String, def: Boolean) = CheckBox(this).apply {
        text = label; setTextColor(Color.WHITE); textSize = 15f
        isChecked = Prefs.getBool(this@MainActivity, key, def)
        setOnCheckedChangeListener { _, c -> Prefs.set(this@MainActivity, key, c) }
    }

    private fun seekRow(label: String, unit: String, lo: Int, hi: Int, step: Int, key: String, def: Int): View {
        val cur = Prefs.getInt(this, key, def)
        val tv = text("$label: $cur$unit", 14f)
        val sb = SeekBar(this)
        sb.max = (hi - lo) / step
        sb.progress = (cur - lo) / step
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val v = lo + p * step
                tv.text = "$label: $v$unit"
                Prefs.set(this@MainActivity, key, v)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(tv); addView(sb) }
    }

    private fun telegramIcon() = ImageView(this).apply {
        setImageResource(R.drawable.telegram_logo)
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2AABEE.toInt()) }
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        setOnClickListener { openTelegram(this@MainActivity) }
    }

    private fun buildUi(): View {
        val qualities = listOf(720, 1080, 1440)
        val fpsList = listOf(30, 60, 120)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(56), dp(20), dp(28))
        }

        // header + small Telegram dot
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("FPS Layer", 28f, true))
                addView(text("No-root FPS, system stats, and screen recording overlay", 13f, false, 0xAAFFFFFF.toInt()))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(telegramIcon(), LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(10) })
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })

        // status + permissions
        status = text("", 14f)
        col.addView(card("STATUS", status,
            button("Grant overlay permission") { askOverlay() },
            button("Allow notifications") { askNotifications() }))

        // measurement mode
        val modeNames = listOf("Auto (recommended)", "Record + FPS layer", "Screen capture (no ADB)", "SurfaceFlinger layer (ADB)")
        val modeDesc = listOf(
            "Uses the exact SurfaceFlinger layer when the ADB permission is granted, otherwise screen capture.",
            "Records the screen to Download/${Config.FOLDER} and measures live FPS from the same capture. No ADB needed; only Android screen-capture consent.",
            "Works on every device. Android asks for screen-capture consent each time you start. FPS is measured from frames that actually change on screen.",
            "Exact per-game presented-frame FPS. Requires a one-time ADB permission grant. No root."
        )
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val curMode = Prefs.getInt(this, Prefs.MODE, 0)
        modeNames.forEachIndexed { i, n ->
            group.addView(RadioButton(this).apply {
                text = n; textSize = 16f; setTextColor(Color.WHITE); id = 1000 + i; isChecked = i == curMode
            })
            group.addView(text(modeDesc[i], 12f, false, 0x99FFFFFF.toInt()).apply { setPadding(dp(40), 0, 0, dp(8)) })
        }
        group.setOnCheckedChangeListener { _, id -> Prefs.set(this, Prefs.MODE, id - 1000) }
        col.addView(card("MEASUREMENT MODE", group, text("Mode changes take effect after you stop and start the overlay.", 12f, false, 0x99FFFFFF.toInt())))

        // recording
        btnRecOff = button("●  Record screen · mic OFF") { startRecord(false) }
        btnRecOn = button("●  Record screen · mic ON") { startRecord(true) }
        btnStopRec = button("■  Stop recording") { stopRecording() }
        col.addView(card("SCREEN RECORD  (saved to Download/${Config.FOLDER})",
            text("Quality", 13f, false, 0xCCFFFFFF.toInt()),
            segmented(qualities.map { "${it}p" }, qualities.indexOf(Prefs.getInt(this, Prefs.QUALITY, 1080)).coerceAtLeast(0)) {
                Prefs.set(this, Prefs.QUALITY, qualities[it])
            },
            text("Recording FPS (forced, never taken from the app)", 13f, false, 0xCCFFFFFF.toInt()),
            segmented(fpsList.map { "$it fps" }, fpsList.indexOf(Prefs.getInt(this, Prefs.FPS, 60)).coerceAtLeast(0)) {
                Prefs.set(this, Prefs.FPS, fpsList[it])
            },
            btnRecOff, btnRecOn, btnStopRec))

        // overlay appearance
        col.addView(card("OVERLAY APPEARANCE",
            seekRow("Update interval", " ms", 100, 2000, 100, Prefs.INTERVAL, 500),
            seekRow("Text size", " sp", 10, 30, 1, Prefs.TEXT, 16),
            seekRow("Background opacity", "%", 0, 100, 1, Prefs.OPACITY, 54),
            checkRow("Show FPS graph", Prefs.GRAPH, true),
            checkRow("Color by FPS", Prefs.COLOR, true),
            checkRow("Lock position (touch-through)", Prefs.LOCK, false)))

        // overlay stats
        btnStartOv = button("Start overlay") { startOverlayFlow() }
        btnStopOv = button("Stop overlay") { stopOverlay() }
        col.addView(card("OVERLAY STATS",
            checkRow("Show RAM used", Prefs.RAM, true),
            checkRow("Show battery used", Prefs.BATT, true),
            checkRow("Show power draw (W)", Prefs.POWER, true),
            checkRow("Show temperature and heat level", Prefs.TEMP, true),
            btnStartOv, btnStopOv))

        // ADB setup
        col.addView(card("EXACT MODE SETUP (OPTIONAL)",
            text("Only needed for the optional SurfaceFlinger measurement mode, not for Record + FPS layer. " +
                "Enable Developer options and USB debugging (or wireless debugging), then run this once from a computer:", 13f),
            text(Config.ADB_CMD, 13f, true).apply { typeface = Typeface.MONOSPACE },
            text("After granting, force-stop and reopen this app. No root is required.", 13f),
            button("Copy ADB command") {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("adb", Config.ADB_CMD))
                toast("ADB command copied")
            }))

        col.addView(card("CONTROL CENTER TILES",
            text("Add these two tiles from the Quick Settings / Control Center edit mode:\n" +
                "• FPS Record — starts Record + FPS layer\n• FPS Capture — starts Screen capture\n\n" +
                "Projection modes still show Android's capture consent dialog.", 13f)))

        col.addView(card("ABOUT",
            text("• Works from Android 5.0 up, without root.\n" +
                "• Record + FPS layer saves clips to Download/${Config.FOLDER}, with the mic off or on, at the quality and fps you pick.\n" +
                "• Record mode measures FPS from the same screen capture used for the video, so no ADB permission is required.\n" +
                "• Android asks for screen-capture consent each start; the status-bar capture indicator stays visible.\n" +
                "• Some apps block overlays or use secure content; FPS may show 0 there.\n" +
                "• Screen-capture FPS follows visually distinct frames and may cap at the capture refresh rate. " +
                "The optional ADB SurfaceFlinger mode reads the game layer directly.", 13f)))

        // contact pill
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = glass(30)
            setPadding(dp(18), dp(10), dp(22), dp(10))
            addView(telegramIcon(), LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) })
            addView(text("Contact me", 15f, true))
            setOnClickListener { openTelegram(this@MainActivity) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8); gravity = Gravity.CENTER_HORIZONTAL })

        return ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(-1, -2)) }
    }

    // ---- status ------------------------------------------------------------------------------
    private fun refresh() {
        val rec = CaptureService.isRecording
        status.text = "Overlay permission: ${if (overlayGranted()) "granted" else "not granted"}\n" +
            "ADB (DUMP) permission (SurfaceFlinger mode): ${if (dumpGranted()) "granted" else "not granted"}\n" +
            "Overlay service: ${if (OverlayService.running) "running" else "stopped"}\n" +
            "Screen capture: ${if (rec) "recording" else if (CaptureService.isRunning) "active" else "inactive"}"
        tint(btnRecOff, if (rec) 0x22FFFFFF else 0x992AABEE.toInt())
        tint(btnRecOn, if (rec) 0x22FFFFFF else 0x99E53935.toInt())
        tint(btnStopRec, if (rec) 0x99E53935.toInt() else 0x22FFFFFF)
        btnStopOv.alpha = if (OverlayService.running || CaptureService.isRunning) 1f else 0.4f
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---- permissions & flows -----------------------------------------------------------------
    private fun askOverlay() {
        if (overlayGranted()) { toast("Overlay permission already granted"); return }
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (hasPerm(Manifest.permission.POST_NOTIFICATIONS)) toast("Notifications already allowed")
            else requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 99)
        } else if (Build.VERSION.SDK_INT >= 26) {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } else toast("Notifications are allowed by default on this Android version")
    }

    private fun requestPerms(need: List<String>, then: () -> Unit) {
        if (need.isEmpty() || Build.VERSION.SDK_INT < 23) { then(); return }
        afterPerms = then
        requestPermissions(need.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) { val a = afterPerms; afterPerms = null; a?.invoke() }  // denied mic = record without sound
    }

    private fun handleAuto(i: Intent?) {
        val intent = i ?: return
        val a = intent.getStringExtra("auto") ?: return
        intent.removeExtra("auto")
        when (a) {
            "record" -> startRecord(Prefs.getBool(this, Prefs.MIC, false))
            "capture" -> startCapture()
        }
    }

    private fun baseNeeds(): MutableList<String> {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        return need
    }

    private fun startOverlayFlow() {
        if (!overlayGranted()) { askOverlay(); return }
        when {
            Prefs.getInt(this, Prefs.MODE, 0) == 1 -> startRecord(Prefs.getBool(this, Prefs.MIC, false))
            useSurfaceFlinger() || CaptureService.isRunning -> {
                if (!OverlayService.running) startFg(Intent(this, OverlayService::class.java))
            }
            else -> startCapture()
        }
    }

    private fun startCapture() {
        if (!overlayGranted()) { askOverlay(); return }
        if (CaptureService.isRunning) {
            if (!OverlayService.running) startFg(Intent(this, OverlayService::class.java))
            return
        }
        pending = Pending.CAPTURE
        requestPerms(baseNeeds()) { askProjection() }
    }

    private fun startRecord(mic: Boolean) {
        Prefs.set(this, Prefs.MIC, mic)
        if (CaptureService.isRunning) { toast("Already running — stop it first"); return }
        val need = baseNeeds()
        if (mic && !hasPerm(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT < 29 && !hasPerm(Manifest.permission.WRITE_EXTERNAL_STORAGE)) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        pending = Pending.RECORD
        requestPerms(need) { askProjection() }
    }

    private fun askProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJ)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJ) return
        if (resultCode != RESULT_OK || data == null) { toast("Screen capture was not allowed"); pending = Pending.NONE; return }
        val record = pending == Pending.RECORD
        pending = Pending.NONE
        startFg(
            Intent(this, CaptureService::class.java)
                .setAction(CaptureService.ACTION_START)
                .putExtra(CaptureService.EXTRA_CODE, resultCode)
                .putExtra(CaptureService.EXTRA_DATA, data)
                .putExtra(CaptureService.EXTRA_RECORD, record)
                .putExtra(CaptureService.EXTRA_MIC, Prefs.getBool(this, Prefs.MIC, false))
        )
        if (overlayGranted() && !OverlayService.running) startFg(Intent(this, OverlayService::class.java))
    }

    private fun stopRecording() {
        if (CaptureService.isRunning) startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
    }

    private fun stopOverlay() {
        stopService(Intent(this, OverlayService::class.java))
        if (CaptureService.isRunning && !CaptureService.isRecording) stopRecording()
    }
}
