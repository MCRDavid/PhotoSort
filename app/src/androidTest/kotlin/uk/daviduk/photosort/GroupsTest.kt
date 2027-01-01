package uk.daviduk.photosort

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.core.Places
import uk.daviduk.photosort.core.Subjects
import uk.daviduk.photosort.core.Vectors
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Face
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Review
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.data.Settings
import uk.daviduk.photosort.scan.Sorter

/** Groups and people the user made or merged must survive later scans. Needs no models. */
@RunWith(AndroidJUnit4::class)
class GroupsTest {
    private lateinit var db: Db
    private lateinit var sorter: Sorter
    private val random = Random(3)
    private var folder = 0L

    private fun noise(size: Int) = FloatArray(size) { random.nextGaussian().toFloat() }
    private fun near(v: FloatArray, by: Float = 0.3f) = Vectors.normalise(FloatArray(v.size) { v[it] + by * random.nextGaussian().toFloat() })

    @Before fun setUp() {
        TestFiles.reset()
        db = Db(TestFiles.app, "photosort-test.db")
        folder = db.folderId("/x/Inbox", Role.SORT)
        sorter = Sorter(db, Settings(db), { Places.load(TestFiles.app.assets.open("places.bin")) }, { Subjects.load(TestFiles.app.assets.open("subjects.bin")) })
    }

    @After fun tearDown() { if (::db.isInitialized) db.close(); TestFiles.reset() }

    private fun photo(name: String, v: FloatArray): Long {
        val id = db.savePhotoFile("/x/Inbox/$name", folder, 1, 1)
        db.saveAnalysis(id, 0f, v, null, null, null)
        return id
    }

    private fun groupOf(id: Long) = db.photo(id)!!.groupId

    @Test fun ownAndMergedGroupsSurviveAScan() {
        val a = noise(768); val b = noise(768); val c = noise(768)
        val one = (0..3).map { photo("a$it.jpg", near(a)) }
        val two = (0..3).map { photo("b$it.jpg", near(b)) }
        val three = (0..3).map { photo("c$it.jpg", near(c)) }
        sorter.refresh()
        assertEquals(3, db.groups().size)
        assertEquals("automatic names must differ", 3, db.groups().map { it.name }.distinct().size)

        // Merge two groups that look nothing alike.
        db.mergeGroups(groupOf(two[0])!!, groupOf(one[0])!!)
        val merged = groupOf(one[0])!!
        // The user's own group: one photo from the merged group, one from another.
        val own = db.addGroup("Mine", false, edited = true, emptyList())
        db.putInGroup(listOf(two[3], three[3]), own)
        db.takeOutOfGroup(listOf(one[3]))
        repeat(2) { sorter.refresh(train = true) }

        assertTrue((one.take(3) + two.take(3)).all { groupOf(it) == merged })
        assertEquals(listOf(own, own), listOf(two[3], three[3]).map(::groupOf))
        assertEquals("Mine", db.groups().first { it.id == own }.name)
        assertNull(groupOf(one[3]))
        assertEquals(Queue.UNMATCHED, db.photo(one[3])!!.queue)
        assertEquals("the rest still groups by itself", 1, three.take(3).map(::groupOf).distinct().size)
        // Moving everything out of a group removes it.
        db.putInGroup(db.photosInGroup(merged).map { it.id }, own)
        assertTrue(db.groups().none { it.id == merged })
    }

    @Test fun mergedPeopleStayTogether() {
        val a = noise(128); val b = noise(128)
        val photos = (0..5).map { photo("p$it.jpg", Vectors.normalise(noise(768))) }
        photos.forEachIndexed { i, id ->
            db.saveFaces(id, listOf(Face(0, id, near(if (i < 3) a else b, 0.2f), 0.3f, 0.3f, 0.6f, 0.6f, 0.95f, null)))
        }
        sorter.regroupPeople()
        val people = db.people()
        assertEquals(listOf(3, 3), people.map { it.faces })
        assertEquals(listOf(people[1].id), sorter.peopleByLikeness(people[0].id).map { it.first })
        db.mergePeople(people[1].id, people[0].id)
        repeat(2) { sorter.regroupPeople() }
        assertEquals(listOf(6), db.people().map { it.faces })
        // Taking one face out afterwards must work, and last.
        val face = db.faces().first { it.photoId == photos[5] }
        db.addFaceRule(face, people[0].id, include = false)
        db.setFacePerson(face.id, null)
        sorter.regroupPeople()
        assertEquals(5, db.people().single { it.id == people[0].id }.faces)
        assertNull(db.face(face.id)!!.personId)
    }

    /** Runs [change] on another thread, as the app does, and says how long it had to wait. */
    private fun meanwhile(change: () -> Unit): Long {
        val t = System.nanoTime()
        val thread = Thread(change).also { it.start() }
        thread.join(5000)
        assertTrue("the user's change had to wait", !thread.isAlive)
        return (System.nanoTime() - t) / 1_000_000
    }

    @Test fun changesMadeDuringTheWorkDoNotWaitAndAreKept() {
        val a = noise(768)
        val photos = (0..4).map { photo("a$it.jpg", near(a)) }
        var waits = 0L; var changed = false
        sorter.refresh { stage, _, _ ->
            if (stage == "Making groups" && !changed) {
                changed = true
                waits = meanwhile { db.setReview(listOf(photos[0]), Review.SKIPPED); db.takeOutOfGroup(listOf(photos[1])) }
            }
        }
        assertTrue("$waits ms", changed && waits < 2000)
        assertEquals(Review.SKIPPED, db.photo(photos[0])!!.review)
        assertEquals("the rest are grouped", 1, photos.drop(2).map(::groupOf).distinct().size)
        // Another go, as every change asks for, takes in what was missed.
        sorter.refresh()
        assertNull(groupOf(photos[0])); assertNull(groupOf(photos[1]))
        assertEquals(Queue.GROUPED, db.photo(photos[2])!!.queue)

        // Stopping part way changes nothing.
        val before = photos.map { db.photo(it) }
        try { sorter.refresh { stage, _, _ -> if (stage == "Making groups") throw InterruptedException() } } catch (_: InterruptedException) {}
        assertEquals(before, photos.map { db.photo(it) })
    }

    @Test fun onePersonInThousandsOfPhotos() {
        val a = noise(128); val v = Vectors.normalise(noise(768))
        val ids = db.inTransaction {
            (0 until 5000).map { n -> photo("p$n.jpg", v).also { db.saveFaces(it, listOf(Face(0, it, near(a, 0.4f), 0.3f, 0.3f, 0.6f, 0.6f, 0.95f, null))) } }
        }
        sorter.regroupPeople()
        assertEquals(listOf(5000), db.people().map { it.faces })
        // A face taken out while faces are being grouped stays out.
        val face = db.facesOf(db.people()[0].id).first()
        var changed = false
        sorter.regroupPeople { _, _, _ ->
            if (!changed) { changed = true; meanwhile { db.addFaceRule(face, face.personId!!, false); db.setFacePerson(face.id, null) } }
        }
        assertNull(db.face(face.id)!!.personId)
        assertEquals(ids.size - 1, db.people()[0].faces)
    }
}
