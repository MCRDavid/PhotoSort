package uk.daviduk.photosort.scan

import android.os.Environment
import java.io.File
import uk.daviduk.photosort.core.MovePlanner

data class FoundFolder(val path: String, val photos: Int, val hidden: Boolean)

/** Finds folders with photos anywhere in the phone's shared storage. Reads names only. */
object Folders {
    /** Where photos the user deletes wait until the bin is emptied. */
    const val BIN = ".PhotoSort bin"
    val root: File get() = Environment.getExternalStorageDirectory()

    /** Other apps' private data and system bins, which are not the user's albums. */
    private val skipNames = setOf(".thumbnails", ".trash", ".trashed", ".recycle", ".globaltrash", ".cache", "cache", ".face", BIN.lowercase())

    fun photosIn(folder: File): List<File>? =
        folder.listFiles { f -> MovePlanner.isPhoto(f.name) && f.isFile }?.sortedBy { it.name }

    fun find(start: File = root): List<FoundFolder> {
        val found = ArrayList<FoundFolder>()
        val android = File(root, "Android").path
        fun visit(dir: File, hidden: Boolean, depth: Int) {
            if (depth > 12) return
            val children = dir.listFiles() ?: return
            val photos = children.count { MovePlanner.isPhoto(it.name) && it.isFile }
            if (photos > 0) found += FoundFolder(dir.path, photos, hidden)
            for (c in children) {
                if (!c.isDirectory || c.name.lowercase() in skipNames) continue
                // Android/media holds WhatsApp photos, but data and obb belong to other apps.
                if (dir.path == android && c.name != "media") continue
                visit(c, hidden || c.name.startsWith("."), depth + 1)
            }
        }
        visit(start, false, 0)
        return found.sortedBy { it.path.lowercase() }
    }
}
