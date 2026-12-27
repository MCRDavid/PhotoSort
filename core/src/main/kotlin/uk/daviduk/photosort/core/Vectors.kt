package uk.daviduk.photosort.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Maths on embeddings. Vectors are L2-normalised, so a dot product is a cosine similarity. */
object Vectors {
    fun dot(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "Vector sizes differ: ${a.size} and ${b.size}" }
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun normalise(v: FloatArray): FloatArray {
        var sum = 0.0
        for (x in v) sum += x.toDouble() * x
        val norm = sqrt(sum).coerceAtLeast(1e-10)
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    fun addTo(sum: FloatArray, v: FloatArray, sign: Float = 1f) {
        for (i in sum.indices) sum[i] += sign * v[i]
    }

    fun toBytes(v: FloatArray): ByteArray {
        val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.asFloatBuffer().put(v)
        return b.array()
    }

    fun fromBytes(b: ByteArray): FloatArray {
        val out = FloatArray(b.size / 4)
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }
}
