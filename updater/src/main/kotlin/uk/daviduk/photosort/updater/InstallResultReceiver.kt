package uk.daviduk.photosort.updater

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import uk.daviduk.photosort.core.UpdateTarget

/** Hears how an install went. Not exported: only the installer gets its PendingIntent. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val target = UpdateTarget.entries.firstOrNull { it.name == intent.getStringExtra("target") }
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Updates.installEnded(target, null)
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Not expected through Shizuku, but if Android asks, show its question.
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let {
                    try { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                }
                Updates.installEnded(target, "Android asked for confirmation")
            }
            else -> Updates.installEnded(target, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android refused it")
        }
    }

    companion object {
        fun sender(context: Context, target: UpdateTarget): IntentSender = PendingIntent.getBroadcast(
            context, target.ordinal,
            Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName).putExtra("target", target.name),
            // Mutable: the installer adds the result.
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        ).intentSender
    }
}
