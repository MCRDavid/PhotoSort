package uk.daviduk.photosort

import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

/** Everything the user can decide. Nothing here moves a file except the three move functions. */
class Actions(private val app: PhotoSortApp) {
    private val db get() = app.db
    private var refresh: Job? = null

    /** Works out suggestions again shortly after the last change, using the new answers. */
    fun refreshSoon() {
        app.changed()
        refresh?.cancel()
        refresh = app.scope.launch {
            delay(1200)
            withContext(app.work) { app.sorter.refresh() }
            app.changed()
        }
    }

    fun approve(photos: List<Photo>) {
        db.setReview(photos.filter { it.target != null }.map { it.id }, Review.APPROVED)
        app.changed()
    }

    fun skip(photos: List<Photo>) {
        db.setReview(photos.map { it.id }, Review.SKIPPED)
        app.changed()
    }

    fun reopen(photos: List<Photo>) {
        db.setReview(photos.map { it.id }, Review.OPEN)
        refreshSoon()
    }

    /** The user picked a folder. This approves the photo and teaches the matcher. */
    fun change(photos: List<Photo>, target: Folder) {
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
        refreshSoon()
    }

    fun setPrivate(photos: List<Photo>, isPrivate: Boolean) {
        db.setPrivacy(photos.map { it.id }, isPrivate)
        db.dropPrivateFaces(app.settings.explicitLimit)
        refreshSoon()
    }

    /** Records a new folder. It is made on the phone only when photos are moved into it. */
    fun newFolder(parent: String, name: String, isPrivate: Boolean): Folder {
        val path = File(parent, name.trim()).path
        val id = db.folderId(path, if (isPrivate) Role.PRIVATE else Role.LEARN)
        if (isPrivate) db.setRole(id, Role.PRIVATE)
        app.settings.newFolderParent = parent
        return db.folder(id)!!
    }

    fun setRole(path: String, role: Role) {
        db.setRole(db.folderId(path), role)
        refreshSoon()
    }

    // Groups

    fun renameGroup(id: Long, name: String) { db.renameGroup(id, name.trim()); app.changed() }
    /** Joins [ids] into the first one, which takes [name]. */
    fun mergeGroups(ids: List<Long>, name: String) {
        db.inTransaction {
            ids.drop(1).forEach { db.mergeGroups(it, ids.first()) }
            db.renameGroup(ids.first(), name.trim())
        }
        app.changed()
    }
    fun rejectGroup(id: Long) { db.rejectGroup(id); app.changed() }

    /** A group the user made. Later scans keep it as it is. */
    fun makeGroup(name: String, photos: List<Photo>, isPrivate: Boolean) {
        db.inTransaction { db.putInGroup(photos.map { it.id }, db.addGroup(name.trim(), isPrivate, edited = true, emptyList())) }
        refreshSoon()
    }

    fun addToGroup(groupId: Long, photos: List<Photo>) { db.putInGroup(photos.map { it.id }, groupId); refreshSoon() }
    fun takeOutOfGroup(photos: List<Photo>) { db.takeOutOfGroup(photos.map { it.id }); refreshSoon() }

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

    fun namePerson(id: Long, name: String) { db.namePerson(id, name.trim().ifEmpty { null }); refreshSoon() }

    /** Joins people into one: a named one if there is one, otherwise the one in most photos. */
    fun mergePeople(ids: Collection<Long>) {
        val people = db.people().filter { it.id in ids }.sortedWith(compareBy({ it.name == null }, { -it.faces }))
        val keep = people.firstOrNull() ?: return
        db.inTransaction { people.drop(1).forEach { db.mergePeople(it.id, keep.id) } }
        refreshSoon()
    }

    fun notThisPerson(faceId: Long) {
        val face = db.face(faceId) ?: return
        val person = face.personId ?: return
        db.addFaceRule(face, person, include = false)
        db.setFacePerson(faceId, null)
        refreshSoon()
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

    private suspend fun moving(block: () -> MoveResult): MoveResult {
        val result = withContext(app.work) { block() }
        refreshSoon()
        return result
    }
}
