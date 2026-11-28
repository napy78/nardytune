package com.napy.musicplayer.sync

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Servizio in primo piano: la copia continua anche a schermo spento o con l'app chiusa. */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { SyncBus.cancel = true; return START_NOT_STICKY }
        if (SyncBus.state.value.running) return START_NOT_STICKY
        val sources = SyncPrefs.sources(this)
        val localDir = SyncPrefs.localDir(this)
        ensureChannel()
        val n = notif("Avvio sincronizzazione...", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "narditune:sync").apply { acquire(6 * 3600_000L) }
        scope.launch {
            try {
                SmbSync(applicationContext).run(sources, localDir) { update() }
            } finally {
                val s = SyncBus.state.value
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(ID + 1, notif(s.message, 0, 0, ongoing = false))
                wake?.let { if (it.isHeld) it.release() }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun update() {
        val s = SyncBus.state.value
        val text = if (s.phase.startsWith("Ricerca")) s.message
        else if (s.total == 0) s.message else "${s.done}/${s.total} brani · ${s.copied} copiati"
        getSystemService(NotificationManager::class.java).notify(ID, notif(text, s.done, s.total))
    }

    private fun notif(text: String, done: Int, total: Int, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(
            this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("NardiTune - sincronizzazione")
            .setContentText(text).setContentIntent(open)
            .setOngoing(ongoing).setOnlyAlertOnce(true).setAutoCancel(!ongoing)
        if (ongoing) {
            b.setProgress(total, done, total == 0)
            b.addAction(
                0, "Ferma",
                PendingIntent.getService(
                    this, 1, Intent(this, SyncService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        return b.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CH, "Sincronizzazione", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onDestroy() { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); super.onDestroy() }

    companion object {
        const val CH = "sync"
        const val ID = 4201
        const val ACTION_STOP = "narditune.sync.STOP"
        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, SyncService::class.java))
        fun stop(c: Context) { SyncBus.cancel = true }
    }
}
