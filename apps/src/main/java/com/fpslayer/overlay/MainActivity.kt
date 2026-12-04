package com.fpslayer.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.*

class MainActivity : Activity() {

    private lateinit var recBtn: TextView
    private val REQ_PROJECTION = 42
    private val REQ_PERMS = 43

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        setupBackdrop()
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        refreshRecordButton()
    }

    /** Real frosted glass over the wallpaper on Android 12+, dark gradient fallback elsewhere. */
    private fun setupBackdrop() {
        if (Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled) {
            window.setBackgroundBlurRadius(100)
            window.setBackgroundDrawable(ColorDrawable(0x66000000))
        } else {
            window.setBackgroundDrawable(
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFF0B1020.toInt(), 0xFF1B2A4A.toInt())
                )
            )
        }
    }

    private fun text(s: String, sizeSp: Float, bold: Boolean = false, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = s; textSize = sizeSp; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun card(title: String, content: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(22)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            addView(text(title, 13f, true, 0xCCFFFFFF.toInt()))
            addView(content, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }

    /** Glass segmented selector. */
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

    private fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text(label, 15f), LinearLayout.LayoutParams(0, -2, 1f))
            addView(Switch(this@MainActivity).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, c -> onChange(c) }
            })
        }

    private fun buildUi(): View {
        val qualities = listOf(720, 1080, 1440)
        val fpsList = listOf(30, 60, 120)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(56), dp(20), dp(28))
        }

        // header with small Telegram dot at top-right
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text("FPS Layer", 28f, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(telegramIcon(34), LinearLayout.LayoutParams(dp(34), dp(34)))
        }
        col.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })

        col.addView(card("QUALITY", segmented(qualities.map { "${it}p" }, qualities.indexOf(Prefs.quality(this)).coerceAtLeast(0)) {
            Prefs.setQuality(this, qualities[it])
        }))
        col.addView(card("RECORDING FPS (forced, not taken from the screen)",
            segmented(fpsList.map { "$it fps" }, fpsList.indexOf(Prefs.fps(this)).coerceAtLeast(0)) {
                Prefs.setFps(this, fpsList[it])
            }))
        col.addView(card("OPTIONS", LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(switchRow("Sound (microphone)", Prefs.audio(this@MainActivity)) { Prefs.setAudio(this@MainActivity, it) })
            addView(switchRow("FPS overlay layer", OverlayService.running) { toggleOverlay(it) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        }))

        recBtn = text("", 18f, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(18))
            setOnClickListener { onRecordClick() }
        }
        col.addView(recBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        col.addView(text("Saved to Download/${Config.FOLDER}", 12f, false, 0x99FFFFFF.toInt()).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // "Contact me" pill
        val contact = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = glass(30)
            setPadding(dp(18), dp(10), dp(22), dp(10))
            addView(telegramIcon(30), LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) })
            addView(text("Contact me", 15f, true))
            setOnClickListener { openTelegram(this@MainActivity) }
        }
        col.addView(contact, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(26); gravity = Gravity.CENTER_HORIZONTAL })

        return ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(-1, -2)) }
    }

    private fun telegramIcon(sizeDp: Int) = ImageView(this).apply {
        setImageResource(R.drawable.telegram_logo)
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2AABEE.toInt()) }
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        setOnClickListener { openTelegram(this@MainActivity) }
    }

    private fun refreshRecordButton() {
        val rec = RecorderService.isRecording
        recBtn.text = if (rec) "■  Stop recording" else "●  Start recording"
        recBtn.setTextColor(Color.WHITE)
        recBtn.background = glass(26, if (rec) 0x99E53935.toInt() else 0x992AABEE.toInt(), 0xAAFFFFFF.toInt())
    }

    // ---- overlay -----------------------------------------------------------------------------
    private fun toggleOverlay(on: Boolean) {
        if (on) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow “Display over other apps”, then turn this on again", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return
            }
            startService(Intent(this, OverlayService::class.java))
        } else stopService(Intent(this, OverlayService::class.java))
    }

    // ---- recording ---------------------------------------------------------------------------
    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun onRecordClick() {
        if (RecorderService.isRecording) {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
            recBtn.postDelayed({ refreshRecordButton() }, 700)
            return
        }
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        if (Prefs.audio(this) && !granted(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT < 29 && !granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (need.isEmpty()) askProjection() else requestPermissions(need.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) askProjection()   // denied audio simply records without sound
    }

    private fun askProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROJECTION && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, RecorderService::class.java)
                .setAction(RecorderService.ACTION_START)
                .putExtra(RecorderService.EXTRA_CODE, resultCode)
                .putExtra(RecorderService.EXTRA_DATA, data)
            startForegroundService(i)
            recBtn.postDelayed({ refreshRecordButton() }, 900)
        }
    }
}
