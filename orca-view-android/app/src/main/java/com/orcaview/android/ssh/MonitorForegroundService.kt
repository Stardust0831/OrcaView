package com.orcaview.android.ssh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.orcaview.android.MainActivity

/**
 * 超算监控后台保活前台服务（Foreground Service · dataSync）：
 * - 切后台或锁屏期间保持常驻低打扰状态栏通知，防止安卓 Doze 立即杀死 SSH/SFTP 增量拉取；
 * - 作业收敛、正常结束或异常报错时，发出高优先级系统推送通知提醒用户。
 */
class MonitorForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "OrcaView 超算监控运行中"
                val body = intent?.getStringExtra(EXTRA_BODY) ?: "正在按设定间隔增量同步远端输出…"
                val notif = buildStatusNotification(this, title, body)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID_ONGOING, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID_ONGOING, notif)
                }
            }
        }
        return START_STICKY
    }

    companion object {
        private const val CHANNEL_ONGOING = "orcaview_ssh_monitor_ongoing"
        private const val CHANNEL_ALERTS = "orcaview_ssh_monitor_alerts"
        private const val NOTIF_ID_ONGOING = 4010
        private const val NOTIF_ID_ALERT_BASE = 4100
        private const val ACTION_UPDATE = "com.orcaview.android.action.MONITOR_UPDATE"
        private const val ACTION_STOP = "com.orcaview.android.action.MONITOR_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_BODY = "body"

        private var alertSeq = 0

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ONGOING) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ONGOING,
                        "超算后台同步状态 / HPC Sync Status",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "保持 SSH/SFTP 后台增量监控活跃 / Keeps remote SSH/SFTP polling active"
                    }
                )
            }
            if (nm.getNotificationChannel(CHANNEL_ALERTS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ALERTS,
                        "作业完成与异常提醒 / Job Alerts",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "ORCA 优化收敛、正常完成或异常终止提醒 / Alerts when jobs converge, finish, or fail"
                    }
                )
            }
        }

        private fun buildStatusNotification(context: Context, title: String, body: String): Notification {
            val launch = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_ONGOING)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build()
        }

        fun updateStatus(context: Context, title: String, body: String) {
            runCatching {
                ensureChannels(context)
                val intent = Intent(context, MonitorForegroundService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_BODY, body)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                val intent = Intent(context, MonitorForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            }
        }

        fun notifyEvent(context: Context, title: String, body: String) {
            runCatching {
                ensureChannels(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val launch = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pi = PendingIntent.getActivity(
                    context,
                    1,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(pi)
                    .build()
                nm.notify(NOTIF_ID_ALERT_BASE + (++alertSeq % 20), notif)
            }
        }
    }
}
