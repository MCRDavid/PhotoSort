package uk.daviduk.photosort.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    private val random = Random(7)
    private fun noise(size: Int = 64) = FloatArray(size) { random.nextGaussian().toFloat() }
    /** A photo of subject [centre]: similar to others of it, but not the same. */
    private fun near(centre: FloatArray, spread: Float = 0.4f): FloatArray {
        val n = noise(centre.size)
        return Vectors.normalise(FloatArray(centre.size) { centre[it] + spread * n[it] })
    }

    // Downloads

    @Test fun verifiedCopyKeepsOnlyExactFiles() {
        val dir = java.nio.file.Files.createTempDirectory("vc").toFile()
        val data = ByteArray(100_000) { (it * 31).toByte() }
        val sha = VerifiedCopy.hex(MessageDigest.getInstance("SHA-256").digest(data))
        val good = File(dir, "good")
        VerifiedCopy.copy(ByteArrayInputStream(data), good, data.size.toLong(), sha)
        assertTrue(good.readBytes().contentEquals(data))
        val changed = data.copyOf().also { it[500] = (it[500] + 1).toByte() }
        for (bad in listOf(changed, data.copyOf(99_999), data + 1)) {
            val target = File(dir, "bad")
            assertThrows(IOException::class.java) {
                VerifiedCopy.copy(ByteArrayInputStream(bad), target, data.size.toLong(), sha)
            }
            assertFalse(target.exists())
            assertFalse(File(dir, "bad.part").exists())
        }
    }

    @Test fun onlyListedHttpsHostsAreAllowed() {
        ModelFiles.ALL.forEach { assertTrue(it.url, AllowedHosts.check(it.url)); assertEquals(64, it.sha256.length) }
        assertTrue(AllowedHosts.check("https://us.aws.cdn.hf.co/x"))
        assertTrue(AllowedHosts.check("https://release-assets.githubusercontent.com/x"))
        for (bad in listOf(
            "http://github.com/x", "https://github.com.evil.example/x", "https://evilgithub.com/x",
            "https://evilhf.co/x", "https://github.com@evil.example/x", "https://user@github.com/x",
            "https://github.com:8443/x", "file:///etc/hosts", "not a url",
        )) assertFalse(bad, AllowedHosts.check(bad))
    }

    // Updates

    private fun releasesJson(tag: String, pre: Boolean, commit: String, digest: String = "sha256:" + "a".repeat(64)) = """
        [{"tag_name":"$tag","prerelease":$pre,"target_commitish":"$commit","assets":[
          {"name":"photosort-app-x.apk","size":5,"digest":"$digest","browser_download_url":"${Repo.PHOTOSORT.downloads}$tag/photosort-app-x.apk"},
          {"name":"photosort-updater-x.apk","size":5,"digest":"$digest","browser_download_url":"https://evil.example/photosort-updater-x.apk"}]}]"""

    @Test fun updatesFollowTheRightChannel() {
        val stable = ReleaseParser.parse(releasesJson("v1.0.10", false, "main"), Repo.PHOTOSORT)
        val release = InstalledBuild("1.0.9", "", true, "release")
        assertNotNull(UpdateDecision.decide(stable, UpdateTarget.PHOTOSORT, release))
        assertNull(UpdateDecision.decide(stable, UpdateTarget.PHOTOSORT, release.copy(versionName = "1.0.10")))
        // An APK hosted anywhere else is ignored.
        assertNull(UpdateDecision.decide(stable, UpdateTarget.UPDATER, release))
        val test = ReleaseParser.parse(releasesJson("pr-3", true, "abc"), Repo.PHOTOSORT)
        val build = InstalledBuild("1.0.9", "def", false, "pr-3")
        assertNotNull(UpdateDecision.decide(test, UpdateTarget.PHOTOSORT, build))
        assertNull(UpdateDecision.decide(test, UpdateTarget.PHOTOSORT, build.copy(commit = "ABC")))
        // PhotoSort not installed yet.
        assertNotNull(UpdateDecision.decide(test, UpdateTarget.PHOTOSORT, build.copy(versionName = "0", commit = "")))
        assertNotNull(UpdateDecision.decide(stable, UpdateTarget.PHOTOSORT, release.copy(versionName = "0")))
        assertNull(UpdateDecision.decide(test, UpdateTarget.PHOTOSORT, release))
    }

    @Test fun everyBuildCanBeChosen() {
        fun r(tag: String, commit: String = "c") = ReleaseParser.parse(releasesJson(tag, !tag.startsWith("v"), commit), Repo.PHOTOSORT).single()
        val all = listOf(r("pr-9"), r("latest-debug"), r("v0.9.0"), r("pr-10", "abc"), r("odd"), r("pr-x"), r("v0.10.0"))
        assertEquals(listOf("v0.10.0", "v0.9.0", "latest-debug", "pr-10", "pr-9"), UpdateDecision.choices(all, UpdateTarget.PHOTOSORT).map { it.tag })
        assertTrue(UpdateDecision.choices(all, UpdateTarget.UPDATER).isEmpty())
        val build = InstalledBuild("0.1.0-pr-10.abc", "ABC", false, "pr-10")
        assertEquals(Standing.INSTALLED, UpdateDecision.standing(r("pr-10", "abc"), build))
        assertEquals(Standing.NEWER_PUSH, UpdateDecision.standing(r("pr-10", "def"), build))
        assertEquals(Standing.OTHER, UpdateDecision.standing(r("pr-9", "abc"), build))
        assertEquals(Standing.INSTALLED, UpdateDecision.standing(r("latest-debug", "abc"), build.copy(source = "main")))
        assertEquals(Standing.INSTALLED, UpdateDecision.standing(r("v0.9.0"), InstalledBuild("0.9.0", "", true, "release")))
        assertEquals(Standing.OTHER, UpdateDecision.standing(r("v0.9.0"), null))
        // After switching, updates come from the build that was picked.
        assertEquals("pr-9", UpdateDecision.decide(all, UpdateTarget.PHOTOSORT, build.copy(source = "pr-9"))!!.tag)
        assertEquals(mapOf("pr-8" to "Bin"), ReleaseParser.titles("""[{"number":8,"title":"Bin"}]"""))
    }

    @Test fun eachAppFollowsItsOwnProject() {
        val json = releasesJson("pr-3", true, "abc").replace("photosort-app-x", "downloadsort-app-x").replace(Repo.PHOTOSORT.downloads, Repo.DOWNLOADSORT.downloads)
        val theirs = ReleaseParser.parse(json, Repo.DOWNLOADSORT)
        assertNotNull(theirs.single().apk(UpdateTarget.DOWNLOADSORT))
        assertNull(theirs.single().apk(UpdateTarget.PHOTOSORT))
        // An APK that sits in the other project's releases is not accepted for this one.
        assertTrue(ReleaseParser.parse(json, Repo.PHOTOSORT).single().assets.isEmpty())
        assertTrue(ReleaseParser.parse(releasesJson("pr-3", true, "abc"), Repo.DOWNLOADSORT).single().assets.isEmpty())

        // The Updater comes from PhotoSort's PR 3. DownloadSort's PR 3 has nothing to do with it.
        val updater = InstalledBuild("0.1.0", "def", false, "pr-3")
        assertEquals("pr-3", UpdateDecision.startingPoint(updater, UpdateTarget.PHOTOSORT).source)
        val fresh = UpdateDecision.startingPoint(updater, UpdateTarget.DOWNLOADSORT)
        assertNull(UpdateDecision.decide(theirs, UpdateTarget.DOWNLOADSORT, fresh))
        assertEquals("latest-debug", UpdateDecision.decide(theirs + theirs.single().copy(tag = "latest-debug"), UpdateTarget.DOWNLOADSORT, fresh)!!.tag)
        // Once picked by hand, DownloadSort follows its own pull request.
        assertEquals("pr-3", UpdateDecision.decide(theirs, UpdateTarget.DOWNLOADSORT, updater)!!.tag)
        val release = UpdateDecision.startingPoint(InstalledBuild("1.2.0", "", true, "release"), UpdateTarget.DOWNLOADSORT)
        assertNotNull(UpdateDecision.decide(listOf(theirs.single().copy(tag = "v0.1.0", prerelease = false)), UpdateTarget.DOWNLOADSORT, release))
    }

    @Test fun apkWithoutPublishedHashIsIgnored() {
        assertNull(ReleaseParser.parse(releasesJson("v2.0.0", false, "main", ""), Repo.PHOTOSORT).single().apk(UpdateTarget.PHOTOSORT))
    }

    @Test fun explicitScoresFromTwoChipsAreComparedFairly() {
        for ((a, b) in listOf(0.5f to 0.6f, 0.0002f to 0.02f, 0.99f to 0.98f)) assertTrue("$a $b", ExplicitScore.agree(a, b))
        for ((a, b) in listOf(0.02f to 0.5f, 0.05f to 0.3f, 0.95f to 0.5f, 0f to 1f, Float.NaN to 0.1f)) {
            assertFalse("$a $b", ExplicitScore.agree(a, b)); assertFalse("$b $a", ExplicitScore.agree(b, a))
        }
        for (s in listOf(0.3f, 0.5f, 0.75f, Float.NaN)) assertTrue("$s", ExplicitScore.near(0.5f, s))
        for (s in listOf(0.001f, 0.1f, 0.9f)) assertFalse("$s", ExplicitScore.near(0.5f, s))
        // Whatever the limit, a score taken from the graphics chip alone cannot be on the wrong side of it.
        for (limit in listOf(0.05f, 0.3f, 0.5f, 0.95f)) for (i in 1 until 1000) for (j in 1 until 1000 step 7) {
            val fast = i / 1000f; val exact = j / 1000f
            if ((fast >= limit) != (exact >= limit) && abs(fast - exact) > 0.03f && ExplicitScore.agree(fast, exact)) assertTrue("$limit $fast $exact", ExplicitScore.near(limit, fast))
        }
    }

    @Test fun aWayIsGivenUpOnlyForAnswersThatWouldHaveBeenBelieved() {
        // Seen on a real phone. The processor decided all three, because they are near the limit.
        for ((fast, exact) in listOf(0.623f to 0.271f, 0.337f to 0.787f, 0.575f to 0.195f)) {
            assertTrue(ExplicitScore.near(0.5f, fast)); assertTrue("$fast $exact", ExplicitScore.holds(0.5f, fast, exact))
        }
        assertTrue(ExplicitScore.holds(0.5f, 0.01f, 0.05f))
        // Sure of itself and wrong, or nonsense anywhere.
        for ((fast, exact) in listOf(0.1f to 0.6f, 0.95f to 0.4f, 0.02f to 0.3f, 0.5f to 0.001f, Float.NaN to 0.5f)) assertFalse("$fast $exact", ExplicitScore.holds(0.5f, fast, exact))
        // Whatever the limit, a wrong side that would have been believed is never let through.
        for (limit in listOf(0.05f, 0.3f, 0.5f, 0.95f)) for (i in 1 until 1000) for (j in 1 until 1000 step 7) {
            val fast = i / 1000f; val exact = j / 1000f
            if ((fast >= limit) != (exact >= limit) && abs(fast - exact) > 0.03f && !ExplicitScore.near(limit, fast)) assertFalse("$limit $fast $exact", ExplicitScore.holds(limit, fast, exact))
        }
    }

    @Test fun joinsNewStepsToTheOldWeights() {
        val dir = java.nio.file.Files.createTempDirectory("fx").toFile()
        val old = File(dir, "old").apply { writeBytes(ByteArray(1000) { (it % 251).toByte() }) }
        val head = ByteArray(80) { 7 }
        val want = head.copyOf(100) + old.readBytes().drop(100)
        val sha = VerifiedCopy.hex(MessageDigest.getInstance("SHA-256").digest(want))
        val target = File(dir, "new")
        FastExplicit.join(old, head, 100, target, sha)
        assertArrayEquals(want, target.readBytes())
        target.delete()
        old.appendBytes(byteArrayOf(1))
        assertThrows(java.io.IOException::class.java) { FastExplicit.join(old, head, 100, target, sha) }
        assertFalse(target.exists())
    }

    @Test fun timeLeftFollowsTheRecentSpeed() {
        var t = 0L
        val pace = Pace { t }
        pace.start()
        t = 1000; assertNull("too early to say", pace.left(5f, 1000f))
        // 100 ms each for a long time, then 400 ms each, as in the background.
        for (n in 1..900) { t = 1000L + n * 100; pace.left(5f + n, 10_000f) }
        assertEquals(100f, pace.each!!, 5f)
        for (n in 1..200) { t += 400; pace.left(905f + n, 10_000f) }
        assertEquals(400f, pace.each!!, 5f)
        assertEquals((10_000 - 1105) * 400L, pace.left(1105f, 10_000f)!!, 60_000)
        assertEquals(0L, pace.left(10_000f, 10_000f))
        pace.start(50f); assertNull(pace.each)
        assertEquals(
            listOf("less than a minute left", "about 1 minute left", "about 119 minutes left", "about 2 hours left"),
            listOf(20_000L, 60_000L, 119 * 60_000L, 121 * 60_000L).map(Pace::words),
        )
    }

    private fun assertEquals(want: Long, got: Long, within: Long) = assertTrue("$got", abs(want - got) <= within)

    @Test fun groupingReportsSteadyProgress() {
        val r = Random(3)
        val vectors = List(3500) { Vectors.normalise(FloatArray(8) { r.nextGaussian().toFloat() }) }
        val seen = ArrayList<Float>()
        val groups = PhotoClusterer.cluster(vectors, 0.9f) { seen += it }
        assertEquals(3500, groups.sumOf { it.size })
        assertEquals(PhotoClusterer.cluster(vectors, 0.9f), groups)
        assertTrue(seen.zipWithNext().all { (a, b) -> b >= a - 1e-4f } && seen.first() >= 0f && seen.last() in 0.9f..1f)
    }

    // Moves

    @Test fun moveNamesNeverClash() {
        assertEquals("a.jpg", MovePlanner.freeName("a.jpg") { false })
        assertEquals("a (2).jpg", MovePlanner.freeName("a.jpg") { it in setOf("a.jpg", "a (1).jpg") })
        assertEquals("noext (1)", MovePlanner.freeName("noext") { it == "noext" })
        assertTrue(MovePlanner.isPhoto("X.HEIC")); assertFalse(MovePlanner.isPhoto("v.mp4")); assertFalse(MovePlanner.isPhoto(".a.jpg"))
        assertNull(MovePlanner.folderNameProblem("Lake trip 2026"))
        for (bad in listOf("", "  ", "../x", "a/b", ".hidden", "x.")) assertNotNull(bad, MovePlanner.folderNameProblem(bad))
    }

    // Places

    @Test fun namesPlacesOffline() {
        val places = Places.load(File("../app/src/main/assets/places.bin").inputStream())
        assertEquals("GB", places.nearest(53.4808, -2.2426)!!.country)
        assertEquals("Manchester", places.nearest(53.4808, -2.2426)!!.name)
        assertEquals("DE", places.nearest(52.52, 13.405)!!.country)
        assertEquals("FJ", places.nearest(-17.79, 177.42)!!.country)
        assertNull(places.nearest(0.0, 0.0)); assertNull(places.nearest(45.0, -40.0)); assertNull(places.nearest(999.0, 1.0))
    }

    // Names

    @Test fun namesSubjectsOnlyWhenClear() {
        val subjects = Subjects.load(File("../app/src/main/assets/subjects.bin").inputStream())
        assertTrue(subjects.size > 150)
        val lines = File("../scripts/subjects.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals("run scripts/build-subjects.py", lines.size, subjects.size)
        for (l in lines) assertNull(l, MovePlanner.folderNameProblem(l.substringBefore(" | ")))
        val nothing = List(5) { Vectors.normalise(noise(768)) }
        assertNull(subjects.clear(nothing)); assertNull(subjects.clear(emptyList())); assertTrue(subjects.ideas(emptyList()).isEmpty())
    }

    // Grouping

    @Test fun groupsBySubject() {
        val subjects = List(4) { noise() }
        val vectors = List(60) { near(subjects[it % 4]) } + List(5) { Vectors.normalise(noise()) }
        val groups = PhotoClusterer.cluster(vectors, 0.6f)
        assertEquals((0 until 65).toSet(), groups.flatten().toSet())
        assertEquals(65, groups.sumOf { it.size })
        assertEquals(listOf(15, 15, 15, 15), groups.take(4).map { it.size })
        groups.take(4).forEach { g -> assertEquals(1, g.map { it % 4 }.distinct().size) }
    }

    @Test fun largeSetsAreGroupedInBatches() {
        val subjects = List(3) { noise(16) }
        val groups = PhotoClusterer.cluster(List(3500) { near(subjects[it % 3], 0.2f) }, 0.6f)
        assertEquals(3, groups.size)
    }

    @Test fun splitGivesAtLeastTwoParts() {
        val a = noise(); val b = noise().mapIndexed { i, x -> a[i] + 0.5f * x }.toFloatArray()
        val parts = PhotoClusterer.split(List(10) { near(if (it < 5) a else b, 0.1f) }, 0.5f)
        assertEquals(setOf((0..4).toList(), (5..9).toList()), parts.toSet())
        assertTrue(PhotoClusterer.cluster(emptyList()).isEmpty())
    }

    // Matching

    private fun library(withContext: Boolean = false): Pair<List<FloatArray>, List<Example>> {
        // Folder 1 mixes two subjects, so its average alone looks like neither.
        val subjects = List(4) { noise() }
        var id = 0L
        val examples = subjects.flatMapIndexed { s, c ->
            val folder = if (s < 2) 1L else s.toLong()
            List(20) { Example(folder, PhotoFacts(id++, near(c), people = if (withContext && s == 2) setOf(9L) else emptySet())) }
        }
        return subjects to examples
    }
    private val folders = listOf(FolderInfo(1, false), FolderInfo(2, false), FolderInfo(3, true))

    @Test fun findsMixedFolderByNearestPhotos() {
        val (subjects, examples) = library()
        val m = FolderMatcher(folders, examples)
        val test = m.train()
        assertTrue("$test", test.right >= test.tested * 0.95)
        for (s in 0..1) {
            val best = m.match(PhotoFacts(-1, near(subjects[s])), true).first()
            assertEquals(1L, best.folderId); assertTrue("${best.confidence}", best.confidence > 0.7f)
        }
        val stranger = m.match(PhotoFacts(-1, Vectors.normalise(noise())), true).first()
        assertTrue("${stranger.confidence}", stranger.confidence < 0.4f)
    }

    @Test fun privateFoldersCanBeTheOnlyChoice() {
        val (subjects, examples) = library()
        val m = FolderMatcher(folders, examples)
        assertEquals(listOf(3L), m.match(PhotoFacts(-1, near(subjects[0])), false) { it.isPrivate }.map { it.folderId })
    }

    @Test fun namedPersonAddsEvidence() {
        val (subjects, examples) = library(withContext = true)
        val m = FolderMatcher(folders, examples)
        val v = near(subjects[2], 1.2f)
        fun p(people: Set<Long>, context: Boolean) =
            m.match(PhotoFacts(-1, v, people = people), context).first { it.folderId == 2L }.confidence
        assertTrue(p(setOf(9L), true) > p(emptySet(), true) + 0.1f)
        assertEquals(p(emptySet(), true), p(setOf(9L), false), 1e-6f)
    }

    @Test fun rejectionsLowerConfidence() {
        val (subjects, examples) = library()
        val v = near(subjects[2])
        val before = FolderMatcher(folders, examples).match(PhotoFacts(-1, v), true).first { it.folderId == 2L }
        val after = FolderMatcher(folders, examples, listOf(Rejection(2, v))).match(PhotoFacts(-1, v), true).first { it.folderId == 2L }
        assertTrue(after.confidence < before.confidence - 0.2f)
    }

    @Test fun littleDataKeepsDefaultsAndNeverCrashes() {
        assertTrue(FolderMatcher(folders, emptyList()).match(PhotoFacts(1, Vectors.normalise(noise())), true).isEmpty())
        val one = FolderMatcher(folders, library().second.filter { it.folderId == 2L })
        assertEquals(0, one.train().tested)
        assertEquals(1, one.match(PhotoFacts(-1, Vectors.normalise(noise())), true).size)
    }

    // People

    @Test fun facesGroupAndRespectCorrections() {
        val a = noise(128); val b = noise(128)
        val faces = List(12) {
            FaceClusterer.Face(it.toLong(), it.toLong(), near(if (it < 6) a else b, 0.3f), 0.2f, 0.2f, 0.5f, 0.5f, 0.9f, null)
        }
        val first = FaceClusterer.cluster(faces, emptyList(), emptyList(), emptyList())
        assertEquals(2, first.fresh.size)
        val named = faces.map { FaceClusterer.Face(it.id, it.mediaId, it.embedding, .2f, .2f, .5f, .5f, .9f, if (it.id < 6) "sam" else null) }
        val not = FaceClusterer.FaceAssertion(0, .2f, .2f, .5f, .5f, "sam", include = false)
        val second = FaceClusterer.cluster(named, listOf(FaceClusterer.PersonSeed("sam", true, 6)), listOf(not), emptyList())
        val sam = second.resolved.single { it.first == "sam" }.second.faceIds
        assertFalse(0L in sam); assertTrue(sam.containsAll(listOf(1L, 2L, 3L, 4L, 5L)))
    }
}
