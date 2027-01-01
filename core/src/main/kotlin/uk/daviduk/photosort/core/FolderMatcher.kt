package uk.daviduk.photosort.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/** What the matcher knows about one photo. */
class PhotoFacts(
    val id: Long,
    val vector: FloatArray,
    /** Milliseconds since 1970 from EXIF, or null. File dates are not trusted. */
    val takenAt: Long? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Named people only. */
    val people: Set<Long> = emptySet(),
)

class FolderInfo(val id: Long, val isPrivate: Boolean)

class Example(val folderId: Long, val photo: PhotoFacts)

/** The user said a photo like this does not belong in this folder. */
class Rejection(val folderId: Long, val vector: FloatArray)

/** Why a folder was suggested, in numbers the app can turn into words. */
data class Evidence(
    val knn: Float,
    val average: Float,
    val nearestIds: List<Long>,
    val peopleShared: Set<Long>,
    val nearbyPhotos: Int,
    val sameTimePhotos: Int,
)

data class Match(val folderId: Long, val confidence: Float, val evidence: Evidence)

/** How well the matcher places photos you already sorted, each one hidden in turn. */
data class SelfTest(val tested: Int, val right: Int, val strong: Int, val strongRight: Int)

/**
 * Scores a photo against folders the user already sorted.
 *
 * Evidence per folder: the nearest few example photos, the folder average, the lead over
 * the next folder, named people, place, date and past rejections. A logistic model turns
 * these into a confidence. Its starting weights are sensible defaults; [train] adjusts them
 * on the user's own folders, pulled back towards the defaults when there is little data.
 */
