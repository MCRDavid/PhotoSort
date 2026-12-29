package uk.daviduk.photosort.updater

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import uk.daviduk.photosort.core.UpdateTarget

/**
 * Puts a checked app file in the phone's Downloads folder, for the user to open from there.
 * The phone's own file app then shows Android's install question. The Updater does not ask for
 * "install unknown apps" itself: Play Protect blocked it as harmful when it did.
 */
object DownloadsCopy {
    fun nameFor(target: UpdateTarget) = "${target.title}.apk"

    fun save(context: Context, target: UpdateTarget, apk: File): Uri {
        val store = context.contentResolver
        val all = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        // Only ever finds copies this app saved: it has no access to other files.
        store.delete(all, "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?", arrayOf(nameFor(target), context.packageName))
        val uri = store.insert(all, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nameFor(target))
            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: error("Android would not save to Downloads")
        try {
            store.openOutputStream(uri)!!.use { out -> apk.inputStream().use { it.copyTo(out) } }
            store.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            store.delete(uri, null, null)
            throw e
        }
        return uri
    }

    fun open(context: Context) = context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
