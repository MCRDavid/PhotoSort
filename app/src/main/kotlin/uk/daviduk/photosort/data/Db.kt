package uk.daviduk.photosort.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import uk.daviduk.photosort.core.Vectors

/** What the user chose a folder for. */
enum class Role(val title: String) {
    NONE("Not used"),
    SORT("Sort from"),
    LEARN("Learn from"),
    PRIVATE("Private"),
}

/** Where a photo is in the review. */
enum class Review { OPEN, APPROVED, SKIPPED }

/** Which list a photo that needs sorting belongs to. */
enum class Queue { NONE, SUGGESTED, GROUPED, UNMATCHED, PRIVATE }

data class Folder(val id: Long, val path: String, val role: Role) {
    val name get() = path.substringAfterLast('/')
}

data class Photo(
    val id: Long,
    val path: String,
    val folderId: Long,
    val bytes: Long,
    val modified: Long,
    val explicit: Float?,
    val takenAt: Long?,
    val lat: Double?,
    val lon: Double?,
    val facesDone: Boolean,
    val problem: String?,
    val queue: Queue,
    val review: Review,
    /** The folder suggested by the app. */
    val suggested: Long?,
    val confidence: Float,
    val reason: String,
    /** The folder the user picked instead, if any. */
    val chosen: Long?,
    val groupId: Long?,
    /** The user's own answer: true private, false not private, null not asked. */
    val privacy: Boolean?,
) {
    val name get() = path.substringAfterLast('/')
    val target get() = chosen ?: suggested
}

data class Group(val id: Long, val name: String, val isPrivate: Boolean, val edited: Boolean)

data class Face(
    val id: Long, val photoId: Long, val vector: FloatArray,
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val confidence: Float, val personId: Long?,
)

data class Person(val id: Long, val name: String?, val faces: Int, val coverFace: Long?)

enum class MoveState { PENDING, DONE, FAILED, UNDONE }

data class MoveRecord(
    val id: Long, val batch: Long, val photoId: Long, val from: String, val to: String,
    val bytes: Long, val modified: Long, val state: MoveState, val at: Long, val note: String?,
)

