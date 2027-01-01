package uk.daviduk.photosort.core

import java.util.Random
import org.junit.Assert.*
import org.junit.Test

/** Collections the size of a real phone's. */
class LargeTest {
    private fun faces(people: Int, each: Int, noise: Float, seed: Long = 5): List<FaceClusterer.Face> {
        val r = Random(seed)
        fun direction() = Vectors.normalise(FloatArray(128) { r.nextGaussian().toFloat() })
        val centres = List(people) { direction() }
        return List(people * each) { n ->
            val c = centres[n % people]; val d = direction()
            FaceClusterer.Face(n + 1L, n + 1L, Vectors.normalise(FloatArray(128) { c[it] + noise * d[it] }), .1f, .1f, .5f, .5f, .9f, null)
        }
    }

    @Test fun onePersonInThousandsOfPhotosFitsInMemory() {
        val all = faces(2, 4000, 0.4f)
        val rt = Runtime.getRuntime(); System.gc()
        val before = rt.totalMemory() - rt.freeMemory()
        var most = 0L
        val t = System.nanoTime()
        val result = FaceClusterer.cluster(all, emptyList(), emptyList(), emptyList()) { _, _ -> most = maxOf(most, rt.totalMemory() - rt.freeMemory() - before) }
        println("8000 faces: ${(System.nanoTime() - t) / 1_000_000} ms, up to ${most / 1_000_000} MB")
        assertTrue("used $most bytes", most < 150_000_000)
        assertEquals(listOf(4000, 4000), result.fresh.map { it.faceIds.size })
    }

    @Test fun manyPeopleInThousandsOfPhotos() {
        val all = faces(500, 20, 0.9f)
        val t = System.nanoTime()
        val groups = FaceClusterer.cluster(all, emptyList(), emptyList(), emptyList()).fresh.filter { it.faceIds.size > 1 }
        println("10000 faces of 500 people: ${(System.nanoTime() - t) / 1_000_000} ms, ${groups.size} groups")
        assertTrue(groups.all { g -> g.faceIds.map { (it - 1) % 500 }.toSet().size == 1 })
    }
}
