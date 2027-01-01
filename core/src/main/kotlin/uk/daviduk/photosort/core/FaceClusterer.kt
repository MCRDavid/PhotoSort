/*
 * SPDX-FileCopyrightText: 2023-2026 IacobIacob01
 * SPDX-License-Identifier: Apache-2.0
 *
 * From ReFra (https://github.com/IacobIonut01/ReFra), commit
 * 2da96cd815158984fc9eed3b2bf794d56d88457a, FaceClusterer.kt.
 * Licence: licences/ReFra-Apache-2.0.txt.
 * Changed for PhotoSort: package name, no longer a suspend function, and the grouping itself is
 * new: average likeness between whole groups in place of links between single faces, and people
 * the user named or corrected are fixed points that can never be joined to each other.
 */

package uk.daviduk.photosort.core

import kotlin.math.sqrt

/**
 * Groups all faces into people again from scratch, so the result does not depend on scan order.
 *
 * Linking single faces to each other fails with thousands of them: one blurred face, cartoon or
 * dog that looks a little like two people joins both, and everyone linked to them. So:
 *
 *  1. Two groups join only when their faces are alike on average, closest groups first.
 *  2. Everyone the user named or corrected starts as a group of their own: their confirmed faces
 *     and the largest set of their faces that belong together. Groups of two such people never
 *     join, and a face taken out of a person never gets back to them.
 *  3. Small and doubtful faces never help to join anything. Each goes to the group it clearly
 *     belongs to, or to nobody.
 *  4. Other groups keep the person that most of their faces had before.
 */
object FaceClusterer {

    /** Groups join while their faces are at least this alike on average. OpenCV calls 0.363 the same person for two single faces. */
    const val JOIN = 0.45f

    /** A new person made of only two faces needs more, because there is so little to go on. */
    const val PAIR = 0.50f

    /** A doubtful face joins a group of some size that it is this much like on average. */
    const val ATTACH = 0.50f
    private const val ATTACH_TO = 3

    /** Minimum normalized-box-area x confidence for a face to be used at all. */
    const val MIN_FACE_QUALITY = 0.002f

    /** Below either of these a face is doubtful: it may be far away, blurred, a drawing or an animal. */
    const val SURE_QUALITY = 0.004f
    const val SURE_CONFIDENCE = 0.88f

    /** Clear enough to help decide who belongs together. */
    fun sure(face: Face) = face.quality >= SURE_QUALITY && face.confidence >= SURE_CONFIDENCE

    /** IoU at which a stored assertion box matches a live face box. */
    const val LINK_MATCH_IOU = 0.5f

    class Face(
        val id: Long,
        val mediaId: Long,
        val embedding: FloatArray,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val confidence: Float,
        val personId: String?
    ) {
        val area: Float get() = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
        val quality: Float get() = area * confidence
    }

    /** An existing person row, reduced to what grouping needs. */
    class PersonSeed(
        val id: String,
        /** True when the user touched this person (named or hidden) — wins identity ties. */
        val curated: Boolean,
        val faceCount: Int
    )

    /** A face-scoped user assertion: "this face (mediaId + box, matched by IoU) is / is not personId". */
    class FaceAssertion(
        val mediaId: Long,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val personId: String,
        val include: Boolean
    )

    /** A media-scoped user assertion: "this photo does not contain personId". */
    class MediaAssertion(
        val mediaId: Long,
        val personId: String
    )

    /**
     * A media+box region that must never enter a person group — written when a
     * person is deleted. Matched to live faces by [LINK_MATCH_IOU], the
     * same rule as [FaceAssertion], so it survives re-detected face ids.
     */
    class Suppression(
        val mediaId: Long,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )

    /** A connected component of faces plus its normalized centroid. */
    class Component(
        val faceIds: List<Long>,
        val centroid: FloatArray
    )

    class Result(
        /** Components mapped onto an existing person id. */
        val resolved: List<Pair<String, Component>>,
        /** Components that need a new person row. */
        val fresh: List<Component>,
        /** Face ids that end up with no person (low quality or incoherent outliers). */
        val unassignedFaceIds: List<Long>
    )

