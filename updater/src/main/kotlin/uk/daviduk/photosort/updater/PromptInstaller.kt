package uk.daviduk.photosort.updater

import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageInstaller
import java.io.File

/** Installs through Android's own "Do you want to install this app?" prompt. */
object PromptInstaller {
    /** The user must allow "Install unknown apps" for the Updater once. */
    fun allowed(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun install(context: Context, targetPackage: String, apk: File, result: IntentSender) {
        val installer = context.packageManager.packageInstaller
        // A prompt that was never answered leaves its copy behind.
        installer.mySessions.forEach { try { installer.abandonSession(it.sessionId) } catch (_: Exception) {} }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(targetPackage)
        params.setSize(apk.length())
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                session.commit(result)
            } catch (e: Exception) {
                session.abandon()
                throw e
            }
        }
    }
}
