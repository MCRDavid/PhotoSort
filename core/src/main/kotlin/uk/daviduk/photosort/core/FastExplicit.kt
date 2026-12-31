package uk.daviduk.photosort.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.ln

/**
 * The explicit check with its steps rearranged so the graphics chip can run them. The weights and
 * the answers are the same. Made on the phone from the checked [ModelFiles.EXPLICIT] and a new
 * description of the steps, which scripts/build-explicit-graph.py writes.
 */
object FastExplicit {
    const val NAME = "nsfw_image_detector_int8_gpu3.tflite"
    /** Made by earlier versions, and no longer needed. */
    val OLD_NAMES = listOf("nsfw_image_detector_int8_gpu.tflite", "nsfw_image_detector_int8_gpu2.tflite")
    const val WEIGHTS_AT = 1_479_152L
    const val SHA256 = "56899f45e83e42f628a0988545140b4630d9b6abf784dd7d707a016fb38a81eb"

    fun build(original: File, steps: InputStream, target: File) {
        val head = GZIPInputStream(steps).use { it.readBytes() }
        join(original, head, WEIGHTS_AT, target, SHA256)
    }

    /** [head], then nothing up to [weightsAt], then the rest of [original]. Kept only if [sha256] fits. */
    fun join(original: File, head: ByteArray, weightsAt: Long, target: File, sha256: String) {
        if (head.size > weightsAt) throw IOException("The new steps do not fit")
        original.inputStream().use { weights ->
            weights.channel.position(weightsAt)
            val start = head.copyOf(weightsAt.toInt())
            VerifiedCopy.copy(SequenceInputStream(start.inputStream(), weights), target, original.length(), sha256)
        }
    }
}

/**
 * Compares explicit scores from two chips. The processor rounds as it goes and the graphics chip
 * does not, so good answers still differ a little, and most near the middle: by up to 0.43 on
 * the log-odds scale used here, in 89 public photos. That is 0.1 around a score of 0.5, but
 * next to nothing around 0.01.
 */
object ExplicitScore {
    /** How far apart two scores are on that scale. */
    fun gap(a: Float, b: Float) = abs(odds(a) - odds(b))

    private fun odds(p: Float) = p.coerceIn(0.001f, 0.999f).let { ln(it / (1 - it)) }

    fun agree(a: Float, b: Float) = a.isFinite() && b.isFinite() && abs(odds(a) - odds(b)) <= 1.2f || abs(a - b) <= 0.03f

    /**
     * Whether the graphics chip's [fast] score is good enough to go on trusting it, given the
     * processor's [exact] one. The two are never quite alike on a photo that could go either way,
     * and near [limit] the processor's score is the one used, so there only nonsense counts. Where
     * the chip would be believed, the two must be close and on the same side.
     */
    fun holds(limit: Float, fast: Float, exact: Float): Boolean {
        if (!fast.isFinite() || !exact.isFinite()) return false
        val apart = gap(fast, exact)
        return when {
            agree(fast, exact) -> true
            near(limit, fast) -> apart <= 3f
            else -> apart <= 2f && (fast >= limit) == (exact >= limit) && !near(limit, exact)
        }
    }

    /** Close enough to [limit] that the slower second opinion is worth having. */
    fun near(limit: Float, score: Float) = !score.isFinite() || abs(odds(score) - odds(limit)) < 1.5f
}
