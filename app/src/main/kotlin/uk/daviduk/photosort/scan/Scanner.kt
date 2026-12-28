package uk.daviduk.photosort.scan

import android.graphics.Bitmap
import android.os.SystemClock
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.data.Settings
import uk.daviduk.photosort.engine.Engines
import uk.daviduk.photosort.engine.PhotoReader

/** Time spent on each step, in milliseconds. */
data class Timing(
    val photos: Int = 0,
    val read: Long = 0,
    val explicit: Long = 0,
    val similarity: Long = 0,
    val faces: Long = 0,
    val facePhotos: Int = 0,
    val last: Long = 0,
    /** Real time. Less than the steps added up, because some run at the same time. */
    val wall: Long = 0,
) {
    val average get() = if (photos == 0) 0 else wall / photos
    fun describe(explicitOn: String, similarityOn: String): String = if (photos == 0) "No photos timed yet" else buildString {
        append("$photos photos, average $average ms each: ")
        append("reading ${read / photos}, explicit check ${explicit / photos} ($explicitOn), similarity ${similarity / photos} ($similarityOn)")
        if (facePhotos > 0) append(", faces ${faces / facePhotos}")
    }
}

data class ScanProgress(
    val stage: String,
    val done: Int = 0,
    val total: Int = 0,
    val timing: Timing = Timing(),
)

/** Reads photos and stores what the models say. Never changes, moves or deletes a file. */
class Scanner(private val db: Db, private val settings: Settings, private val sorter: Sorter) {

    fun scan(
        openEngines: () -> Engines,
        cancelled: () -> Boolean,
        waitIfHot: () -> Unit = {},
        report: (ScanProgress) -> Unit,
    ) {
        report(ScanProgress("Looking for photos"))
        val folders = db.folders().filter { it.role != Role.NONE }
        folders.forEach { syncFolder(it.id, File(it.path)) }
        if (cancelled()) return

        val limit = settings.explicitLimit
        db.dropPrivateFaces(limit)
        fun needsWork(p: Photo, role: Role) =
            p.problem == null && (p.explicit == null || (!p.facesDone && role != Role.PRIVATE && !isExplicit(p, limit) && p.queue != uk.daviduk.photosort.data.Queue.PRIVATE))

        val example = folders.filter { it.role == Role.PRIVATE || it.role == Role.LEARN }
            .flatMap { f -> db.photosIn(f.id).filter { needsWork(it, f.role) }.map { it to f.role } }
        val sort = folders.filter { it.role == Role.SORT }
            .flatMap { f -> db.photosIn(f.id).filter { needsWork(it, f.role) }.map { it to f.role } }
        val total = example.size + sort.size
        var timing = Timing()
        var done = 0
        if (total > 0) {
            report(ScanProgress("Loading the models", 0, total))
            val reader = Executors.newSingleThreadExecutor()
            try { openEngines().use { engines ->
                fun work(list: List<Pair<Photo, Role>>, stage: String, privateLook: ((Photo) -> Boolean)?) {
                    val waiting = ArrayDeque<Future<Pair<Bitmap, Long>>>()
                    var next = 0
                    try {
                        for ((photo, role) in list) {
                            // The next photos are opened while the models work on this one.
                            while (next < list.size && waiting.size < AHEAD) {
                                val file = File(list[next++].first.path)
                                waiting += reader.submit(Callable {
                                    val t = SystemClock.elapsedRealtime()
                                    PhotoReader.decode(file, Engines.PHOTO_SIDE) to SystemClock.elapsedRealtime() - t
                                })
                            }
                            if (cancelled()) return
                            waitIfHot()
                            val t0 = SystemClock.elapsedRealtime()
                            val opened = waiting.removeFirst()
                            try {
                                val (bitmap, readMs) = opened.get()
                                val now = try {
                                    analyse(engines, photo, role, limit, privateLook, timing, bitmap, readMs)
                                } finally {
                                    bitmap.recycle()
                                }
                                val took = SystemClock.elapsedRealtime() - t0
                                timing = now.copy(last = took, wall = timing.wall + took)
                            } catch (e: Throwable) {
                                val why = if (e is ExecutionException) e.cause ?: e else e
                                db.saveProblem(photo.id, when (why) {
                                    is OutOfMemoryError -> "Too large to read"
                                    is Exception -> "Could not be read"
                                    else -> throw why
                                })
                            }
                            done++
                            report(ScanProgress(stage, done, total, timing))
                        }
                    } finally {
                        waiting.forEach { try { it.get().first.recycle() } catch (_: Throwable) {} }
                    }
                }
                // Sorted folders first, so unsorted photos can be compared with private
                // folders before any face work.
                work(example, "Learning from your folders", null)
                val looksPrivate = if (cancelled()) null else sorter.privateLook()
                work(sort, "Checking photos to sort", looksPrivate)
                if (timing.photos > 0) db.setSetting("timing", timing.describe(engines.explicitOn, engines.similarityOn))
                db.setSetting("graphics", graphicsNote())
            } } finally { reader.shutdown() }
        }
        // After a stop too, so the photos done so far can be reviewed. The next scan carries on from there.
        report(ScanProgress("Grouping faces", done, total, timing))
        sorter.regroupPeople()
        report(ScanProgress("Working out suggestions", done, total, timing))
        sorter.refresh(train = true)
    }

