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
    /** The part of [photos] and [wall] from while the app was open on screen. */
    val openPhotos: Int = 0,
    val openWall: Long = 0,
) {
    val average get() = if (photos == 0) 0 else wall / photos
    fun describe(explicitOn: String, similarityOn: String): String = if (photos == 0) "No photos timed yet" else buildString {
        append("$photos photos, average $average ms each: ")
        append("reading ${read / photos}, explicit check ${explicit / photos} ($explicitOn), similarity ${similarity / photos} ($similarityOn)")
        if (facePhotos > 0) append(", faces ${faces / facePhotos}")
        val away = photos - openPhotos
        if (openPhotos > 0 && away > 0) append("\nWith PhotoSort open: ${openWall / openPhotos} ms ($openPhotos photos). In the background: ${(wall - openWall) / away} ms ($away photos)")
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
        onScreen: () -> Boolean = { true },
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
        if (total > 0 || doubtful()) {
            report(ScanProgress("Loading the models", 0, total))
            val reader = Executors.newSingleThreadExecutor()
            try { openEngines().use { engines ->
                checkAgain(engines, cancelled, waitIfHot, report)
                fun work(list: List<Pair<Photo, Role>>, stage: String, privateLook: ((Photo) -> Boolean)?) {
                    val waiting = ArrayDeque<Future<Opened>>()
                    var next = 0
                    try {
                        for ((photo, role) in list) {
                            // The next photos are opened while the models work on this one.
                            while (next < list.size && waiting.size < AHEAD) {
                                val coming = list[next++].first
                                waiting += reader.submit(Callable {
                                    val t = SystemClock.elapsedRealtime()
                                    val bitmap = PhotoReader.decode(File(coming.path), Engines.PHOTO_SIDE)
                                    Opened(bitmap, SystemClock.elapsedRealtime() - t, if (coming.explicit == null) engines.early(bitmap) else null)
                                })
                            }
                            if (cancelled()) return
                            waitIfHot()
                            val t0 = SystemClock.elapsedRealtime()
                            val opened = waiting.removeFirst()
                            try {
                                val now = opened.get().use { analyse(engines, photo, role, limit, privateLook, timing, it) }
                                val took = SystemClock.elapsedRealtime() - t0
                                val open = onScreen() && now.photos > timing.photos
                                timing = now.copy(
                                    last = took, wall = timing.wall + took,
                                    openPhotos = timing.openPhotos + if (open) 1 else 0, openWall = timing.openWall + if (open) took else 0,
                                )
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
                        waiting.forEach { try { it.get().close() } catch (_: Throwable) {} }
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
        if (db.setting("gpu6_$key") == "no") "$title: not used (${db.setting("gpu6_${key}_why")})"
        else "$title: used (${db.setting("gpu6_${key}_way")})"
    }

    private fun analyse(
        engines: Engines, photo: Photo, role: Role, limit: Float,
        privateLook: ((Photo) -> Boolean)?, before: Timing, opened: Opened,
    ): Timing {
        val bitmap = opened.bitmap
        var read = opened.readMs
        var explicitMs = 0L
        var similarityMs = 0L
        if (photo.explicit == null) {
            val a = opened.early?.let { engines.look(bitmap, it.get()) } ?: engines.look(bitmap)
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

    /** A photo in memory. The graphics chip may still be reading it, so closing waits for that. */
    private class Opened(val bitmap: Bitmap, val readMs: Long, val early: Future<Engines.Early>?) : AutoCloseable {
        override fun close() {
            try { early?.get() } catch (_: Throwable) {}
            bitmap.recycle()
        }
    }

    /**
     * When a way of using the graphics chip is found to be wrong, scores it gave earlier are in
     * doubt, so every explicit score so far is worked out again, once. That also covers an early
     * version whose quick way was wrong. A score stays as it is until its new one is ready.
     */
    private fun checkAgain(engines: Engines, cancelled: () -> Boolean, waitIfHot: () -> Unit, report: (ScanProgress) -> Unit) {
        if (!doubtful()) return
        if (db.setting(Engines.RECHECK) == "needed") { db.setSetting("recheck_from", "0"); db.setSetting("recheck_to", "") }
        db.setSetting(Engines.RECHECK, "running")
        val from = db.setting("recheck_from")?.toLongOrNull() ?: 0
        val upTo = db.setting("recheck_to")?.toLongOrNull() ?: db.lastScored().also { db.setSetting("recheck_to", "$it") }
        val list = db.scored(from, upTo)
        for ((n, photo) in list.withIndex()) {
            if (cancelled()) return
            waitIfHot()
            report(ScanProgress("Checking earlier photos again", n, list.size))
            try {
                val bitmap = PhotoReader.decode(File(photo.path), Engines.PHOTO_SIDE)
                try { db.setExplicit(photo.id, engines.explicitScore(bitmap)) } finally { bitmap.recycle() }
            } catch (_: java.io.IOException) {
                // Unreadable now, so its earlier score stays.
            }
            db.setSetting("recheck_from", "${photo.id}")
            // Another way was found wrong while doing this. The next scan starts it over.
            if (db.setting(Engines.RECHECK) == "needed") break
        }
        if (db.setting(Engines.RECHECK) == "running") db.setSetting(Engines.RECHECK, "done")
        db.dropPrivateFaces(settings.explicitLimit)
    }

    private fun doubtful() = when (db.setting(Engines.RECHECK)) {
        "needed", "running" -> true
        "done" -> false
        else -> db.setting("gpu3_explicit_why") == "it gave different answers"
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
