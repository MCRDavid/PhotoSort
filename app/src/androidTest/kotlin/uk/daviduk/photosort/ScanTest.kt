package uk.daviduk.photosort

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.core.FastExplicit
import uk.daviduk.photosort.core.Places
import uk.daviduk.photosort.core.Subjects
import uk.daviduk.photosort.core.Vectors
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.data.Settings
import uk.daviduk.photosort.engine.Engines
import uk.daviduk.photosort.engine.PhotoReader
import uk.daviduk.photosort.scan.Folders
import uk.daviduk.photosort.scan.ScanProgress
import uk.daviduk.photosort.scan.Scanner
import uk.daviduk.photosort.scan.Sorter

/** Runs the real models over sample photos. */
@RunWith(AndroidJUnit4::class)
class ScanTest {
    private lateinit var db: Db
    private lateinit var sorter: Sorter
    private lateinit var scanner: Scanner
    private val app get() = TestFiles.app
    private fun dir(name: String) = File(TestFiles.root, name)

    @Before fun setUp() {
        TestFiles.reset()
        TestFiles.installModels()
        db = Db(app, "photosort-test.db")
        val settings = Settings(db)
        sorter = Sorter(db, settings, { Places.load(app.assets.open("places.bin")) }, { Subjects.load(app.assets.open("subjects.bin")) })
        scanner = Scanner(db, settings, sorter)
    }

    @After fun tearDown() { if (::db.isInitialized) db.close(); TestFiles.reset() }

    private val reports = ArrayList<ScanProgress>()

    private fun scan(): ScanProgress {
        var last = ScanProgress("")
        scanner.scan({ Engines(app.models, db) }, { false }, details = { true }) { last = it; reports += it }
        return last
    }

    @Test fun modelsGiveSensibleAnswers() {
        val files = listOf("astro", "cat", "coffee").map { TestFiles.make(it, 0, File(dir("x"), "$it.jpg")) }
        Engines(app.models, db).use { e ->
            Log.i("PhotoSortTest", "similarity runs on ${e.similarityOn}")
            val photos = files.map { PhotoReader.decode(it, Engines.PHOTO_SIDE) }
            photos.forEach { assertTrue(e.explicitScore(it) < 0.3f) }
            assertEquals("the rearranged explicit check was not made", FastExplicit.NAME, app.models.explicitForGraphics().name)
            val v = photos.map(e::embed)
            assertTrue(Vectors.dot(v[0], v[1]) < 0.75f)
            assertEquals(1, e.faces(1, photos[0]).size)
            assertEquals(0, e.faces(3, photos[2]).size)
            val other = PhotoReader.decode(TestFiles.make("astro", 4, File(dir("x"), "astro4.jpg")), Engines.PHOTO_SIDE)
            assertTrue(Vectors.dot(e.embed(other), v[0]) > 0.85f)
            assertTrue("same face", Vectors.dot(e.faces(4, other).single().vector, e.faces(1, photos[0]).single().vector) > 0.6f)
        }
    }

    @Test fun stoppingEarlyStillGivesSuggestionsAndTheNextScanCarriesOn() {
        val inbox = dir("Inbox")
        repeat(5) { TestFiles.make("coffee", it, File(inbox, "coffee$it.jpg")) }
        val inboxId = db.folderId(inbox.path)
        db.setRole(inboxId, Role.SORT)
        var done = 0
        scanner.scan({ Engines(app.models, db) }, { done >= 3 }) { done = it.done }
        val seen = db.photosIn(inboxId).filter { it.explicit != null }
        assertEquals(3, seen.size)
        assertTrue("$seen", seen.all { it.queue == Queue.GROUPED })
        var total = 0
        scanner.scan({ Engines(app.models, db) }, { false }) { total = it.total }
        assertEquals("only the rest should be read", 2, total)
        assertTrue(db.photosIn(inboxId).all { it.explicit != null })
    }

