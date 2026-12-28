package uk.daviduk.photosort.scan

import android.os.SystemClock
import java.io.File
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
) {
    val total get() = read + explicit + similarity + faces
    val average get() = if (photos == 0) 0 else total / photos
    fun describe(similarityOn: String): String = if (photos == 0) "No photos timed yet" else buildString {
        append("$photos photos, average $average ms each: ")
        append("reading ${read / photos}, explicit check ${explicit / photos}, similarity ${similarity / photos} ($similarityOn)")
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
            openEngines().use { engines ->
                fun work(list: List<Pair<Photo, Role>>, stage: String, privateLook: ((Photo) -> Boolean)?) {
                    for ((photo, role) in list) {
                        if (cancelled()) return
                        waitIfHot()
                        timing = try {
                            analyse(engines, photo, role, limit, privateLook, timing)
                        } catch (e: Exception) {
                            db.saveProblem(photo.id, "Could not be read")
                            timing
                        } catch (e: OutOfMemoryError) {
                            db.saveProblem(photo.id, "Too large to read")
                            timing
                        }
                        done++
                        report(ScanProgress(stage, done, total, timing))
                    }
                }
                // Sorted folders first, so unsorted photos can be compared with private
                // folders before any face work.
                work(example, "Learning from your folders", null)
                val looksPrivate = if (cancelled()) null else sorter.privateLook()
                work(sort, "Checking photos to sort", looksPrivate)
                if (timing.photos > 0) db.setSetting("timing", timing.describe(engines.similarityOn))
            }
        }
        // After a stop too, so the photos done so far can be reviewed. The next scan carries on from there.
        report(ScanProgress("Grouping faces", done, total, timing))
        sorter.regroupPeople()
        report(ScanProgress("Working out suggestions", done, total, timing))
        sorter.refresh(train = true)
    }

    private fun isExplicit(p: Photo, limit: Float) = p.privacy ?: ((p.explicit ?: 1f) >= limit)

    private fun analyse(
        engines: Engines, photo: Photo, role: Role, limit: Float,
        privateLook: ((Photo) -> Boolean)?, before: Timing,
    ): Timing {
        val file = File(photo.path)
        val t0 = SystemClock.elapsedRealtime()
        val bitmap = PhotoReader.decode(file, Engines.PHOTO_SIDE)
        try {
            val t1 = SystemClock.elapsedRealtime()
            // The explicit check always comes first.
            val explicit = photo.explicit ?: engines.explicitScore(bitmap)
            val t2 = SystemClock.elapsedRealtime()
            var t3 = t2
            var readExtra = 0L
            if (photo.explicit == null) {
                val vector = engines.embed(bitmap)
                t3 = SystemClock.elapsedRealtime()
                val details = PhotoReader.details(file)
                db.saveAnalysis(photo.id, explicit, vector, details.takenAt, details.lat, details.lon)
                readExtra = SystemClock.elapsedRealtime() - t3
            }
            val current = db.photo(photo.id) ?: return before
            var faceTime = 0L
            var faced = 0
            // No face work on private folders, flagged photos, or photos that match a private folder.
            if (role != Role.PRIVATE && !isExplicit(current, limit) && (current.privacy == false || privateLook?.invoke(current) != true)) {
                val t4 = SystemClock.elapsedRealtime()
                db.saveFaces(photo.id, engines.faces(photo.id, bitmap))
                faceTime = SystemClock.elapsedRealtime() - t4
                faced = 1
            }
            val now = Timing(
                before.photos + 1, before.read + (t1 - t0) + readExtra, before.explicit + (t2 - t1),
                before.similarity + (t3 - t2), before.faces + faceTime, before.facePhotos + faced,
            )
            return now.copy(last = now.total - before.total)
        } finally {
            bitmap.recycle()
        }
    }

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
