package com.zimujun.app.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.zimujun.app.MainActivity
import com.zimujun.app.model.ServiceState

/**
 * 下拉控制中心快捷设置磁贴（P1）：一键启停悬浮字幕。
 */
class SubtitleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val running = AudioCaptureService.state.value == ServiceState.RUNNING_CAPTURE ||
            AudioCaptureService.state.value == ServiceState.PAUSED ||
            AudioCaptureService.state.value == ServiceState.LOADING_MODELS

        if (running) {
            val stopIntent = Intent(this, AudioCaptureService::class.java)
                .setAction(AudioCaptureService.ACTION_STOP)
            startService(stopIntent)
            qsTile?.apply {
                state = Tile.STATE_INACTIVE
                label = "字幕君"
                updateTile()
            }
        } else {
            val launchIntent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_AUTO_START, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    20,
                    launchIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(launchIntent)
            }
        }
    }

    private fun syncTileState() {
        val active = AudioCaptureService.state.value == ServiceState.RUNNING_CAPTURE ||
            AudioCaptureService.state.value == ServiceState.PAUSED
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = if (active) "字幕运行中" else "字幕君"
            updateTile()
        }
    }
}
