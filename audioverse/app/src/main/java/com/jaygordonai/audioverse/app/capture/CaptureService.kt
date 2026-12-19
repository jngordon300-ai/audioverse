package com.jaygordonai.audioverse.app.capture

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
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Keeps capture jobs alive with the screen off and shows their progress. Stops when the queue is empty. */
class CaptureService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Media Capture", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, NOTE_ID, note("Preparing…", -1),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        scope.launch {
            CaptureEngine.jobs.collectLatest {
                val s = CaptureEngine.summary()
                if (s == null) { ServiceCompat.stopForeground(this@CaptureService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
                else nm.notify(NOTE_ID, note(s.first, s.second))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onTimeout(startId: Int, fgsType: Int) {   // Android 15 data-sync time limit
        CaptureEngine.jobs.value.filter { it.active }.forEach { CaptureEngine.cancel(it.id) }
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun note(text: String, pct: Int): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Media Capture")
            .setContentText(text)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "capture"
        private const val NOTE_ID = 4120
        fun start(ctx: Context) {
            try { ctx.startForegroundService(Intent(ctx, CaptureService::class.java)) }
            catch (e: Exception) { /* Started from the background: jobs still run while AudioVerse is open. */ }
        }
    }
}