    @Test fun scanSuggestsGroupsAndProtectsPrivatePhotos() {
        repeat(4) {
            TestFiles.make("cat", it, File(dir("Cats"), "cat$it.jpg"))
            TestFiles.make("astro", it, File(dir("Secret"), "s$it.jpg"))
        }
        val inbox = dir("Inbox")
        TestFiles.make("cat", 5, File(inbox, "newcat.jpg"), "2024:06:01 12:30:00", 53.4808, -2.2426)
        TestFiles.make("astro", 5, File(inbox, "newsecret.jpg"))
        repeat(3) { TestFiles.make("coffee", it, File(inbox, "coffee$it.jpg"), "2025:03:0${it + 1} 09:00:00", 52.52, 13.405) }
        File(inbox, "broken.jpg").writeText("not a photo")
        File(inbox, "video.mp4").writeText("not a photo")
        val before = TestFiles.root.walk().filter { it.isFile }.associate { it.path to TestFiles.sha(it) }

        assertEquals(setOf("Cats", "Inbox", "Secret"), Folders.find(TestFiles.root).map { File(it.path).name }.toSet())
        val catsId = db.folderId(dir("Cats").path); val secretId = db.folderId(dir("Secret").path); val inboxId = db.folderId(inbox.path)
        db.setRole(catsId, Role.LEARN); db.setRole(secretId, Role.PRIVATE); db.setRole(inboxId, Role.SORT)
        val end = scan()
        Log.i("PhotoSortTest", "timing: ${db.setting("timing")}")
        assertTrue(end.timing.average > 0)
        // No stage may look stuck: each says how far it has got.
        for (stage in listOf("Checking photos to sort", "Testing suggestions on your folders", "Working out suggestions", "Making groups")) {
            val shown = reports.filter { it.stage == stage }
            assertTrue("$stage: ${shown.map { it.summary }}", shown.isNotEmpty() && shown.all { it.total > 0 && it.done <= it.total })
        }
        assertTrue("no time left was shown", reports.any { it.left != null && it.summary.endsWith(" left") })
        assertTrue("${db.setting("stages")}", db.setting("stages")!!.contains("Checking photos to sort"))
        // Every photo is counted, the first of each stage too.
        val stages = db.setting("stages")!!
        assertTrue(stages, Regex("Learning from your folders: \\d+ s, 8 done").containsMatchIn(stages))
        // The live details show 8 ordinary photos, and only words for the 5 private ones.
        val looks = reports.flatMap { it.looks }.distinct()
        assertEquals(looks.joinToString { it.line }, listOf(8, 5), listOf(looks.count { it.preview != null }, looks.count { it.isPrivate }))
        assertTrue(looks.none { it.isPrivate && (it.preview != null || "explicit" in it.line) })
        fun find(name: String) = db.photosIn(inboxId).first { it.name == name }

        // Location survives, which needs ACCESS_MEDIA_LOCATION.
        val cat = find("newcat.jpg")
        assertEquals(53.4808, cat.lat!!, 0.001); assertNotNull(cat.takenAt)
        assertEquals("Manchester, United Kingdom", sorter.placeName(cat))
        assertEquals("$cat", Queue.SUGGESTED, cat.queue); assertEquals(catsId, cat.suggested)
        assertTrue(cat.reason, cat.reason.contains("Cats") && cat.confidence >= 0.7f)

        // Matches a private folder: private queue, and no face was ever stored.
        val secret = find("newsecret.jpg")
        assertEquals(Queue.PRIVATE, secret.queue); assertEquals(secretId, secret.suggested)
        assertTrue(db.faces().none { it.photoId == secret.id || db.photo(it.photoId)!!.folderId == secretId })

        val coffee = (0..2).map { find("coffee$it.jpg") }
        assertEquals(1, coffee.map { it.groupId }.distinct().size)
        val group = db.groups().single { it.id == coffee[0].groupId }
        assertEquals("Coffee, Berlin, March 2025", group.name)
        val ideas = sorter.nameIdeas(coffee)
        assertTrue("$ideas", ideas.containsAll(listOf("Coffee, Berlin, March 2025", "Coffee", "Berlin", "March 2025")))
        assertTrue("${sorter.nameIdeas(listOf(cat))}", "Cats" in sorter.nameIdeas(listOf(cat)))
        assertTrue("private photos are never named", sorter.nameIdeas(listOf(secret)).isEmpty())
        assertEquals("Could not be read", find("broken.jpg").problem)

        // Nothing changed, so a second scan has nothing to do.
        assertEquals(0, scan().total)
        assertTrue(find("newcat.jpg").facesDone)

        // Scores from the version whose graphics chip was found to be wrong are worked out again, once.
        val good = find("newcat.jpg").explicit!!
        db.setExplicit(cat.id, 0.02f); db.setSetting("gpu3_explicit_why", "it gave different answers")
        assertEquals(0, scan().total)
        assertEquals(good, find("newcat.jpg").explicit!!, 0.001f)
        db.setExplicit(cat.id, 0.02f); scan()
        assertEquals(0.02f, find("newcat.jpg").explicit!!, 0.001f)
        db.setSetting(Engines.RECHECK, "needed"); scan()
        assertEquals(good, find("newcat.jpg").explicit!!, 0.001f)
        assertEquals("done", db.setting(Engines.RECHECK))

        // An explicit score at the limit goes to the private queue and loses any faces.
        db.run("UPDATE photo SET explicit=0.5 WHERE id=?", cat.id)
        sorter.refresh()
        val flagged = find("newcat.jpg")
        assertEquals(Queue.PRIVATE, flagged.queue)
        db.dropPrivateFaces(0.5f)
        assertFalse(find("newcat.jpg").facesDone)
        assertNull("only private folders may be suggested", flagged.suggested?.takeIf { it != secretId })
        // The user's answer wins over the check.
        db.setPrivacy(listOf(cat.id), false); sorter.refresh()
        assertEquals(Queue.SUGGESTED, find("newcat.jpg").queue)

        // Being flagged removed its face data, so the next scan looks at that photo again, once.
        assertEquals(1, scan().total)
        assertTrue(find("newcat.jpg").facesDone)
        assertEquals(0, scan().total)
        // Scanning changed no file.
        assertEquals(before, TestFiles.root.walk().filter { it.isFile }.associate { it.path to TestFiles.sha(it) })
    }
}
