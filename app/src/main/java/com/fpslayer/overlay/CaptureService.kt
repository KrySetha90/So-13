package com.fpslayer.overlay

import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import java.io.File
import java.io.FileDescriptor
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One projection service, two jobs:
 *  - capture  : screen capture only, counts frames for the FPS overlay
 *  - record   : Record + FPS layer -> video (mic off / mic on) at a forced 30/60/120 fps + live FPS
 */
class CaptureService : Service() {

    companion object {
        const val ACTION_START = "com.fpslayer.overlay.START"
        const val ACTION_STOP = "com.fpslayer.overlay.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_RECORD = "record"
        const val EXTRA_MIC = "mic"
        private const val NOTIF_ID = 7
        @Volatile var isRunning = false
        @Volatile var isRecording = false
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var gl: GlRecorder? = null
    private var reader: ImageReader? = null
    private var imgThread: HandlerThread? = null
    private var outUri: Uri? = null
    private var outPfd: ParcelFileDescriptor? = null
    private var outFile: File? = null
    private var outRaf: RandomAccessFile? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        when (intent.action) {
            ACTION_STOP -> { shutdown(); stopSelf() }
            ACTION_START -> if (!isRunning) begin(intent)
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val record = intent.getBooleanExtra(EXTRA_RECORD, false)
        val mic = record && intent.getBooleanExtra(EXTRA_MIC, false) &&
            hasPerm(android.Manifest.permission.RECORD_AUDIO)
        enterForeground(record, mic)
        isRunning = true
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_DATA)
        if (data == null) { shutdown(); stopSelf(); return }
        try {
            FpsEngine.reset()
            if (record) startRecording(code, data, mic) else startCapture(code, data)
        } catch (e: Exception) {
            toast("Could not start: ${e.message}")
            shutdown(); stopSelf()
        }
    }

    private fun enterForeground(record: Boolean, mic: Boolean) {
        val n = buildNotification(
            "capture", "Screen capture", if (record) "FPS Layer is recording" else "FPS Layer capture active",
            if (record) "${Prefs.getInt(this, Prefs.QUALITY, 1080)}p · ${Prefs.getInt(this, Prefs.FPS, 60)} fps" +
                (if (mic) " · mic on" else " · mic off") else "Measuring FPS",
            ACTION_STOP, CaptureService::class.java
        )
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (mic && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTIF_ID, n, type)
        } else startForeground(NOTIF_ID, n)
    }

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
    }

    private fun newProjection(code: Int, data: Intent): MediaProjection {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mpm.getMediaProjection(code, data)
        // Must be registered before createVirtualDisplay on Android 14+
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { shutdown(); stopSelf() }
        }, main)
        projection = p
        return p
    }

    // ---- capture only ------------------------------------------------------------------------
    private fun startCapture(code: Int, data: Intent) {
        val dm = realMetrics()
        val cw = maxOf(2, dm.widthPixels / 4)
        val ch = maxOf(2, dm.heightPixels / 4)
        val t = HandlerThread("FpsCapture").also { it.start() }
        imgThread = t
        val r = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ ir ->
            try {
                while (true) {
                    val img = ir.acquireNextImage() ?: break
                    img.close()
                    FpsEngine.frames.incrementAndGet()
                }
            } catch (_: Exception) { }
        }, Handler(t.looper))
        reader = r
        val p = newProjection(code, data)
        display = p.createVirtualDisplay(
            "FpsLayerCapture", cw, ch, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
    }

    // ---- record + fps layer ------------------------------------------------------------------
    private fun startRecording(code: Int, data: Intent, mic: Boolean) {
        val fps = Prefs.getInt(this, Prefs.FPS, 60)
        val shortSide = Prefs.getInt(this, Prefs.QUALITY, 1080)
        val dm = realMetrics()
        val ratio = maxOf(dm.widthPixels, dm.heightPixels).toFloat() / minOf(dm.widthPixels, dm.heightPixels)
        val longSide = (shortSide * ratio).toInt() and 1.inv()
        val portrait = dm.heightPixels >= dm.widthPixels
        val outW = if (portrait) shortSide else longSide
        val outH = if (portrait) longSide else shortSide
        val bitrate = ((outW.toLong() * outH * fps) * 0.1)
            .coerceIn(4_000_000.0, 90_000_000.0)
            .toInt()

        val fd = openOutput()
        val mr = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        if (mic) mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (mic) {
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(128_000)
            mr.setAudioSamplingRate(44_100)
        }
        mr.setVideoSize(outW, outH)
        mr.setVideoFrameRate(fps)
        mr.setVideoEncodingBitRate(bitrate)
        mr.setOutputFile(fd)
        mr.prepare()
        recorder = mr

        val g = GlRecorder(mr.surface, outW, outH, fps)
        gl = g
        val input = g.prepare()
        val p = newProjection(code, data)
        display = p.createVirtualDisplay(
            "FpsLayerRec", outW, outH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null
        )
        mr.start()
        g.startLoop()
        isRecording = true
        toast("Recording ${outW}x$outH @ $fps fps · mic ${if (mic) "on" else "off"}")
    }

    /** /storage/emulated/0/Download/Screen_record_Fazk.me/ (created automatically) */
    private fun openOutput(): FileDescriptor {
        val name = "Screen_record_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/${Config.FOLDER}")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                ?: throw IllegalStateException("MediaStore insert failed")
            outUri = uri
            val pfd = contentResolver.openFileDescriptor(uri, "rw") ?: throw IllegalStateException("Cannot open output")
            outPfd = pfd
            return pfd.fileDescriptor
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), Config.FOLDER)
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Could not create recording directory")
        val f = File(dir, name)
        outFile = f
        val raf = RandomAccessFile(f, "rw")
        outRaf = raf
        return raf.fd
    }

    private fun shutdown() {
        if (!isRunning) return
        isRunning = false
        val wasRecording = isRecording
        isRecording = false
        try { display?.release() } catch (_: Exception) { }
        display = null
        try { gl?.release() } catch (_: Exception) { }
        gl = null
        try { reader?.close() } catch (_: Exception) { }
        reader = null
        imgThread?.quitSafely(); imgThread = null
        var ok = false
        val r = recorder
        recorder = null
        if (r != null) {
            ok = true
            try { r.stop() } catch (e: RuntimeException) { ok = false }   // too-short recording
            try { r.reset(); r.release() } catch (_: Exception) { }
        }
        val p = projection
        projection = null
        try { p?.stop() } catch (_: Exception) { }
        if (outUri != null || outFile != null) finishOutput(ok)
        if (wasRecording && ok) toast("Saved to Download/${Config.FOLDER}")
    }

    private fun finishOutput(ok: Boolean) {
        try { outPfd?.close() } catch (_: Exception) { }
        try { outRaf?.close() } catch (_: Exception) { }
        val uri = outUri
        val file = outFile
        if (uri != null) {
            if (ok) contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            else contentResolver.delete(uri, null, null)
        } else if (file != null) {
            if (ok) MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
            else file.delete()
        }
        outPfd = null; outRaf = null; outUri = null; outFile = null
    }

    private fun toast(s: String) = main.post { Toast.makeText(applicationContext, s, Toast.LENGTH_LONG).show() }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}

