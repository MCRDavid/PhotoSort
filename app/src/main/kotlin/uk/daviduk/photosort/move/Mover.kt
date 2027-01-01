package uk.daviduk.photosort.move

import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.IOException
import uk.daviduk.photosort.core.MovePlanner
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.MoveRecord
import uk.daviduk.photosort.data.MoveState
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.scan.Folders

data class MoveResult(val batch: Long, val moved: Int, val problems: List<String>)

/** One file and the folder it should go to. */
class Move(val photoId: Long, val file: File, val folder: File)

/**
 * The only code that changes the user's files, and all it does is rename them. A rename on
 * the same storage does not touch the contents, so dates and EXIF stay as they were.
 *
 * There is no copy anywhere here. If a rename is not possible, the file stays where it is and the
 * reason is reported. "Deleting" a photo renames it into a hidden bin folder, so it can be put
 * back. Only [emptyBin] removes files, and only ones in the bin that the user put there.
 */
class Mover(private val db: Db, private val changed: (List<String>) -> Unit = {}) {

    fun move(moves: List<Move>): MoveResult {
        val batch = db.nextBatch()
        var moved = 0
        val problems = ArrayList<String>()
        val touched = ArrayList<String>()
        for (m in moves) {
            try {
                val target = rename(m.file, m.folder, m.file.name, m.photoId, batch) ?: continue
                moved++
                touched += m.file.path; touched += target.path
            } catch (e: MoveProblem) {
                problems += "${m.file.name}: ${e.message}"
            }
        }
        if (touched.isNotEmpty()) changed(touched)
        return MoveResult(batch, moved, problems)
    }

    /** Puts files back where they came from, newest first. */
    fun undo(records: List<MoveRecord>): MoveResult {
        var moved = 0
        val problems = ArrayList<String>()
        val touched = ArrayList<String>()
        for (r in records.sortedByDescending { it.id }) {
            if (r.state != MoveState.DONE) continue
            val now = File(r.to)
            val original = File(r.from)
            try {
                if (!now.isFile) throw MoveProblem("it is no longer in ${now.parentFile?.name}")
                if (now.length() != r.bytes) throw MoveProblem("a different file is there now")
                val folder = original.parentFile!!
                prepare(now, folder)
                val name = MovePlanner.freeName(original.name) { File(folder, it).exists() }
                val back = File(folder, name)
                val modified = now.lastModified()
                rawRename(now, back)
                confirm(back, r.bytes, modified)
                db.inTransaction {
                    db.finishMove(r.id, MoveState.UNDONE, if (name != original.name) "Put back as $name" else null)
                    db.photoMoved(r.photoId, back.path, db.folderId(folder.path))
                }
                moved++
                touched += now.path; touched += back.path
            } catch (e: MoveProblem) {
                problems += "${now.name}: ${e.message}"
            }
        }
        if (touched.isNotEmpty()) changed(touched)
        return MoveResult(records.firstOrNull()?.batch ?: 0, moved, problems)
    }

    /** Moves photos the user no longer wants to the bin on the same storage. */
    fun toBin(photos: List<Photo>): MoveResult = move(photos.map {
        val bin = binFor(it.path)
        try { bin.mkdirs(); File(bin, ".nomedia").createNewFile() } catch (_: IOException) {}
        Move(it.id, File(it.path), bin)
    })

    /** Photos in the bin that can still be put back. */
    fun inBin(): List<MoveRecord> = db.moves().filter { it.state == MoveState.DONE && it.note != EMPTIED && isBin(File(it.to).parentFile) && File(it.to).exists() }

    /** Deletes [records] for good. Called only after the user confirmed it. Returns how many went. */
    fun emptyBin(records: List<MoveRecord>): Int = records.mapNotNull { db.move(it.id) }.count { r ->
        val file = File(r.to)
        // Checked again here, because this is the one step that cannot be undone.
        if (r.state != MoveState.DONE || !isBin(file.parentFile) || !file.isFile || file.length() != r.bytes) return@count false
        if (!file.delete()) return@count false
        db.finishMove(r.id, MoveState.DONE, EMPTIED)
        db.forgetPhotos(listOf(r.photoId))
        true
    }

    /** Settles moves that were under way if the app or phone stopped. */
    fun recover() {
        for (r in db.pendingMoves()) {
            val from = File(r.from); val to = File(r.to)
            if (!from.exists() && to.isFile && to.length() == r.bytes) finish(r.id, r.photoId, to)
            else db.finishMove(r.id, MoveState.FAILED, "The app stopped before this move. The file was not moved.")
        }
    }

    private fun rename(file: File, folder: File, name: String, photoId: Long, batch: Long): File? {
        if (!file.isFile) throw MoveProblem("it is no longer there")
        if (file.parentFile?.canonicalPath == folder.canonicalPath) return null
        prepare(file, folder)
        val target = File(folder, MovePlanner.freeName(name) { File(folder, it).exists() })
        val bytes = file.length(); val modified = file.lastModified()
        // Written first, so a crash halfway can always be traced and undone.
        val id = db.startMove(batch, photoId, file.path, target.path, bytes, modified, System.currentTimeMillis())
        try {
            rawRename(file, target)
            confirm(target, bytes, modified)
        } catch (e: MoveProblem) {
            db.finishMove(id, MoveState.FAILED, e.message)
            throw e
        }
        finish(id, photoId, target)
        return target
    }

    private fun finish(id: Long, photoId: Long, target: File) = db.inTransaction {
        // A folder made by a move becomes one to learn from. An existing role is kept.
        db.photoMoved(photoId, target.path, db.folderId(target.parentFile!!.path, if (isBin(target.parentFile)) Role.NONE else Role.LEARN))
        // Nobody in a binned photo counts any more. Put back, it is checked for faces again.
        if (isBin(target.parentFile)) db.forgetFaces(photoId)
        db.finishMove(id, MoveState.DONE)
    }

    private fun prepare(file: File, folder: File) {
        if (!folder.isDirectory && !folder.mkdirs()) throw MoveProblem("the folder ${folder.name} could not be made")
        // Across two storages a "move" would be a copy and a delete, which is never done here.
        val same = try { Os.stat(file.path).st_dev == Os.stat(folder.path).st_dev } catch (e: ErrnoException) { false }
        if (!same) throw MoveProblem("${folder.name} is on different storage, so it cannot be moved safely")
    }

    private fun rawRename(from: File, to: File) {
        // A rename replaces an existing file without asking, so look once more.
        if (to.exists()) throw MoveProblem("a file with that name appeared in ${to.parentFile?.name}")
        try {
            Os.rename(from.path, to.path)
        } catch (e: ErrnoException) {
            throw MoveProblem("Android refused the move (${e.message})")
        }
    }

    private fun confirm(file: File, bytes: Long, modified: Long) {
        if (!file.isFile || file.length() != bytes) throw MoveProblem("the moved file could not be confirmed. It should be at ${file.path}")
        // A rename keeps the date. Put it back if this phone's storage changed it.
        if (file.lastModified() / 1000 != modified / 1000) file.setLastModified(modified)
    }

    private class MoveProblem(message: String) : Exception(message)

    companion object {
        const val EMPTIED = "Deleted for good"

        fun isBin(folder: File?) = folder?.name == Folders.BIN

        /** At the top of the storage the photo is on, because a rename cannot leave it. */
        fun binFor(path: String): File {
            val root = Folders.root
            val top = if (path.startsWith(root.path + "/")) root else File(path.split('/').take(3).joinToString("/"))
            return File(top, Folders.BIN)
        }
    }
}
