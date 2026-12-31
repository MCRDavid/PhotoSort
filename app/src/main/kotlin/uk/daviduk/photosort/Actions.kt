package uk.daviduk.photosort

import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.daviduk.photosort.core.PhotoClusterer
import uk.daviduk.photosort.data.Folder
import uk.daviduk.photosort.data.MoveRecord
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Review
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.move.Move
import uk.daviduk.photosort.move.MoveResult
import uk.daviduk.photosort.scan.Folders
import uk.daviduk.photosort.ui.count

/** Something to tell the user on whichever screen they are. [undo] is the batch that can be put back. */
class Notice(val text: String, val undo: Long? = null)

/** Everything the user can decide. Only the functions under "Moves" touch a file. */
class Actions(private val app: PhotoSortApp) {
    private val db get() = app.db
    private var refresh: Job? = null

    /** Works out suggestions again shortly after the last change, using the new answers. */
    @Synchronized fun refreshSoon() {
        app.changed()
        refresh?.cancel()
        refresh = app.scope.launch {
            val job = coroutineContext.job
            delay(3000)
            // Stops part way when the user changes something else, and then starts again.
            withContext(app.work) { app.sorter.refresh { _, _, _ -> job.ensureActive() } }
            app.changed()
        }
    }

    /** Saves the user's choice in order, off the screen's own thread, so the app never waits for it. */
    private fun edit(refresh: Boolean = true, block: () -> Unit) {
        app.scope.launch(app.edits) { block(); if (refresh) refreshSoon() else app.changed() }
    }

    fun approve(photos: List<Photo>) = edit(false) { db.setReview(photos.filter { it.target != null }.map { it.id }, Review.APPROVED) }
    fun skip(photos: List<Photo>) = edit(false) { db.setReview(photos.map { it.id }, Review.SKIPPED) }
    fun reopen(photos: List<Photo>) = edit { db.setReview(photos.map { it.id }, Review.OPEN) }

    /** The user picked a folder. This approves the photo and teaches the matcher. */
    fun change(photos: List<Photo>, target: Folder) = edit {
        db.inTransaction {
            if (target.role == Role.PRIVATE) {
                db.setPrivacy(photos.filter { it.queue != Queue.PRIVATE }.map { it.id }, true)
            }
            for (p in photos) {
                val vector = db.vector(p.id)
                val before = p.suggested
                if (before != null && before != target.id && vector != null) db.addRejection(before, p.id, vector)
                db.removeRejection(target.id, p.id)
                if (p.queue != Queue.PRIVATE && target.role != Role.PRIVATE) {
                    db.saveSuggestion(p.id, Queue.SUGGESTED, p.suggested, p.confidence, p.reason)
                }
            }
            val ids = photos.map { it.id }
            db.setGroup(ids, null)
            db.setChosen(ids, target.id)
            db.setReview(ids, Review.APPROVED)
        }
    }

    fun setPrivate(photos: List<Photo>, isPrivate: Boolean) = edit {
        db.setPrivacy(photos.map { it.id }, isPrivate)
        db.dropPrivateFaces(app.settings.explicitLimit)
    }

    /** Records a new folder. It is made on the phone only when photos are moved into it. */
    fun newFolder(parent: String, name: String, isPrivate: Boolean): Folder {
        val path = File(parent, name.trim()).path
        val id = db.folderId(path, if (isPrivate) Role.PRIVATE else Role.LEARN)
        if (isPrivate) db.setRole(id, Role.PRIVATE)
        app.settings.newFolderParent = parent
        return db.folder(id)!!
    }

    fun setRole(path: String, role: Role) = edit { db.setRole(db.folderId(path), role) }

    // Groups

    fun renameGroup(id: Long, name: String) = edit(false) { db.renameGroup(id, name.trim()) }
    /** Joins [ids] into the first one, which takes [name]. */
    fun mergeGroups(ids: List<Long>, name: String) = edit(false) {
        db.inTransaction {
            ids.drop(1).forEach { db.mergeGroups(it, ids.first()) }
            db.renameGroup(ids.first(), name.trim())
        }
    }
    fun rejectGroup(id: Long) = edit(false) { db.rejectGroup(id) }

    /** A group the user made. Later scans keep it as it is. */
    fun makeGroup(name: String, photos: List<Photo>, isPrivate: Boolean) = edit {
        db.inTransaction { db.putInGroup(photos.map { it.id }, db.addGroup(name.trim(), isPrivate, edited = true, emptyList())) }
    }

