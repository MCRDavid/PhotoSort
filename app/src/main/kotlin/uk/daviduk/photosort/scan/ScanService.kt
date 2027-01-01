package uk.daviduk.photosort.scan

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.launch
import uk.daviduk.photosort.MainActivity
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.R
import uk.daviduk.photosort.engine.Engines

/** Runs a scan with the screen off. The notification shows counts only, never names. */
class ScanService : Service() {
    @Volatile private var cancelled = false
    private var running = false
    private val app get() = application as PhotoSortApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            cancelled = true
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Scan progress", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, 1, notification(ScanProgress("Starting")), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (running) return START_NOT_STICKY
        running = true
        cancelled = false
        app.scan.value = ScanProgress("Starting")
        app.scanMessage.value = null
        app.scope.launch(app.work) {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhotoSort:scan")
            // Renewed as photos are done, so a very long scan is not cut short but a stuck one lets go.
            lock.setReferenceCounted(false)
            lock.acquire(LOCK_FOR)
            try {
                var shown = 0L
                Scanner(app.db, app.settings, app.sorter).scan(
                    openEngines = { Engines(app.models, app.db) },
                    cancelled = { cancelled },
                    waitIfHot = ::waitIfHot,
                    onScreen = ::onScreen,
                    build = app.build,
                    details = { app.scanDetails.value },
                ) { p ->
                    app.scan.value = p
                    val now = System.currentTimeMillis()
                    if (now - shown > 1000) {
                        shown = now
                        lock.acquire(LOCK_FOR)
                        getSystemService(NotificationManager::class.java).notify(1, notification(p))
                    }
                }
                app.scanMessage.value = if (cancelled) "Scan stopped. The photos done so far are ready to review, and the next scan carries on from here." else "Scan finished."
            } catch (e: Throwable) {
                app.problems.note("stopped a scan", e)
                app.scanMessage.value = "The scan stopped: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                lock.release()
                app.scan.value = null
                app.changed()
                running = false
                ServiceCompat.stopForeground(this@ScanService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun onScreen(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private var restedAt = 0L

    /** Works about half the time while Android says the phone is warm, and not at all while it is hot. */
    private fun waitIfHot() {
        val power = getSystemService(PowerManager::class.java)
        if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE && restedAt > 0) {
            Thread.sleep((SystemClock.elapsedRealtime() - restedAt).coerceIn(0, 3000))
        }
        while (!cancelled && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) Thread.sleep(2000)
        restedAt = SystemClock.elapsedRealtime()
    }

    private fun notification(p: ScanProgress) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle(p.stage)
        .setContentText(p.summary.ifEmpty { "PhotoSort is scanning" })
        .setProgress(p.total, p.done, p.total == 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, "Stop", PendingIntent.getService(this, 1, Intent(this, ScanService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    companion object {
        private const val CHANNEL = "scan"
        private const val STOP = "stop"
        private const val LOCK_FOR = 3600_000L
        fun start(context: Context) = context.startForegroundService(Intent(context, ScanService::class.java))
        fun stop(context: Context) = context.startService(Intent(context, ScanService::class.java).setAction(STOP))
    }
}
