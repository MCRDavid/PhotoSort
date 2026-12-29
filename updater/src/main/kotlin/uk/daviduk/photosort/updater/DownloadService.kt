package uk.daviduk.photosort.updater

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** Keeps the model download going when the app is not on screen. */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("download", "Downloads", NotificationManager.IMPORTANCE_LOW))
        val note = NotificationCompat.Builder(this, "download")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Downloading models for PhotoSort")
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        Updates.downloadModels {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        fun start(context: Context) { context.startForegroundService(Intent(context, DownloadService::class.java)) }
    }
}