/** Everything PhotoSort remembers. Kept in the app's own storage and never backed up. */
class Db(context: Context, name: String? = "photosort.db") : SQLiteOpenHelper(context, name, null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        listOf(
            "CREATE TABLE folder(id INTEGER PRIMARY KEY, path TEXT NOT NULL UNIQUE, role TEXT NOT NULL)",
            """CREATE TABLE photo(
                id INTEGER PRIMARY KEY, path TEXT NOT NULL UNIQUE,
                folder_id INTEGER NOT NULL REFERENCES folder(id),
                bytes INTEGER NOT NULL, modified INTEGER NOT NULL,
                explicit REAL, vector BLOB, taken_at INTEGER, lat REAL, lon REAL,
                faces_done INTEGER NOT NULL DEFAULT 0, problem TEXT,
                queue TEXT NOT NULL DEFAULT 'NONE', review TEXT NOT NULL DEFAULT 'OPEN',
                suggested INTEGER, confidence REAL NOT NULL DEFAULT 0, reason TEXT NOT NULL DEFAULT '',
                chosen INTEGER, group_id INTEGER, no_group INTEGER NOT NULL DEFAULT 0,
                privacy INTEGER)""",
            "CREATE INDEX photo_folder ON photo(folder_id)",
            "CREATE INDEX photo_queue ON photo(queue, review)",
            "CREATE INDEX photo_group ON photo(group_id)",
            """CREATE TABLE face(
                id INTEGER PRIMARY KEY, photo_id INTEGER NOT NULL REFERENCES photo(id) ON DELETE CASCADE,
                vector BLOB NOT NULL, l REAL NOT NULL, t REAL NOT NULL, r REAL NOT NULL, b REAL NOT NULL,
                confidence REAL NOT NULL, person_id INTEGER)""",
            "CREATE INDEX face_photo ON face(photo_id)",
            "CREATE INDEX face_person ON face(person_id)",
            "CREATE TABLE person(id INTEGER PRIMARY KEY, name TEXT)",
            """CREATE TABLE face_rule(
                photo_id INTEGER NOT NULL REFERENCES photo(id) ON DELETE CASCADE,
                l REAL NOT NULL, t REAL NOT NULL, r REAL NOT NULL, b REAL NOT NULL,
                person_id INTEGER NOT NULL, include INTEGER NOT NULL)""",
            "CREATE TABLE grp(id INTEGER PRIMARY KEY, name TEXT NOT NULL, private INTEGER NOT NULL, edited INTEGER NOT NULL)",
            // The photo's vector is copied so a lesson survives the photo being moved or removed.
            "CREATE TABLE rejection(id INTEGER PRIMARY KEY, folder_id INTEGER NOT NULL, photo_id INTEGER NOT NULL, vector BLOB NOT NULL, UNIQUE(folder_id, photo_id))",
            """CREATE TABLE move(
                id INTEGER PRIMARY KEY, batch INTEGER NOT NULL, photo_id INTEGER NOT NULL,
                src TEXT NOT NULL, dst TEXT NOT NULL, bytes INTEGER NOT NULL, modified INTEGER NOT NULL,
                state TEXT NOT NULL, at INTEGER NOT NULL, note TEXT)""",
            "CREATE INDEX move_batch ON move(batch)",
            "CREATE TABLE setting(name TEXT PRIMARY KEY, value TEXT NOT NULL)",
        ).forEach(db::execSQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun <T> inTransaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    private fun <T> query(sql: String, vararg args: Any?, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            ArrayList<T>(c.count).apply { while (c.moveToNext()) add(row(c)) }
        }

    fun run(sql: String, vararg args: Any?) = writableDatabase.execSQL(sql, args)

    private fun Cursor.longOrNull(i: Int) = if (isNull(i)) null else getLong(i)
    private fun Cursor.doubleOrNull(i: Int) = if (isNull(i)) null else getDouble(i)

    // Settings

    fun setting(name: String): String? = query("SELECT value FROM setting WHERE name=?", name) { it.getString(0) }.firstOrNull()
    fun setSetting(name: String, value: String) = run("INSERT OR REPLACE INTO setting VALUES(?,?)", name, value)

    // Folders

    fun folders(): List<Folder> = query("SELECT id,path,role FROM folder ORDER BY path") {
        Folder(it.getLong(0), it.getString(1), Role.valueOf(it.getString(2)))
    }

    fun folder(id: Long): Folder? = query("SELECT id,path,role FROM folder WHERE id=?", id) {
        Folder(it.getLong(0), it.getString(1), Role.valueOf(it.getString(2)))
    }.firstOrNull()

    fun folderId(path: String, role: Role = Role.NONE): Long {
        run("INSERT OR IGNORE INTO folder(path,role) VALUES(?,?)", path, role.name)
        return query("SELECT id FROM folder WHERE path=?", path) { it.getLong(0) }.first()
    }

    fun setRole(folderId: Long, role: Role) = run("UPDATE folder SET role=? WHERE id=?", role.name, folderId)

    // Photos

    private val photoColumns = "id,path,folder_id,bytes,modified,explicit,taken_at,lat,lon,faces_done,problem," +
        "queue,review,suggested,confidence,reason,chosen,group_id,privacy"

    private fun photo(c: Cursor) = Photo(
        c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4),
        if (c.isNull(5)) null else c.getFloat(5), c.longOrNull(6), c.doubleOrNull(7), c.doubleOrNull(8),
        c.getInt(9) == 1, c.getString(10), Queue.valueOf(c.getString(11)), Review.valueOf(c.getString(12)),
        c.longOrNull(13), c.getFloat(14), c.getString(15), c.longOrNull(16), c.longOrNull(17),
        if (c.isNull(18)) null else c.getInt(18) == 1,
    )

    fun photosIn(folderId: Long) = query("SELECT $photoColumns FROM photo WHERE folder_id=? ORDER BY path", folderId, row = ::photo)
    fun photosInQueue(vararg queues: Queue) =
        query("SELECT $photoColumns FROM photo WHERE queue IN (${queues.joinToString { "'$it'" }}) ORDER BY confidence DESC, taken_at", row = ::photo)
    fun photosInGroup(groupId: Long) = query("SELECT $photoColumns FROM photo WHERE group_id=? ORDER BY taken_at, path", groupId, row = ::photo)
    fun lastScored() = query("SELECT COALESCE(MAX(id),0) FROM photo WHERE explicit IS NOT NULL") { it.getLong(0) }.first()
    fun scored(after: Long, upTo: Long) =
        query("SELECT $photoColumns FROM photo WHERE explicit IS NOT NULL AND id>? AND id<=? ORDER BY id", after, upTo, row = ::photo)
    fun setExplicit(id: Long, score: Float) = run("UPDATE photo SET explicit=? WHERE id=?", score, id)

    /** Up to [n] scanned photos spread evenly over the explicit scores, so near misses are included. */
    fun photosAcrossScores(n: Int): List<Photo> {
        val ids = query("SELECT id FROM photo WHERE explicit IS NOT NULL AND problem IS NULL ORDER BY explicit") { it.getLong(0) }
        val few = if (ids.size <= n) ids else (0 until n).map { ids[(it.toLong() * (ids.size - 1) / (n - 1)).toInt()] }
        return few.mapNotNull(::photo)
    }
    fun photo(id: Long) = query("SELECT $photoColumns FROM photo WHERE id=?", id, row = ::photo).firstOrNull()

    fun vectors(folderId: Long): List<Pair<Long, FloatArray>> =
        query("SELECT id,vector FROM photo WHERE folder_id=? AND vector IS NOT NULL", folderId) {
            it.getLong(0) to Vectors.fromBytes(it.getBlob(1))
        }

    fun vector(photoId: Long): FloatArray? =
        query("SELECT vector FROM photo WHERE id=? AND vector IS NOT NULL", photoId) { Vectors.fromBytes(it.getBlob(0)) }.firstOrNull()

    /** Adds a photo, or clears what was known about it when the file changed. Returns its id. */
    fun savePhotoFile(path: String, folderId: Long, bytes: Long, modified: Long): Long {
        val old = query("SELECT id,bytes,modified,folder_id FROM photo WHERE path=?", path) {
            longArrayOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3))
        }.firstOrNull()
        if (old == null) {
            return writableDatabase.insertOrThrow("photo", null, ContentValues().apply {
                put("path", path); put("folder_id", folderId); put("bytes", bytes); put("modified", modified)
            })
        }
        val id = old[0]
        if (old[1] != bytes || old[2] != modified) {
            run("DELETE FROM face WHERE photo_id=?", id)
            run(
                "UPDATE photo SET bytes=?,modified=?,explicit=NULL,vector=NULL,taken_at=NULL,lat=NULL,lon=NULL,faces_done=0," +
                    "problem=NULL,queue='NONE',review='OPEN',suggested=NULL,confidence=0,reason='',chosen=NULL,group_id=NULL WHERE id=?",
                bytes, modified, id,
            )
        }
        if (old[3] != folderId) run("UPDATE photo SET folder_id=? WHERE id=?", folderId, id)
        return id
    }

    /** Forgets photos that are no longer on the phone. Only touches this database. */
    fun forgetPhotos(ids: Collection<Long>) = inTransaction { ids.forEach { run("DELETE FROM photo WHERE id=?", it) } }

    fun saveAnalysis(id: Long, explicit: Float, vector: FloatArray, takenAt: Long?, lat: Double?, lon: Double?) =
        run("UPDATE photo SET explicit=?,vector=?,taken_at=?,lat=?,lon=?,problem=NULL WHERE id=?", explicit, Vectors.toBytes(vector), takenAt, lat, lon, id)

    fun saveProblem(id: Long, problem: String) = run("UPDATE photo SET problem=? WHERE id=?", problem, id)

    fun saveFaces(photoId: Long, faces: List<Face>) = inTransaction {
        run("DELETE FROM face WHERE photo_id=?", photoId)
        for (f in faces) run(
            "INSERT INTO face(photo_id,vector,l,t,r,b,confidence) VALUES(?,?,?,?,?,?,?)",
            photoId, Vectors.toBytes(f.vector), f.left, f.top, f.right, f.bottom, f.confidence,
        )
        run("UPDATE photo SET faces_done=1 WHERE id=?", photoId)
    }

    fun faceCount(photoId: Long) = query("SELECT COUNT(*) FROM face WHERE photo_id=?", photoId) { it.getInt(0) }.first()

    /** Removes face data from photos that must not have any. */
    fun dropPrivateFaces(limit: Float) {
        val where = "SELECT p.id FROM photo p JOIN folder f ON f.id=p.folder_id WHERE f.role='PRIVATE' OR p.queue='PRIVATE' OR p.privacy=1 OR (p.explicit>=? AND p.privacy IS NOT 0)"
        run("DELETE FROM face WHERE photo_id IN ($where)", limit)
        run("UPDATE photo SET faces_done=0 WHERE id IN ($where)", limit)
    }

    fun saveSuggestion(id: Long, queue: Queue, suggested: Long?, confidence: Float, reason: String) =
        run("UPDATE photo SET queue=?,suggested=?,confidence=?,reason=? WHERE id=?", queue.name, suggested, confidence, reason, id)

    fun setReview(ids: Collection<Long>, review: Review) = inTransaction {
        ids.forEach { run("UPDATE photo SET review=? WHERE id=?", review.name, it) }
    }

    fun setChosen(ids: Collection<Long>, folderId: Long?) = inTransaction {
        ids.forEach { run("UPDATE photo SET chosen=? WHERE id=?", folderId, it) }
    }

    fun setPrivacy(ids: Collection<Long>, isPrivate: Boolean) = inTransaction {
        ids.forEach {
            run("UPDATE photo SET privacy=?,suggested=NULL,chosen=NULL,group_id=NULL,queue=?,review='OPEN' WHERE id=?", if (isPrivate) 1 else 0, (if (isPrivate) Queue.PRIVATE else Queue.UNMATCHED).name, it)
        }
    }

    fun setGroup(ids: Collection<Long>, groupId: Long?) = inTransaction { ids.forEach { run("UPDATE photo SET group_id=? WHERE id=?", groupId, it) } }

    fun approved(): List<Photo> =
        query("SELECT $photoColumns FROM photo WHERE review='APPROVED' AND COALESCE(chosen,suggested) IS NOT NULL ORDER BY path", row = ::photo)

    /** After a move: the photo now belongs to its new folder and leaves the review. */
    fun photoMoved(id: Long, path: String, folderId: Long) = inTransaction {
        // A stale row for the same path would block the update.
        run("DELETE FROM photo WHERE path=? AND id<>?", path, id)
        run("UPDATE photo SET path=?,folder_id=?,queue='NONE',review='OPEN',suggested=NULL,chosen=NULL,group_id=NULL,confidence=0,reason='' WHERE id=?", path, folderId, id)
    }

    fun count(where: String): Int = query("SELECT COUNT(*) FROM photo WHERE $where") { it.getInt(0) }.first()

    // Groups

    fun groups(): List<Group> = query("SELECT id,name,private,edited FROM grp ORDER BY id") {
        Group(it.getLong(0), it.getString(1), it.getInt(2) == 1, it.getInt(3) == 1)
    }

    fun addGroup(name: String, isPrivate: Boolean, edited: Boolean, photoIds: List<Long>): Long {
        val id = writableDatabase.insertOrThrow("grp", null, ContentValues().apply {
            put("name", name); put("private", if (isPrivate) 1 else 0); put("edited", if (edited) 1 else 0)
        })
        photoIds.forEach { run("UPDATE photo SET group_id=? WHERE id=?", id, it) }
        return id
    }

    /** The user put these together, so any folder picked before no longer applies. */
    fun putInGroup(ids: Collection<Long>, groupId: Long) = inTransaction {
        ids.forEach {
            run("UPDATE photo SET group_id=?,chosen=NULL,review='OPEN',no_group=0,queue=CASE queue WHEN 'PRIVATE' THEN queue ELSE 'GROUPED' END WHERE id=?", groupId, it)
        }
        run("UPDATE grp SET edited=1 WHERE id=?", groupId)
        run("DELETE FROM grp WHERE id<>? AND id NOT IN (SELECT group_id FROM photo WHERE group_id IS NOT NULL)", groupId)
    }

    /** Takes photos out of their group and keeps them out of automatic ones. */
    fun takeOutOfGroup(ids: Collection<Long>) = inTransaction {
        ids.forEach {
            run("UPDATE photo SET group_id=NULL,no_group=1,queue=CASE queue WHEN 'GROUPED' THEN 'UNMATCHED' ELSE queue END WHERE id=?", it)
        }
    }

    fun renameGroup(id: Long, name: String) = run("UPDATE grp SET name=?,edited=1 WHERE id=?", name, id)
    fun mergeGroups(from: Long, into: Long) = inTransaction {
        run("UPDATE photo SET group_id=? WHERE group_id=?", into, from)
        run("UPDATE grp SET edited=1 WHERE id=?", into)
        run("DELETE FROM grp WHERE id=?", from)
    }

    /** The user says these do not belong together: they are not grouped again. */
    fun rejectGroup(id: Long) = inTransaction {
        run("UPDATE photo SET group_id=NULL,no_group=1,queue=CASE queue WHEN 'GROUPED' THEN 'UNMATCHED' ELSE queue END WHERE group_id=?", id)
        run("DELETE FROM grp WHERE id=?", id)
    }

    fun markGroupEdited(id: Long) = run("UPDATE grp SET edited=1 WHERE id=?", id)

    /** Clears groups the user has not touched, and empty ones, before grouping again. */
    fun clearAutomaticGroups() = inTransaction {
        run("UPDATE photo SET group_id=NULL WHERE group_id IN (SELECT id FROM grp WHERE edited=0)")
        run("DELETE FROM grp WHERE edited=0 OR id NOT IN (SELECT group_id FROM photo WHERE group_id IS NOT NULL)")
    }

    fun ungroupable(): Set<Long> = query("SELECT id FROM photo WHERE no_group=1") { it.getLong(0) }.toSet()

    // Corrections

    fun addRejection(folderId: Long, photoId: Long, vector: FloatArray) =
        run("INSERT OR REPLACE INTO rejection(folder_id,photo_id,vector) VALUES(?,?,?)", folderId, photoId, Vectors.toBytes(vector))
    fun removeRejection(folderId: Long, photoId: Long) = run("DELETE FROM rejection WHERE folder_id=? AND photo_id=?", folderId, photoId)
    fun rejections(): List<Triple<Long, Long, FloatArray>> = query("SELECT folder_id,photo_id,vector FROM rejection") {
        Triple(it.getLong(0), it.getLong(1), Vectors.fromBytes(it.getBlob(2)))
    }

    // People

    private fun face(c: Cursor) = Face(
        c.getLong(0), c.getLong(1), Vectors.fromBytes(c.getBlob(2)), c.getFloat(3), c.getFloat(4), c.getFloat(5), c.getFloat(6),
        c.getFloat(7), c.longOrNull(8),
    )
    fun faces(): List<Face> = query("SELECT id,photo_id,vector,l,t,r,b,confidence,person_id FROM face", row = ::face)
    fun forgetFaces(photoId: Long) {
        run("DELETE FROM face WHERE photo_id=?", photoId)
        run("UPDATE photo SET faces_done=0 WHERE id=?", photoId)
    }

    fun photosWith(personId: Long): Map<Long, Photo> =
        query("SELECT $photoColumns FROM photo WHERE id IN (SELECT photo_id FROM face WHERE person_id=?)", personId, row = ::photo).associateBy { it.id }

    /** Which person each face belongs to, by face id. */
    fun facePeople(): Map<Long, Long?> = query("SELECT id,person_id FROM face") { it.getLong(0) to it.longOrNull(1) }.toMap()
    fun facesOf(personId: Long): List<Face> =
        query("SELECT id,photo_id,vector,l,t,r,b,confidence,person_id FROM face WHERE person_id=? ORDER BY confidence*(r-l)*(b-t) DESC", personId, row = ::face)
    fun face(id: Long): Face? = query("SELECT id,photo_id,vector,l,t,r,b,confidence,person_id FROM face WHERE id=?", id, row = ::face).firstOrNull()

    fun people(): List<Person> = query(
        """SELECT p.id,p.name,COUNT(f.id),
            (SELECT id FROM face WHERE person_id=p.id ORDER BY confidence*(r-l)*(b-t) DESC LIMIT 1)
           FROM person p LEFT JOIN face f ON f.person_id=p.id GROUP BY p.id ORDER BY p.name IS NULL, COUNT(f.id) DESC""",
    ) { Person(it.getLong(0), it.getString(1), it.getInt(2), it.longOrNull(3)) }

    /** Named people in each photo. */
    fun namedPeople(): Map<Long, Set<Long>> =
        query("SELECT f.photo_id,f.person_id FROM face f JOIN person p ON p.id=f.person_id WHERE p.name IS NOT NULL") { it.getLong(0) to it.getLong(1) }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    fun addPerson(): Long = writableDatabase.insertOrThrow("person", null, ContentValues().apply { putNull("name") })
    fun namePerson(id: Long, name: String?) = run("UPDATE person SET name=? WHERE id=?", name, id)
    fun setFacePerson(faceId: Long, personId: Long?) = run("UPDATE face SET person_id=? WHERE id=?", personId, faceId)
    fun removeEmptyPeople() = run("DELETE FROM person WHERE name IS NULL AND id NOT IN (SELECT person_id FROM face WHERE person_id IS NOT NULL)")

    /** The latest decision about a face replaces any earlier one for the same person. */
    fun addFaceRule(face: Face, personId: Long, include: Boolean) = inTransaction {
        run(
            "DELETE FROM face_rule WHERE photo_id=? AND person_id=? AND abs(l-?)<0.01 AND abs(t-?)<0.01 AND abs(r-?)<0.01 AND abs(b-?)<0.01",
            face.photoId, personId, face.left, face.top, face.right, face.bottom,
        )
        run("INSERT INTO face_rule VALUES(?,?,?,?,?,?,?)", face.photoId, face.left, face.top, face.right, face.bottom, personId, if (include) 1 else 0)
    }

    class FaceRule(val photoId: Long, val l: Float, val t: Float, val r: Float, val b: Float, val personId: Long, val include: Boolean)
    fun faceRules(): List<FaceRule> = query("SELECT photo_id,l,t,r,b,person_id,include FROM face_rule") {
        FaceRule(it.getLong(0), it.getFloat(1), it.getFloat(2), it.getFloat(3), it.getFloat(4), it.getLong(5), it.getInt(6) == 1)
    }

    fun mergePeople(from: Long, into: Long) = inTransaction {
        // Pin the faces, so grouping again cannot pull the two apart.
        facesOf(from).forEach { addFaceRule(it, into, true) }
        facesOf(into).firstOrNull()?.let { addFaceRule(it, into, true) }
        run("UPDATE face SET person_id=? WHERE person_id=?", into, from)
        run("UPDATE face_rule SET person_id=? WHERE person_id=?", into, from)
        run("DELETE FROM person WHERE id=?", from)
    }

    // Moves

    private fun move(c: Cursor) = MoveRecord(
        c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3), c.getString(4), c.getLong(5), c.getLong(6),
        MoveState.valueOf(c.getString(7)), c.getLong(8), c.getString(9),
    )
    private val moveColumns = "id,batch,photo_id,src,dst,bytes,modified,state,at,note"
    fun moves(batch: Long? = null): List<MoveRecord> =
        if (batch == null) query("SELECT $moveColumns FROM move ORDER BY id DESC", row = ::move)
        else query("SELECT $moveColumns FROM move WHERE batch=? ORDER BY id DESC", batch, row = ::move)
    fun move(id: Long) = query("SELECT $moveColumns FROM move WHERE id=?", id, row = ::move).firstOrNull()
    fun pendingMoves() = query("SELECT $moveColumns FROM move WHERE state='PENDING'", row = ::move)
    fun nextBatch(): Long = query("SELECT COALESCE(MAX(batch),0)+1 FROM move") { it.getLong(0) }.first()

    fun startMove(batch: Long, photoId: Long, from: String, to: String, bytes: Long, modified: Long, at: Long): Long =
        writableDatabase.insertOrThrow("move", null, ContentValues().apply {
            put("batch", batch); put("photo_id", photoId); put("src", from); put("dst", to)
            put("bytes", bytes); put("modified", modified); put("state", MoveState.PENDING.name); put("at", at)
        })
    fun finishMove(id: Long, state: MoveState, note: String? = null) = run("UPDATE move SET state=?,note=? WHERE id=?", state.name, note, id)
}
