package com.zimujun.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.zimujun.app.MainActivity
import com.zimujun.app.R
import com.zimujun.app.model.CaptureSource

/**
 * 前台服务通知与结束提示通知构建器。
 */
class CaptureNotifier(private val context: Context) {
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createChannel()
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "字幕君运行状态",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "用于保持离线悬浮字幕前台运行并提供暂停、解锁与停止按钮"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun buildRunningNotification(
        statusText: String,
        source: CaptureSource,
        paused: Boolean,
        locked: Boolean,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val toggleAction = if (paused) {
            NotificationCompat.Action(
                0,
                "恢复",
                servicePendingIntent(AudioCaptureService.ACTION_RESUME, 1),
            )
        } else {
            NotificationCompat.Action(
                0,
                "暂停",
                servicePendingIntent(AudioCaptureService.ACTION_PAUSE, 2),
            )
        }

        val unlockAction = if (locked) {
            NotificationCompat.Action(
                0,
                "解锁",
                servicePendingIntent(AudioCaptureService.ACTION_UNLOCK, 3),
            )
        } else {
            null
        }

        val stopAction = NotificationCompat.Action(
            0,
            "停止",
            servicePendingIntent(AudioCaptureService.ACTION_STOP, 4),
        )

        val sourceLabel = if (source == CaptureSource.PLAYBACK_CAPTURE) "系统内录" else "麦克风拾音"
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_subtitle)
            .setContentTitle("字幕君 · $sourceLabel")
            .setContentText(statusText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(toggleAction)
        if (unlockAction != null) {
            builder.addAction(unlockAction)
        }
        builder.addAction(stopAction)
        return builder.build()
    }

    fun notifyProjectionStoppedBySystem() {
        val openIntent = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_subtitle)
            .setContentTitle("字幕君已停止")
            .setContentText("录屏授权已因锁屏或手动停止而结束，点此重新开启")
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(STOPPED_NOTIFICATION_ID, notification) }
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, AudioCaptureService::class.java).setAction(action)
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val CHANNEL_ID = "zimujun_capture_channel"
        const val NOTIFICATION_ID = 1001
        const val STOPPED_NOTIFICATION_ID = 1002
    }
}
