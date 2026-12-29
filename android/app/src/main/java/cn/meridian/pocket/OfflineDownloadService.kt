package cn.meridian.pocket

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock

class OfflineDownloadService : Service() {
    companion object {
        private const val ID = 7401
        private const val CHANNEL = "offline"
        private var pause: (() -> Unit)? = null
        private var lost: ((OfflineServiceLoss) -> Unit)? = null
        private var serial = 0
        private var latest = OfflineRouteState()
        private var running: OfflineDownloadService? = null
        private var lastUpdate = 0L
        private var owner: Any? = null

        internal fun begin(
            context: Context, task: Any, state: OfflineRouteState, onPause: () -> Unit,
            onLost: (OfflineServiceLoss) -> Unit = {}
        ): Boolean {
            if (owner != null && owner !== task) return false
            latest = state
            if (owner === task) return true
            pause = onPause
            lost = onLost
            owner = task
            serial++
            return runCatching {
                context.startForegroundService(Intent(context, OfflineDownloadService::class.java)) != null
            }.getOrDefault(false).also {
                if (!it) detach()
            }
        }

        internal fun progress(task: Any, state: OfflineRouteState) {
            if (task !== owner) return
            latest = state
            val now = SystemClock.elapsedRealtime()
            if (now - lastUpdate < 700) return
            lastUpdate = now
            running?.refresh()
        }

        internal fun finish(task: Any) {
            if (owner !== task) return
            detach()
            running?.end()
        }

        private fun detach() {
            owner = null
            pause = null
            lost = null
            latest = OfflineRouteState()
            lastUpdate = 0L
        }
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, serial,
            Intent(this, javaClass).setAction("pause").putExtra("job", serial), flags)
        val item = latest.active
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Meridian · 离线准备")
            .setContentText(if (item.name.isBlank()) "正在检查缓存" else item.caption + "  " + item.stage)
            .setProgress(100, item.percent ?: 0, item.percent == null)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "暂停", stop).build())
            .build()
    }

    private fun refresh() {
        runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification()) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "pause") {
            if (intent.getIntExtra("job", -1) == serial) pause?.invoke()
            if (owner == null) end()
            return START_NOT_STICKY
        }
        // A quick cache hit may finish before Android delivers this start.
        // Fulfil the foreground start contract even in that race, then exit.
        val promoted = runCatching {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "离线准备", NotificationManager.IMPORTANCE_LOW)
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(ID, notification())
        }.isSuccess
        if (!promoted) {
            release(OfflineServiceLoss.RESTRICTED)
            return START_NOT_STICKY
        }
        running = this
        if (owner == null) end()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        release(OfflineServiceLoss.TIMEOUT)
    }

    private fun release(reason: OfflineServiceLoss) {
        val callback = lost
        detach()
        // Stop the foreground service immediately, before any cache checks.
        end()
        callback?.invoke(reason)
    }

    private fun end() {
        if (running === this) running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running === this) {
            running = null
            val callback = lost
            detach()
            callback?.invoke(OfflineServiceLoss.STOPPED)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null
}