    private fun isExplicit(p: Photo, limit: Float) = p.privacy ?: ((p.explicit ?: 1f) >= limit)

    /** For Settings: whether each model ran on the graphics chip, and if not, why. */
    private fun graphicsNote() = listOf("explicit" to "Explicit check", "similarity" to "Similarity").joinToString("\n") { (key, title) ->
        if (db.setting("gpu2_$key") == "no") "$title: not used (${db.setting("gpu2_${key}_why")})"
        else "$title: used (${db.setting("gpu2_${key}_way")})"
    }

    private fun analyse(
        engines: Engines, photo: Photo, role: Role, limit: Float,
        privateLook: ((Photo) -> Boolean)?, before: Timing, bitmap: Bitmap, readMs: Long,
    ): Timing {
        var read = readMs
        var explicitMs = 0L
        var similarityMs = 0L
        if (photo.explicit == null) {
            val a = engines.look(bitmap)
            explicitMs = a.explicitMs
            similarityMs = a.similarityMs
            val t = SystemClock.elapsedRealtime()
            val details = PhotoReader.details(File(photo.path))
            db.saveAnalysis(photo.id, a.explicit, a.vector, details.takenAt, details.lat, details.lon)
            read += SystemClock.elapsedRealtime() - t
        }
        val current = db.photo(photo.id) ?: return before
        var faceTime = 0L
        var faced = 0
        // The explicit answer is always in before any face work. None for private folders,
        // flagged photos, or photos that match a private folder.
        if (role != Role.PRIVATE && !isExplicit(current, limit) && (current.privacy == false || privateLook?.invoke(current) != true)) {
            val t = SystemClock.elapsedRealtime()
            db.saveFaces(photo.id, engines.faces(photo.id, bitmap))
            faceTime = SystemClock.elapsedRealtime() - t
            faced = 1
        }
        return before.copy(
            photos = before.photos + 1, read = before.read + read, explicit = before.explicit + explicitMs,
            similarity = before.similarity + similarityMs, faces = before.faces + faceTime, facePhotos = before.facePhotos + faced,
        )
    }

    private companion object { const val AHEAD = 3 }

    /** Matches the database to the folder: adds new photos, forgets missing ones. */
    private fun syncFolder(folderId: Long, dir: File) {
        // Null means the folder could not be read. Keep what is known rather than forget it.
        val files = Folders.photosIn(dir) ?: if (dir.exists()) return else emptyList()
        db.inTransaction {
            val keep = files.mapTo(HashSet()) { db.savePhotoFile(it.path, folderId, it.length(), it.lastModified()) }
            db.forgetPhotos(db.photosIn(folderId).map { it.id }.filter { it !in keep })
        }
    }
}
