package uk.daviduk.photosort

import android.system.Os
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.MoveState
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.move.Move
import uk.daviduk.photosort.move.Mover

/** Moves real files on real shared storage. No photo may ever be lost or changed. */
@RunWith(AndroidJUnit4::class)
class MoverTest {
    private lateinit var db: Db
    private lateinit var mover: Mover
    private val inbox = File(TestFiles.root, "Inbox")
    private val cats = File(TestFiles.root, "Albums/Cats")

    @Before fun setUp() {
        TestFiles.reset()
        db = Db(TestFiles.app, "photosort-test.db")
        mover = Mover(db)
    }

    @After fun tearDown() { db.close(); TestFiles.reset() }

    private fun photo(name: String, variant: Int = 0) =
        TestFiles.make("cat", variant, File(inbox, name), "2024:06:01 12:30:00", 53.48, -2.24).also { it.setLastModified(1_600_000_000_000) }

    private fun id(f: File) = db.savePhotoFile(f.path, db.folderId(f.parent!!), f.length(), f.lastModified())

    @Test fun moveAndUndoKeepEverything() {
        val f = photo("a.jpg")
        val sha = TestFiles.sha(f); val inode = Os.stat(f.path).st_ino; val photoId = id(f)
        val r = mover.move(listOf(Move(photoId, f, cats)))
        assertEquals(r.problems.toString(), 1, r.moved)
        val moved = File(cats, "a.jpg")
        assertFalse(f.exists())
        assertEquals(sha, TestFiles.sha(moved))
        assertEquals("not a rename", inode, Os.stat(moved.path).st_ino)
        assertEquals(1_600_000_000_000, moved.lastModified())
        val exif = ExifInterface(moved)
        assertEquals("2024:06:01 12:30:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals(53.48, exif.latLong!![0], 0.001)
        assertEquals(moved.path, db.photo(photoId)!!.path)
        assertEquals(Role.LEARN, db.folders().first { it.path == cats.path }.role)

        assertEquals(1, mover.undo(db.moves(r.batch)).moved)
        assertEquals(sha, TestFiles.sha(f))
        assertEquals(1_600_000_000_000, f.lastModified())
        assertFalse(moved.exists())
        assertEquals(MoveState.UNDONE, db.moves(r.batch).single().state)
        // A second undo does nothing.
        assertEquals(0, mover.undo(db.moves(r.batch)).moved)
    }

    @Test fun neverOverwrites() {
        val f = photo("a.jpg"); val there = TestFiles.make("coffee", 0, File(cats, "a.jpg"))
        val shaF = TestFiles.sha(f); val shaThere = TestFiles.sha(there)
        val r = mover.move(listOf(Move(id(f), f, cats)))
        assertEquals(shaThere, TestFiles.sha(there))
        assertEquals(shaF, TestFiles.sha(File(cats, "a (1).jpg")))
        // Something new has taken the old place: undo must not overwrite that either.
        val taken = TestFiles.make("coffee", 1, File(inbox, "a.jpg")); val shaTaken = TestFiles.sha(taken)
        assertEquals(1, mover.undo(db.moves(r.batch)).moved)
        assertEquals(shaTaken, TestFiles.sha(taken))
        assertEquals(shaF, TestFiles.sha(File(inbox, "a (1).jpg")))
    }

    @Test fun missingAndChangedFilesAreLeftAlone() {
        val gone = File(inbox, "gone.jpg"); val f = photo("b.jpg")
        val r = mover.move(listOf(Move(1, gone, cats), Move(id(f), f, cats)))
        assertEquals(1, r.moved); assertEquals(1, r.problems.size)
        val moved = File(cats, "b.jpg")
        moved.appendBytes(byteArrayOf(1))
        val undo = mover.undo(db.moves(r.batch))
        assertEquals(0, undo.moved); assertEquals(1, undo.problems.size)
        assertTrue(moved.exists())
    }

    @Test fun deletedPhotosWaitInTheBinUntilItIsEmptied() {
        val a = photo("a.jpg"); val b = photo("b.jpg", 1); val sha = TestFiles.sha(a)
        val ids = listOf(id(a), id(b)); val photos = ids.map { db.photo(it)!! }
        val bin = Mover.binFor(a.path)
        try {
            val first = mover.toBin(photos.take(1)); val second = mover.toBin(photos.drop(1))
            assertFalse(a.exists() || b.exists())
            assertTrue(File(bin, ".nomedia").exists())
            assertEquals("the bin must never be learnt from", Role.NONE, db.folders().first { it.path == bin.path }.role)
            assertTrue("nor offered as a folder", uk.daviduk.photosort.scan.Folders.find().none { it.path == bin.path })
            assertEquals(2, mover.inBin().size)
            assertEquals(1, mover.undo(db.moves(first.batch)).moved)
            assertEquals(sha, TestFiles.sha(a))

            // Only what is still in the bin goes, even when asked to delete the one put back.
            val other = File(bin, "not-ours.jpg").apply { writeText("x") }
            assertEquals(1, mover.emptyBin(db.moves()))
            assertTrue(a.exists() && other.exists())
            assertEquals(emptyList<Any>(), mover.inBin())
            assertEquals(Mover.EMPTIED, db.moves(second.batch).single().note)
            assertEquals("nothing left to put back", 0, mover.undo(db.moves(second.batch)).moved)
        } finally { bin.deleteRecursively() }
    }

    @Test fun recoversAfterACrash() {
        // The app stopped after the rename but before writing "done".
        val f = photo("c.jpg"); val photoId = id(f); val target = File(cats, "c.jpg")
        cats.mkdirs()
        db.startMove(1, photoId, f.path, target.path, f.length(), f.lastModified(), 0)
        assertTrue(f.renameTo(target))
        // The app stopped before the rename.
        val g = photo("d.jpg", 1)
        db.startMove(2, id(g), g.path, File(cats, "d.jpg").path, g.length(), g.lastModified(), 0)
        mover.recover()
        assertEquals(MoveState.DONE, db.moves(1).single().state)
        assertEquals(target.path, db.photo(photoId)!!.path)
        assertEquals(MoveState.FAILED, db.moves(2).single().state)
        assertTrue(g.exists())
        assertEquals(1, mover.undo(db.moves(1)).moved)
        assertTrue(f.exists())
    }

    @Test fun movesManyAndPutsThemAllBack() {
        val files = (0 until 25).map { photo("m$it.jpg", it % 5) }
        val before = files.associate { it.path to TestFiles.sha(it) }
        val r = mover.move(files.map { Move(id(it), it, cats) })
        assertEquals(25, r.moved); assertEquals(25, cats.list()!!.size); assertEquals(0, inbox.list()!!.size)
        assertEquals(25, mover.undo(db.moves(r.batch)).moved)
        assertEquals(before, files.associate { it.path to TestFiles.sha(it) })
    }
}
