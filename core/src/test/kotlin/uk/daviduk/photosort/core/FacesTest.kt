package uk.daviduk.photosort.core

import java.util.Random
import org.junit.Assert.*
import org.junit.Test

/** Made-up face vectors. They show that the rules hold, not how well real faces are told apart. */
class FacesTest {
    private val r = Random(11)
    private fun direction() = Vectors.normalise(FloatArray(128) { r.nextGaussian().toFloat() })
    private fun mix(a: FloatArray, b: FloatArray, share: Float = 0.5f) = Vectors.normalise(FloatArray(128) { a[it] * (1 - share) + b[it] * share })
    private fun like(c: FloatArray, noise: Float = 0.7f): FloatArray { val d = direction(); return Vectors.normalise(FloatArray(128) { c[it] + noise * d[it] }) }
    private fun face(id: Int, v: FloatArray, person: String? = null, sure: Boolean = true) =
        FaceClusterer.Face(id.toLong(), id.toLong(), v, .1f, .1f, .4f, .4f, if (sure) .93f else .82f, person)
    private fun rule(id: Int, person: String, include: Boolean) = FaceClusterer.FaceAssertion(id.toLong(), .1f, .1f, .4f, .4f, person, include)
    private fun named(id: String, faces: Int = 20) = FaceClusterer.PersonSeed(id, true, faces)
    private fun run(faces: List<FaceClusterer.Face>, people: List<FaceClusterer.PersonSeed> = emptyList(), rules: List<FaceClusterer.FaceAssertion> = emptyList()) =
        FaceClusterer.cluster(faces, people, rules, emptyList())
    private fun FaceClusterer.Result.of(p: String) = resolved.single { it.first == p }.second.faceIds.toSet()
    private fun ids(r: IntRange) = r.map { it.toLong() }.toSet()

    private val a = direction(); private val b = direction()

    @Test fun aFaceInBetweenDoesNotJoinTwoPeople() {
        val faces = (0 until 20).map { face(it, like(a)) } + (20 until 40).map { face(it, like(b)) } + (40 until 43).map { face(it, mix(a, b, .5f)) }
        val groups = run(faces).fresh.map { it.faceIds.toSet() }
        assertTrue(groups.none { g -> g.any { it < 20 } && g.any { it in 20L..39L } })
        assertEquals(20, groups.maxOf { g -> g.count { it < 20 } })
    }

    @Test fun twoNamedPeopleNeverBecomeOne() {
        // So alike that nothing but the names keeps them apart.
        val twin = mix(a, b, .25f)
        val faces = (0 until 20).map { face(it, like(a, .3f), "sam") } + (20 until 40).map { face(it, like(twin, .3f), "alex") }
        val result = run(faces, listOf(named("sam"), named("alex")))
        assertEquals(ids(0..19), result.of("sam")); assertEquals(ids(20..39), result.of("alex"))
    }

    @Test fun wrongFacesLeaveANamedPerson() {
        // Sam's group had taken in a friend and some odd ones.
        val faces = (0 until 20).map { face(it, like(a), "sam") } + (20 until 30).map { face(it, like(b), "sam") } + (30 until 34).map { face(it, direction(), "sam", sure = false) }
        val result = run(faces, listOf(named("sam", 34)))
        assertEquals(ids(0..19), result.of("sam"))
        assertEquals(listOf(ids(20..29)), result.fresh.filter { it.faceIds.size > 1 }.map { it.faceIds.toSet() })
        assertEquals(ids(30..33), result.unassignedFaceIds.toSet())
    }

    @Test fun facesTakenOutStayOutWithTheOthersLikeThem() {
        val friend = mix(a, b, .35f)
        val faces = (0 until 20).map { face(it, like(a, .4f), "sam") } + (20 until 26).map { face(it, like(friend, .3f)) }
        val result = run(faces, listOf(named("sam")), listOf(rule(20, "sam", false), rule(21, "sam", false)))
        assertFalse(20L in result.of("sam")); assertFalse(21L in result.of("sam"))
        assertTrue(result.of("sam").containsAll(ids(0..19)))
    }

    @Test fun peopleTheUserMergedStayMerged() {
        val faces = (0 until 10).map { face(it, like(a), "sam") } + (10 until 16).map { face(it, like(b), "sam") }
        val rules = (10 until 16).map { rule(it, "sam", true) } + rule(0, "sam", true)
        assertEquals(ids(0..15), run(faces, listOf(named("sam")), rules).of("sam"))
    }

    @Test fun doubtfulFacesJoinOnlyWhatTheyClearlyMatch() {
        val faces = (0 until 10).map { face(it, like(a)) } + face(10, like(a, .4f), sure = false) + (11 until 15).map { face(it, like(b, .2f), sure = false) }
        val result = run(faces)
        assertEquals(listOf(ids(0..10)), result.fresh.map { it.faceIds.toSet() })
        assertEquals(ids(11..14), result.unassignedFaceIds.toSet())
    }

    @Test fun groupingAgainOrInAnotherOrderChangesNothing() {
        val faces = List(8) { direction() }.flatMapIndexed { p, c -> List(15) { face(p * 15 + it, like(c, .9f)) } }
        val first = run(faces).fresh.map { it.faceIds.toSet() }.toSet()
        assertEquals(first, run(faces.shuffled(r)).fresh.map { it.faceIds.toSet() }.toSet())
        val who = first.flatMapIndexed { g, f -> f.map { it to "p$g" } }.toMap()
        val again = run(faces.map { face(it.id.toInt(), it.embedding, who[it.id]) }, first.indices.map { FaceClusterer.PersonSeed("p$it", false, 15) })
        assertEquals(first, again.resolved.map { it.second.faceIds.toSet() }.toSet())
    }
}
