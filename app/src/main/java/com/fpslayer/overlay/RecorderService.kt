package com.fpslayer.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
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

class RecorderService : Service() {

    companion object {
        const val ACTION_START = "com.fpslayer.overlay.START"
        const val ACTION_STOP = "com.fpslayer.overlay.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "rec"
        private const val NOTIF_ID = 7
        @Volatile var isRecording = false
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var outUri: Uri? = null
    private var outPfd: ParcelFileDescriptor? = null
    private var outFile: File? = null
    private var outRaf: RandomAccessFile? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopRecording(); stopSelf() }
            ACTION_START -> if (!isRecording) begin(intent)
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val audio = Prefs.getBool(this, Prefs.MIC, false) &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        startFg(audio)
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return }
        try {
            startRecording(code, data, audio)
        } catch (e: Exception) {
            toast("Could not start recording: ${e.message}")
            abort()
            stopSelf()
        }
    }

    private fun startFg(audio: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Screen recording", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(
            this, 0, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("FPS Layer is recording")
            .setContentText("${Prefs.getInt(this, Prefs.QUALITY, 1080)}p · ${Prefs.getInt(this, Prefs.FPS, 60)} fps")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop", stopPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (audio && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTIF_ID, n, type)
        } else startForeground(NOTIF_ID, n)
    }

    @Suppress("DEPRECATION")
    private fun startRecording(code: Int, data: Intent, audio: Boolean) {
        val fps = Prefs.getInt(this, Prefs.FPS, 60)
        val shortSide = Prefs.getInt(this, Prefs.QUALITY, 1080)

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        val ratio = maxOf(dm.widthPixels, dm.heightPixels).toFloat() / minOf(dm.widthPixels, dm.heightPixels)
        val longSide = (shortSide * ratio).toInt() and 1.inv()
        val portrait = dm.heightPixels >= dm.widthPixels
        val outW = if (portrait) shortSide else longSide
        val outH = if (portrait) longSide else shortSide
        val bitrate = (outW.toLong() * outH * fps * 0.1)
            .coerceIn(4_000_000.0, 90_000_000.0)
            .toInt()

        val fd = openOutput()
        val mr = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        if (audio) mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (audio) {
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

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mpm.getMediaProjection(code, data)
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopRecording(); stopSelf() }
        }, main)
        projection = p
        display = p.createVirtualDisplay(
            "FpsLayerRec", outW, outH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, mr.surface, null, null
        )
        mr.start()
        isRecording = true
        toast("Recording ${outW}x$outH @ $fps fps")
    }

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

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        var ok = true
        try { r.stop() } catch (e: RuntimeException) { ok = false }
        r.reset(); r.release()
        display?.release(); display = null
        projection?.stop(); projection = null
        isRecording = false
        finishOutput(ok)
    }

    private fun abort() {
        try { recorder?.release() } catch (_: Exception) { }
        recorder = null
        display?.release(); display = null
        projection?.stop(); projection = null
        isRecording = false
        finishOutput(false)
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
        if (ok) toast("Saved to Download/${Config.FOLDER}")
    }

    private fun toast(s: String) = main.post { Toast.makeText(applicationContext, s, Toast.LENGTH_LONG).show() }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }
}
