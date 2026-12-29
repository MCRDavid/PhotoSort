package uk.daviduk.photosort.core

/**
 * Groups photos by similarity using average linkage: two groups join only when their
 * photos are alike on average, so one odd photo cannot chain two subjects together.
 *
 * The average similarity between two groups equals dot(sumA, sumB) / (sizeA * sizeB), so
 * only one summed vector per group is needed, not a full matrix. The nearest neighbour
 * chain method then gives the exact result.
 */
object PhotoClusterer {
    const val DEFAULT_THRESHOLD = 0.68f
    private const val BATCH = 3000

    /**
     * Returns groups of indexes into [vectors], largest first. Every index appears once.
     * [onProgress] gets the share of the work done, from 0 to 1.
     */
    fun cluster(vectors: List<FloatArray>, threshold: Float = DEFAULT_THRESHOLD, onProgress: (Float) -> Unit = {}): List<List<Int>> {
        if (vectors.isEmpty()) return emptyList()
        var before = 0f
        var groups = vectors.indices.map { intArrayOf(it) }
        // Large sets: group each batch first, then group the results together.
        if (groups.size > BATCH) {
            // The work grows with the square of the number of photos. How many groups the batches
            // leave is not known yet, so the last step is guessed at half of the photos.
            val batches = groups.chunked(BATCH)
            val first = batches.sumOf { square(it.size) }
            val all = first + square(groups.size / 2)
            var done = 0.0
            groups = batches.flatMap { b ->
                merge(vectors, b, threshold) { onProgress(((done + it * square(b.size)) / all).toFloat()) }.also { done += square(b.size) }
            }
            before = (first / all).toFloat()
        }
        return merge(vectors, groups, threshold) { onProgress(before + (1 - before) * it) }
            .map { it.sorted() }
            .sortedWith(compareByDescending<List<Int>> { it.size }.thenBy { it.first() })
    }

    /**
     * Splits one group into at least two parts. Tries rising thresholds and keeps the one
     * with the largest second part, so it finds two subjects rather than one odd photo.
     */
    fun split(vectors: List<FloatArray>, from: Float = 0.5f): List<List<Int>> {
        var best: List<List<Int>> = emptyList()
        var threshold = from
        while (threshold < 0.995f) {
            val parts = cluster(vectors, threshold)
            if (parts.size > 1 && (best.isEmpty() || parts[1].size > best[1].size)) best = parts
            if (parts.size == vectors.size) break
            threshold += 0.02f
        }
        return best.ifEmpty { listOf(vectors.indices.toList()) }
    }

    private fun square(n: Int) = n.toDouble() * n

    private fun merge(vectors: List<FloatArray>, start: List<IntArray>, threshold: Float, onProgress: (Float) -> Unit = {}): List<IntArray> {
        val n = start.size
        val members = arrayOfNulls<IntArray>(n)
        val sums = arrayOfNulls<FloatArray>(n)
        for (i in 0 until n) {
            members[i] = start[i]
            val sum = FloatArray(vectors[start[i][0]].size)
            for (m in start[i]) Vectors.addTo(sum, vectors[m])
            sums[i] = sum
        }
        val done = ArrayList<IntArray>()
        val active = ArrayList<Int>(n).apply { addAll(0 until n) }
        val chain = ArrayList<Int>()

        fun similarity(a: Int, b: Int): Float =
            Vectors.dot(sums[a]!!, sums[b]!!) / (members[a]!!.size.toFloat() * members[b]!!.size)

        while (active.isNotEmpty()) {
            val rest = active.size.toFloat() / n
            onProgress(1 - rest * rest)
            if (chain.isEmpty()) chain += active[0]
            val top = chain.last()
            val previous = if (chain.size > 1) chain[chain.size - 2] else -1
            // Prefer the previous link on ties so the chain always ends.
            var best = previous
            var bestSim = if (previous >= 0) similarity(top, previous) else Float.NEGATIVE_INFINITY
            for (other in active) {
                if (other == top || other == previous) continue
                val s = similarity(top, other)
                if (s > bestSim) { bestSim = s; best = other }
            }
            if (best < 0 || bestSim < threshold) {
                // Average linkage never gets closer by merging others, so this group is final.
                done += members[top]!!
                active.remove(top)
                chain.removeAt(chain.size - 1)
            } else if (best == previous) {
                chain.removeAt(chain.size - 1)
                chain.removeAt(chain.size - 1)
                Vectors.addTo(sums[previous]!!, sums[top]!!)
                members[previous] = members[previous]!! + members[top]!!
                active.remove(top)
                sums[top] = null
            } else {
                chain += best
            }
        }
        return done
    }
}