    fun cluster(
        faces: List<Face>,
        persons: List<PersonSeed>,
        faceAssertions: List<FaceAssertion>,
        mediaAssertions: List<MediaAssertion>,
        suppressions: List<Suppression> = emptyList(),
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result {
        fun suppressed(face: Face): Boolean = suppressions.any { s ->
            s.mediaId == face.mediaId &&
                boxIoU(
                    face.left, face.top, face.right, face.bottom,
                    s.left, s.top, s.right, s.bottom
                ) >= LINK_MATCH_IOU
        }
        val usable = faces.filter { it.quality >= MIN_FACE_QUALITY && !suppressed(it) }
        // Suppressed faces ride along with the low-quality faces so apply()
        // forcibly clears any stale personId they may still carry.
        val unusableFaceIds = faces
            .filter { it.quality < MIN_FACE_QUALITY || suppressed(it) }
            .map { it.id }
        val n = usable.size
        if (n == 0) {
            return Result(
                resolved = persons
                    .filter { p -> faces.any { it.personId == p.id } }
                    .map { it.id to Component(emptyList(), FloatArray(0)) },
                fresh = emptyList(),
                unassignedFaceIds = unusableFaceIds
            )
        }
        onProgress(0, n)
        val dim = usable[0].embedding.size
        val personById = persons.associateBy { it.id }
        val current = Array(n) { usable[it].personId?.takeIf { p -> p in personById } }

        // The user's corrections, put on the faces as they are now.
        val pinned = arrayOfNulls<String>(n)
        val excluded = Array<Set<String>>(n) { emptySet() }
        val byMedia = usable.indices.groupBy { usable[it].mediaId }
        for (m in mediaAssertions) if (m.personId in personById) byMedia[m.mediaId]?.forEach { excluded[it] += m.personId }
        val corrected = HashSet<String>()
        for (a in faceAssertions) {
            if (a.personId !in personById) continue
            fun overlap(i: Int) = usable[i].let { boxIoU(it.left, it.top, it.right, it.bottom, a.left, a.top, a.right, a.bottom) }
            val i = byMedia[a.mediaId]?.maxByOrNull(::overlap)?.takeIf { overlap(it) >= LINK_MATCH_IOU } ?: continue
            corrected += a.personId
            if (a.include) pinned[i] = a.personId else excluded[i] += a.personId
        }
        for (i in 0 until n) if (pinned[i] != null && pinned[i] in excluded[i]) pinned[i] = null

        fun sure(i: Int) = sure(usable[i])
        fun single(i: Int) = Group(intArrayOf(i), usable[i].embedding.copyOf(), pinned[i], excluded[i])

        // Fixed points: for each person the user named or corrected, their confirmed faces and the
        // largest set of their faces that belong together. The rest of theirs must earn its place.
        val known = persons.filter { it.curated || it.id in corrected }.map { it.id }.toSet()
        val start = ArrayList<Group>()
        val placed = BooleanArray(n)
        for ((person, theirs) in usable.indices.filter { sure(it) && pinned[it] == null && current[it] in known && current[it] !in excluded[it] }.groupBy { current[it]!! }) {
            val core = join(theirs.map(::single), dim) {}.maxWithOrNull(compareBy<Group> { it.faces.size }.thenByDescending { it.faces.min() }) ?: continue
            core.faces.forEach { placed[it] = true }
            start += Group(core.faces, core.sum, person, core.not)
        }
        for (i in 0 until n) if (!placed[i] && (sure(i) || pinned[i] != null)) { start += single(i); placed[i] = true }

        val groups = join(start, dim) { done -> onProgress(done * n / start.size.coerceAtLeast(1), n) }

        // Faces that were doubtful, one by one, against the groups as they stand.
        val unassigned = ArrayList(unusableFaceIds)
        val extra = HashMap<Group, MutableList<Int>>()
        for (i in 0 until n) if (!placed[i]) {
            var best: Group? = null; var most = ATTACH
            for (g in groups) {
                if (g.faces.size < ATTACH_TO || g.person != null && g.person in excluded[i]) continue
                val like = cosine(usable[i].embedding, g.sum) / g.faces.size
                if (like >= most) { most = like; best = g }
            }
            if (best == null) unassigned += usable[i].id else extra.getOrPut(best) { ArrayList() } += i
        }
        fun component(list: List<Group>): Component {
            val all = list.flatMap { g -> g.faces.toList() + extra[g].orEmpty() }.sorted()
            val sum = FloatArray(dim)
            for (i in all) for (d in 0 until dim) sum[d] += usable[i].embedding[d]
            return Component(all.map { usable[it].id }, l2Normalize(sum))
        }

        // Someone can look like several different groups, for instance as a child and grown up.
        val resolved = groups.filter { it.person != null }.groupBy { it.person!! }.map { (p, list) -> p to component(list) }.toMutableList()

        // The others keep the person most of their faces had, biggest claim first.
        class Claim(val group: Int, val person: String, val faces: Int)
        val (thin, rest) = groups.filter { it.person == null }.partition { it.faces.size == 2 && (cosine(it.sum, it.sum) - 2) / 2 < PAIR }
        thin.forEach { g -> g.faces.forEach { unassigned += usable[it].id } }
        val others = rest.map { component(listOf(it)) }
        val indexOf = HashMap<Long, Int>(n * 2).apply { for (i in 0 until n) put(usable[i].id, i) }
        val claims = others.flatMapIndexed { g, c ->
            val members = c.faceIds.map(indexOf::getValue)
            members.mapNotNull { current[it] }.filter { it !in known }.groupingBy { it }.eachCount()
                .filter { (p, _) -> members.none { p in excluded[it] } }.map { (p, count) -> Claim(g, p, count) }
        }.sortedWith(compareByDescending<Claim> { it.faces }.thenBy { others[it.group].faceIds[0] }.thenBy { it.person })
        val owner = arrayOfNulls<String>(others.size)
        val taken = HashSet<String>()
        for (c in claims) if (owner[c.group] == null && taken.add(c.person)) owner[c.group] = c.person
        others.forEachIndexed { g, c -> owner[g]?.let { resolved += it to c } }
        return Result(resolved, others.filterIndexed { g, _ -> owner[g] == null }, unassigned)
    }

    /** Some faces, the [sum] of their vectors, whose they are if that is known, and who they are not. */
    private class Group(val faces: IntArray, val sum: FloatArray, val person: String?, val not: Set<String>)

    /**
     * Joins the closest groups until none are alike enough. The average likeness of two groups is
     * the product of their sums over the number of pairs, so no list of pairs is kept. Follows
     * each group to its closest neighbour until two are each other's closest, which gives the same
     * answer as always searching for the closest two of all. A group with no neighbour close enough
     * is finished: joining others can only bring their average down.
     */
    private fun join(start: List<Group>, dim: Int, onDone: (Int) -> Unit): List<Group> {
        val live = start.toMutableList<Group?>()
        var order = live.indices.toList().toIntArray(); var count = order.size
        val finished = ArrayList<Group>()
        val chain = ArrayList<Int>()
        var first = 0
        while (true) {
            if (chain.isEmpty()) {
                while (first < live.size && live[first] == null) first++
                if (first == live.size) return finished
                chain += first
            }
            val at = chain.last(); val a = live[at]!!
            val back = if (chain.size > 1) chain[chain.size - 2] else -1
            var near = -1; var most = -1f
            var kept = 0
            for (k in 0 until count) {
                val j = order[k]; val b = live[j] ?: continue
                order[kept++] = j
                if (j == at || a.person != null && (b.person != null && b.person != a.person || a.person in b.not) || b.person != null && b.person in a.not) continue
                var like = 0f
                val x = a.sum; val y = b.sum
                for (d in 0 until dim) like += x[d] * y[d]
                like /= a.faces.size.toFloat() * b.faces.size
                if (like < JOIN) continue
                // On a tie the one just come from wins, so the search cannot go round in circles.
                if (like > most || like == most && j == back) { most = like; near = j }
            }
            count = kept
            if (near < 0) {
                finished += a; live[at] = null; chain.removeAt(chain.size - 1); onDone(start.size - count)
            } else if (near == back) {
                val b = live[near]!!
                chain.removeAt(chain.size - 1); chain.removeAt(chain.size - 1)
                live[at] = null
                live[near] = Group(a.faces + b.faces, FloatArray(dim) { a.sum[it] + b.sum[it] }, a.person ?: b.person, a.not + b.not)
                onDone(start.size - count)
            } else chain += near
        }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return -1f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    fun l2Normalize(v: FloatArray): FloatArray {
        var sum = 0f
        for (x in v) sum += x * x
        val norm = sqrt(sum).coerceAtLeast(1e-10f)
        return FloatArray(v.size) { v[it] / norm }
    }

    /** Intersection-over-union of two normalized boxes. */
    private fun boxIoU(
        l1: Float, t1: Float, r1: Float, b1: Float,
        l2: Float, t2: Float, r2: Float, b2: Float
    ): Float {
        val ix = maxOf(l1, l2)
        val iy = maxOf(t1, t2)
        val ax = minOf(r1, r2)
        val ay = minOf(b1, b2)
        val inter = (ax - ix).coerceAtLeast(0f) * (ay - iy).coerceAtLeast(0f)
        if (inter <= 0f) return 0f
        val area1 = (r1 - l1).coerceAtLeast(0f) * (b1 - t1).coerceAtLeast(0f)
        val union = area1 + (r2 - l2) * (b2 - t2) - inter
        return if (union <= 0f) 0f else inter / union
    }
}