class FolderMatcher(
    folders: List<FolderInfo>,
    examples: List<Example>,
    rejections: List<Rejection> = emptyList(),
    var weights: DoubleArray = DEFAULT_WEIGHTS.copyOf(),
) {
    private val folders = folders.filter { f -> examples.any { it.folderId == f.id } }
    private val slot = this.folders.withIndex().associate { it.value.id to it.index }
    private val examples = examples.filter { it.folderId in slot }
    private val rejections = rejections.filter { it.folderId in slot }.groupBy { slot.getValue(it.folderId) }
    private val size = examples.firstOrNull()?.photo?.vector?.size ?: 0
    private val sums = Array(this.folders.size) { FloatArray(size) }
    private val counts = IntArray(this.folders.size)
    private val peopleInFolder = Array(this.folders.size) { HashMap<Long, Int>() }
    private val peopleTotal = HashMap<Long, Int>()

    init {
        for (e in this.examples) {
            val f = slot.getValue(e.folderId)
            Vectors.addTo(sums[f], e.photo.vector)
            counts[f]++
            for (p in e.photo.people) {
                peopleInFolder[f].merge(p, 1, Int::plus)
                peopleTotal.merge(p, 1, Int::plus)
            }
        }
    }

    val isEmpty get() = folders.isEmpty()
    private val privateIds = this.folders.filter { it.isPrivate }.map { it.id }.toSet()
    val hasPrivate get() = privateIds.isNotEmpty()
    fun isPrivate(folderId: Long) = folderId in privateIds

    private class Scored(val features: DoubleArray, val evidence: Evidence)

    /**
     * Folders for [photo], best first. [context] adds people, place and date; leave it off
     * for private photos and for the first, similarity only pass.
     */
    fun match(photo: PhotoFacts, context: Boolean, allowed: (FolderInfo) -> Boolean = { true }): List<Match> {
        val use = BooleanArray(folders.size) { allowed(folders[it]) }
        return score(photo, context, use, leaveOut = false).mapIndexedNotNull { f, s ->
            s?.let { Match(folders[f].id, probability(it.features).toFloat(), it.evidence) }
        }.sortedByDescending { it.confidence }
    }

    private fun score(photo: PhotoFacts, context: Boolean, use: BooleanArray, leaveOut: Boolean): Array<Scored?> {
        val n = folders.size
        val topSim = Array(n) { FloatArray(NEAREST) { -2f } }
        val topId = Array(n) { LongArray(NEAREST) }
        val near = IntArray(n)
        val sameTime = IntArray(n)
        val removed = arrayOfNulls<FloatArray>(n)
        val removedCount = IntArray(n)
        for (e in examples) {
            val f = slot.getValue(e.folderId)
            if (!use[f]) continue
            val o = e.photo
            if (leaveOut && (o.id == photo.id || isBurst(o, photo))) {
                // Hide the photo and its near copies, or the self test would be too easy.
                Vectors.addTo(removed[f] ?: FloatArray(size).also { removed[f] = it }, o.vector)
                removedCount[f]++
                continue
            }
            if (o.id == photo.id) continue
            insert(topSim[f], topId[f], Vectors.dot(photo.vector, o.vector), o.id)
            if (context) {
                if (photo.lat != null && photo.lon != null && o.lat != null && o.lon != null &&
                    abs(photo.lat - o.lat) < 0.05 && distanceKm(photo.lat, photo.lon, o.lat, o.lon) <= NEAR_KM
                ) near[f]++
                if (photo.takenAt != null && o.takenAt != null && abs(photo.takenAt - o.takenAt) <= SAME_TIME_MS) sameTime[f]++
            }
        }
        val knn = FloatArray(n) { f ->
            val found = topSim[f].filter { it > -2f }
            if (found.isEmpty()) -2f else found.average().toFloat()
        }
        val nearAll = near.sum()
        val timeAll = sameTime.sum()
        return Array(n) { f ->
            val left = counts[f] - removedCount[f]
            if (!use[f] || left <= 0 || knn[f] <= -2f) return@Array null
            var sum = sums[f]
            removed[f]?.let { r -> sum = FloatArray(size) { sums[f][it] - r[it] } }
            val average = Vectors.dot(photo.vector, Vectors.normalise(sum))
            var next = -2f
            for (g in 0 until n) if (g != f && knn[g] > next) next = knn[g]
            val lead = if (next <= -2f) 0f else knn[f] - next

            var face = 0.0
            val shared = HashSet<Long>()
            if (context) for (p in photo.people) {
                val hide = if (leaveOut) 1 else 0
                val here = (peopleInFolder[f][p] ?: 0) - (if (leaveOut && folders[f].id == folderOf(photo.id)) hide else 0)
                val total = (peopleTotal[p] ?: 0) - hide
                if (here <= 0 || total <= 0) continue
                shared += p
                // High when the person is common here and rarely in other folders.
                face = maxOf(face, min(1.0, here / 3.0) * here / total * min(1.0, 2.0 * here / left))
            }
            val geo = if (near[f] == 0) 0.0 else near[f].toDouble() / nearAll * min(1.0, near[f] / 3.0)
            val time = if (sameTime[f] == 0) 0.0 else sameTime[f].toDouble() / timeAll * min(1.0, sameTime[f] / 3.0)
            val rejected = rejections[f]?.maxOf { Vectors.dot(photo.vector, it.vector) }
                ?.let { ((it - 0.80) / 0.15).coerceIn(0.0, 1.0) } ?: 0.0

            Scored(
                doubleArrayOf(
                    1.0,
                    ((knn[f] - 0.70) * 10).coerceIn(-3.0, 3.0),
                    ((average - 0.70) * 10).coerceIn(-3.0, 3.0),
                    (lead * 10.0).coerceIn(-3.0, 3.0),
                    face, geo, time, rejected,
                ),
                Evidence(
                    knn[f], average,
                    topId[f].indices.filter { topSim[f][it] > -2f }.map { topId[f][it] },
                    shared, near[f], sameTime[f],
                ),
            )
        }
    }

    private val folderOfPhoto by lazy { this.examples.associate { it.photo.id to it.folderId } }
    private fun folderOf(id: Long) = folderOfPhoto[id]

    private fun isBurst(a: PhotoFacts, b: PhotoFacts) =
        a.takenAt != null && b.takenAt != null && abs(a.takenAt - b.takenAt) <= BURST_MS

    private fun insert(sims: FloatArray, ids: LongArray, sim: Float, id: Long) {
        var i = NEAREST - 1
        if (sim <= sims[i]) return
        while (i > 0 && sims[i - 1] < sim) { sims[i] = sims[i - 1]; ids[i] = ids[i - 1]; i-- }
        sims[i] = sim; ids[i] = id
    }

    private fun probability(x: DoubleArray): Double {
        var z = 0.0
        for (i in x.indices) z += weights[i] * x[i]
        return 1.0 / (1.0 + exp(-z))
    }

    /**
     * Hides sorted photos one at a time, learns how much each kind of evidence should
     * count, and reports how often the right folder came first.
     * Photos in private folders are tested on similarity only.
     */
    fun train(maxPhotos: Int = 800, strong: Float = 0.7f, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): SelfTest {
        if (folders.size < 2) return SelfTest(0, 0, 0, 0)
        val step = (examples.size / maxPhotos).coerceAtLeast(1)
        val everywhere = BooleanArray(folders.size) { true }
        val rows = ArrayList<DoubleArray>(); val labels = ArrayList<Int>()
        val tests = ArrayList<Pair<Int, Array<Scored?>>>()
        for (i in examples.indices step step) {
            onProgress(i, examples.size)
            val e = examples[i]
            val f = slot.getValue(e.folderId)
            val scored = score(e.photo, !folders[f].isPrivate, everywhere, leaveOut = true)
            val own = scored[f] ?: continue
            tests += f to scored
            rows += own.features; labels += 1
            scored.withIndex().filter { it.index != f && it.value != null }
                .sortedByDescending { it.value!!.evidence.knn }.take(3)
                .forEach { rows += it.value!!.features; labels += 0 }
        }
        if (rows.isNotEmpty()) fit(rows, labels)
        var right = 0; var strongCount = 0; var strongRight = 0
        for ((f, scored) in tests) {
            val best = scored.withIndex().filter { it.value != null }.maxBy { probability(it.value!!.features) }
            val ok = best.index == f
            if (ok) right++
            if (probability(best.value!!.features) >= strong) { strongCount++; if (ok) strongRight++ }
        }
        return SelfTest(tests.size, right, strongCount, strongRight)
    }

    /** Newton's method for logistic regression, with a pull towards the default weights. */
    private fun fit(rows: List<DoubleArray>, labels: List<Int>) {
        val d = DEFAULT_WEIGHTS.size
        val w = DEFAULT_WEIGHTS.copyOf()
        fun loss(w: DoubleArray): Double {
            var l = 0.0
            for (r in rows.indices) {
                var z = 0.0
                for (i in 0 until d) z += w[i] * rows[r][i]
                val m = if (labels[r] == 1) z else -z
                l += if (m > 0) ln(1 + exp(-m)) else -m + ln(1 + exp(m))
            }
            for (i in 0 until d) l += PRIOR / 2 * (w[i] - DEFAULT_WEIGHTS[i]).let { it * it }
            return l
        }
        var current = loss(w)
        repeat(25) {
            val g = DoubleArray(d); val h = Array(d) { DoubleArray(d) }
            for (r in rows.indices) {
                val x = rows[r]
                var z = 0.0
                for (i in 0 until d) z += w[i] * x[i]
                val p = 1 / (1 + exp(-z))
                for (i in 0 until d) {
                    g[i] += (p - labels[r]) * x[i]
                    for (j in 0 until d) h[i][j] += p * (1 - p) * x[i] * x[j]
                }
            }
            for (i in 0 until d) { g[i] += PRIOR * (w[i] - DEFAULT_WEIGHTS[i]); h[i][i] += PRIOR }
            val delta = solve(h, g)
            var scale = 1.0
            while (scale > 1e-4) {
                val next = DoubleArray(d) { i -> w[i] - scale * delta[i] }
                // More similar must never count against a folder, whatever the data says.
                for (i in 1..6) next[i] = next[i].coerceAtLeast(0.0)
                next[7] = next[7].coerceAtMost(0.0)
                val l = loss(next)
                if (l < current - 1e-9) { next.copyInto(w); current = l; break }
                scale /= 2
            }
            if (scale <= 1e-4) { weights = w; return }
        }
        weights = w
    }

    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        val m = Array(n) { a[it] + b[it] }
        for (c in 0 until n) {
            val p = (c until n).maxBy { abs(m[it][c]) }
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in 0 until n) if (r != c) {
                val k = m[r][c] / m[c][c]
                for (j in c..n) m[r][j] -= k * m[c][j]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }

    companion object {
        const val NEAREST = 3
        const val NEAR_KM = 2.0
        const val SAME_TIME_MS = 12L * 3600 * 1000
        private const val BURST_MS = 2L * 60 * 1000
        private const val PRIOR = 5.0
        /** Bias, nearest photos, folder average, lead, people, place, date, rejected before. */
        val DEFAULT_WEIGHTS = doubleArrayOf(-1.0, 1.2, 0.4, 0.8, 2.5, 1.0, 1.0, -3.0)
    }
}
