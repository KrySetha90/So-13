package com.fpslayer.overlay

import android.annotation.TargetApi
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Control Center / Quick Settings tiles: "FPS Record" (record + FPS layer) and "FPS Capture" (screen capture). */
@TargetApi(24)
abstract class BaseTile(private val action: String) : TileService() {

    private fun active() =
        if (action == "record") CaptureService.isRecording else CaptureService.isRunning && !CaptureService.isRecording

    private fun refresh() {
        val t = qsTile ?: return
        t.state = if (active()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }

    override fun onStartListening() = refresh()

    override fun onClick() {
        if (active()) {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            if (action == "capture") stopService(Intent(this, OverlayService::class.java))
            refresh()
            return
        }
        val i = Intent(this, MainActivity::class.java).putExtra("auto", action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this, if (action == "record") 1 else 2, i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}

@TargetApi(24) class FpsRecordTileService : BaseTile("record")
@TargetApi(24) class FpsCaptureTileService : BaseTile("capture")