    fun addToGroup(groupId: Long, photos: List<Photo>) = edit { db.putInGroup(photos.map { it.id }, groupId) }
    fun takeOutOfGroup(photos: List<Photo>) = edit { db.takeOutOfGroup(photos.map { it.id }) }

    /** Splits a group where its photos differ most. Returns how many parts it made. */
    fun autoSplit(groupId: Long): Int {
        val group = db.groups().first { it.id == groupId }
        val photos = db.photosInGroup(groupId).filter { db.vector(it.id) != null }
        if (photos.size < 2) return 1
        val parts = PhotoClusterer.split(photos.map { db.vector(it.id)!! })
        if (parts.size < 2) return 1
        db.inTransaction {
            db.markGroupEdited(groupId)
            parts.drop(1).forEachIndexed { i, part ->
                db.addGroup("${group.name} (${i + 2})", group.isPrivate, edited = true, part.map { photos[it].id })
            }
        }
        app.changed()
        return parts.size
    }

    // People

    fun namePerson(id: Long, name: String) = edit { db.namePerson(id, name.trim().ifEmpty { null }) }

    /** Joins people into one: a named one if there is one, otherwise the one in most photos. */
    fun mergePeople(ids: Collection<Long>) = edit {
        val people = db.people().filter { it.id in ids }.sortedWith(compareBy({ it.name == null }, { -it.faces }))
        val keep = people.firstOrNull() ?: return@edit
        db.inTransaction { people.drop(1).forEach { db.mergePeople(it.id, keep.id) } }
    }

    fun notThisPerson(faceIds: Collection<Long>) = edit {
        db.inTransaction {
            for (face in faceIds.mapNotNull(db::face)) {
                db.addFaceRule(face, face.personId ?: continue, include = false)
                db.setFacePerson(face.id, null)
            }
        }
    }

    // Moves. Each is called only after the user confirmed it on screen.

    suspend fun moveApproved(photos: List<Photo>): MoveResult = moving {
        val folders = db.folders().associateBy { it.id }
        // Read again: only photos that are still approved are moved, to where they now point.
        app.mover.move(
            photos.mapNotNull { db.photo(it.id) }.filter { it.review == Review.APPROVED && it.target != null }
                .map { Move(it.id, File(it.path), File(folders.getValue(it.target!!).path)) },
        )
    }

    suspend fun moveFolder(from: String, to: Folder): MoveResult = moving {
        val fromId = db.folderId(from)
        app.mover.move(
            Folders.photosIn(File(from)).orEmpty().map {
                Move(db.savePhotoFile(it.path, fromId, it.length(), it.lastModified()), it, File(to.path))
            },
        )
    }

    suspend fun undo(records: List<MoveRecord>): MoveResult = moving { app.mover.undo(records) }

    /** Moves photos to the bin. Carries on if the user leaves the screen, and then offers Undo. */
    fun delete(photos: List<Photo>) {
        app.scope.launch {
            val r = moving { app.mover.toBin(photos.mapNotNull { db.photo(it.id) }) }
            app.notices.emit(Notice(
                (if (r.moved > 0) "${count(r.moved, "photo")} moved to the bin." else "Nothing was deleted.") + (r.problems.firstOrNull()?.let { " $it" } ?: ""),
                r.batch.takeIf { r.moved > 0 },
            ))
        }
    }

    fun undoDelete(batch: Long) {
        app.scope.launch {
            val r = moving { app.mover.undo(db.moves(batch)) }
            app.notices.emit(Notice("Put back ${count(r.moved, "photo")}." + (r.problems.firstOrNull()?.let { " $it" } ?: "")))
        }
    }

    fun emptyBin(records: List<MoveRecord>) {
        app.scope.launch {
            withContext(app.edits) {}
            val n = withContext(app.work) { app.mover.emptyBin(records) }
            app.changed()
            app.notices.emit(Notice("${count(n, "photo")} deleted for good." + if (n < records.size) " ${records.size - n} could not be deleted." else ""))
        }
    }

    private suspend fun moving(block: () -> MoveResult): MoveResult {
        // Anything the user just chose is saved first.
        withContext(app.edits) {}
        val result = withContext(app.work) { block() }
        refreshSoon()
        return result
    }
}
