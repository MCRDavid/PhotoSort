package uk.daviduk.photosort.core

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Names what photos show, from a fixed list of everyday subjects. Each subject was turned into
 * a vector on a computer (scripts/build-subjects.py), so nothing is looked up or sent anywhere.
 */
class Subjects private constructor(private val names: List<String>, private val vectors: List<FloatArray>) {
    data class Guess(val name: String, val score: Float)

    val size get() = names.size

    /** Subjects for a set of photos taken together, best first. */
    fun rank(photos: List<FloatArray>): List<Guess> {
        if (photos.isEmpty()) return emptyList()
        val mean = FloatArray(photos[0].size)
        photos.forEach { Vectors.addTo(mean, it, 1f / photos.size) }
        return names.indices.map { Guess(names[it], Vectors.dot(mean, vectors[it])) }.sortedByDescending { it.score }
    }

    /** One name, only when the photos clearly share it. */
    fun clear(photos: List<FloatArray>): String? {
        val r = rank(photos)
        return r.firstOrNull()?.takeIf { it.score >= CLEAR && it.score - (r.getOrNull(1)?.score ?: 0f) >= LEAD }?.name
    }

    /** Names worth offering for the user to pick from. */
    fun ideas(photos: List<FloatArray>): List<String> = rank(photos).take(3).filter { it.score >= POSSIBLE }.map { it.name }

    companion object {
        // Set on 240 public photos: groups of one subject scored 0.07 to 0.13 for the right name,
        // mixed groups no more than 0.055.
        const val CLEAR = 0.075f
        const val LEAD = 0.008f
        const val POSSIBLE = 0.06f

        fun load(input: InputStream): Subjects = DataInputStream(GZIPInputStream(input).buffered()).use { d ->
            val count = d.readInt(); val size = d.readInt()
            require(count in 1..5000 && size in 1..4096) { "Not a subjects file" }
            d.readFloat(); d.readFloat()
            val names = ArrayList<String>(count); val vectors = ArrayList<FloatArray>(count)
            val bytes = ByteArray(size)
            repeat(count) {
                names += d.readUTF()
                d.readFully(bytes)
                vectors += Vectors.normalise(FloatArray(size) { i -> bytes[i].toFloat() })
            }
            Subjects(names, vectors)
        }
    }
}
