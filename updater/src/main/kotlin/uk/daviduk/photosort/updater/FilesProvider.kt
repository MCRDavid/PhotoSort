package uk.daviduk.photosort.updater

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.FileNotFoundException
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.core.UpdateTarget

/** Hands checked model files to PhotoSort, read only. Answers no other app. */
class FilesProvider : ContentProvider() {
    override fun onCreate() = true

    private fun checkCaller() {
        val caller = Binder.getCallingUid()
        if (caller != Process.myUid() &&
            context!!.packageManager.checkSignatures(caller, Process.myUid()) != PackageManager.SIGNATURE_MATCH
        ) throw SecurityException("Only PhotoSort and DownloadSort may use this")
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        checkCaller()
        when (method) {
            "status" -> {
                Updates.checkIfDue()
                return Bundle().apply {
                    putStringArray("models", ModelFiles.ALL.filter(Updates::hasModel).map { it.name }.toTypedArray())
                    // Only news about the app that asks, or about this one. Android vouches for the caller's name.
                    putBoolean("update", Updates.state.value.updates.any { it.target == UpdateTarget.UPDATER || it.target.packageName == callingPackage })
                }
            }
            "imported" -> ModelFiles.byName(arg)?.let(Updates::modelImported)
        }
        return null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        checkCaller()
        // Only the four known names, never a path from the caller.
        val model = ModelFiles.byName(uri.lastPathSegment)
        if (mode != "r" || model == null || !Updates.hasModel(model)) throw FileNotFoundException()
        return ParcelFileDescriptor.open(Updates.modelFile(model), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
