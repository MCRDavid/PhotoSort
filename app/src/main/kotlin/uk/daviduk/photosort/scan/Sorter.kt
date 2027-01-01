package uk.daviduk.photosort.scan

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import uk.daviduk.photosort.core.Example
import uk.daviduk.photosort.core.FaceClusterer
import uk.daviduk.photosort.core.FolderInfo
import uk.daviduk.photosort.core.FolderMatcher
import uk.daviduk.photosort.core.Match
import uk.daviduk.photosort.core.PhotoClusterer
import uk.daviduk.photosort.core.PhotoFacts
import uk.daviduk.photosort.core.MovePlanner
import uk.daviduk.photosort.core.Places
import uk.daviduk.photosort.core.Rejection
import uk.daviduk.photosort.core.SelfTest
import uk.daviduk.photosort.core.Subjects
import uk.daviduk.photosort.core.Vectors
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Review
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.data.Settings

/** Tells the scan how far a stage has got: its name, how many are done, and out of how many. */
typealias Step = (stage: String, done: Float, total: Int) -> Unit

/** Turns stored model results into suggestions and proposed groups. Uses no models itself. */
class Sorter(private val db: Db, private val settings: Settings, places: () -> Places, subjects: () -> Subjects) {
    private val places by lazy(places)
    private val subjects by lazy(subjects)

    private class Known(val matcher: FolderMatcher, val vectors: Map<Long, FloatArray>)

    private fun known(people: Map<Long, Set<Long>>): Known {
        val folders = db.folders()
        val used = folders.filter { it.role == Role.LEARN || it.role == Role.PRIVATE }
        val vectors = HashMap<Long, FloatArray>()
        val examples = ArrayList<Example>()
        for (f in used) {
            val photos = db.photosIn(f.id).associateBy { it.id }
            for ((id, v) in db.vectors(f.id)) {
                val p = photos[id] ?: continue
                vectors[id] = v
                examples += Example(f.id, facts(p, v, if (f.role == Role.PRIVATE) emptySet() else people[id].orEmpty()))
            }
        }
        // Corrections count as examples straight away, before the photo is moved.
        val usedIds = used.map { it.id }.toSet()
        for (f in folders.filter { it.role == Role.SORT }) {
            val sortVectors = db.vectors(f.id).toMap()
            vectors += sortVectors
            db.photosIn(f.id).filter { it.chosen in usedIds }.forEach { p ->
                sortVectors[p.id]?.let { examples += Example(p.chosen!!, facts(p, it, people[p.id].orEmpty())) }
            }
        }
        val matcher = FolderMatcher(
            used.map { FolderInfo(it.id, it.role == Role.PRIVATE) }, examples,
            db.rejections().map { Rejection(it.first, it.third) },
            db.setting("weights")?.split(",")?.mapNotNull { it.toDoubleOrNull() }?.toDoubleArray()
                ?.takeIf { it.size == FolderMatcher.DEFAULT_WEIGHTS.size } ?: FolderMatcher.DEFAULT_WEIGHTS.copyOf(),
        )
        return Known(matcher, vectors)
    }

    private fun facts(p: Photo, v: FloatArray, people: Set<Long>) = PhotoFacts(p.id, v, p.takenAt, p.lat, p.lon, people)

    /** A test for "this photo looks like one of the private folders", by similarity only. */
    fun privateLook(): (Photo) -> Boolean {
        val known = known(emptyMap())
        val strong = settings.strongMatch
        return { p -> db.vector(p.id)?.let { looksPrivate(known.matcher, facts(p, it, emptySet()), strong) } ?: false }
    }

    private fun looksPrivate(matcher: FolderMatcher, facts: PhotoFacts, strong: Float): Boolean {
        if (!matcher.hasPrivate) return false
        val best = matcher.match(facts, context = false).firstOrNull() ?: return false
        return matcher.isPrivate(best.folderId) && best.confidence >= strong
    }

    /** Works out every suggestion and group again. Keeps approvals and the user's own edits. */
    fun refresh(train: Boolean = false, step: Step = { _, _, _ -> }) {
        val people = db.namedPeople()
        val names = db.people().filter { it.name != null }.associate { it.id to it.name!! }
        val known = known(people)
        if (train) {
            val result = known.matcher.train(strong = settings.strongMatch) { n, all -> step("Testing suggestions on your folders", n.toFloat(), all) }
            db.setSetting("weights", known.matcher.weights.joinToString(","))
            db.setSetting("self_test", "${result.tested},${result.right},${result.strong},${result.strongRight}")
        }
        val limit = settings.explicitLimit
        val strong = settings.strongMatch
        val folders = db.folders().associateBy { it.id }
        // Worked out first and saved at the end in one short step, because nothing else can be saved
        // meanwhile. With thousands of photos this takes minutes.
        val keepGroups = db.groups().filter { it.edited }.associateBy { it.id }
        val ungroupable = db.ungroupable()
        val plans = ArrayList<Plan>()
        val loose = ArrayList<Plan>(); val privateLoose = ArrayList<Plan>()
        var done = 0
        for (f in folders.values) {
            for (p in db.photosIn(f.id)) {
                step("Working out suggestions", (done++).toFloat(), known.vectors.size)
                val v = known.vectors[p.id]
                if (f.role != Role.SORT || v == null) {
                    if (p.queue != Queue.NONE && f.role != Role.SORT) plans += Plan(p, Queue.NONE)
                    continue
                }
                if (p.review == Review.APPROVED) continue
                val plain = facts(p, v, emptySet())
                val isPrivate = p.privacy ?: ((p.explicit ?: 1f) >= limit || looksPrivate(known.matcher, plain, strong))
                val matches = if (isPrivate) {
                    // Similarity only, and private folders only: no faces, names or places.
                    known.matcher.match(plain, context = false) { it.isPrivate }
                } else {
                    known.matcher.match(facts(p, v, people[p.id].orEmpty()), context = true) { !it.isPrivate }
                }
                val best = matches.firstOrNull()?.takeIf { it.confidence >= strong }
                val group = p.groupId?.let(keepGroups::get)?.takeIf { it.isPrivate == isPrivate }
                val plan = Plan(p, Queue.UNMATCHED, group?.id)
                if (best != null) {
                    plan.suggested = best.folderId; plan.confidence = best.confidence
                    plan.reason = reason(best, p, isPrivate, folders.getValue(best.folderId).path.substringAfterLast('/'), names)
                }
                val free = p.id !in ungroupable && p.review == Review.OPEN
                plan.queue = when {
                    isPrivate -> Queue.PRIVATE
                    group != null -> Queue.GROUPED
                    best != null || p.chosen != null -> Queue.SUGGESTED
                    else -> Queue.UNMATCHED
                }
                if (plan.queue == Queue.UNMATCHED && free) loose += plan
                if (isPrivate && best == null && group == null && free && p.chosen == null) privateLoose += plan
                plans += plan
            }
        }
        val used = keepGroups.values.map { it.name }.toHashSet()
        val groups = group(loose, known.vectors, isPrivate = false, people, names, used) { step("Making groups", it * loose.size, loose.size) } +
            group(privateLoose, known.vectors, isPrivate = true, emptyMap(), emptyMap(), used) { step("Making private groups", it * privateLoose.size, privateLoose.size) }

        db.inTransaction {
            // A photo the user changed in the meantime keeps their change. That change also asks
            // for another go, which starts from what is saved now.
            val now = HashMap<Long, Photo>()
            folders.keys.forEach { id -> db.photosIn(id).associateByTo(now) { it.id } }
            val open = plans.filter { now[it.photo.id] == it.photo }
            val kept = db.groups().filter { it.edited }.map { it.id }.toSet()
            db.clearAutomaticGroups()
            for (plan in open) {
                val p = plan.photo
                if (p.queue != plan.queue || p.suggested != plan.suggested || p.confidence != plan.confidence || p.reason != plan.reason) {
                    db.saveSuggestion(p.id, plan.queue, plan.suggested, plan.confidence, plan.reason)
                }
                if (p.groupId != null && p.groupId in kept && plan.groupId == null && plan.queue != Queue.NONE) db.setGroup(listOf(p.id), null)
            }
            val ids = open.mapTo(HashSet()) { it.photo.id }
            for ((name, isPrivate, members) in groups) {
                val still = members.map { it.photo.id }.filter { it in ids }
                if (still.isNotEmpty()) db.addGroup(name, isPrivate, edited = false, still)
            }
        }
        db.dropPrivateFaces(limit)
        db.removeEmptyPeople()
    }

    /** What to save for one photo, and how it was when this was worked out. */
    private class Plan(val photo: Photo, var queue: Queue, val groupId: Long? = null) {
        var suggested: Long? = null
        var confidence = 0f
        var reason = ""
    }

    private fun group(
        plans: List<Plan>, vectors: Map<Long, FloatArray>, isPrivate: Boolean, people: Map<Long, Set<Long>>,
        names: Map<Long, String>, used: MutableSet<String>, onProgress: (Float) -> Unit,
    ): List<Triple<String, Boolean, List<Plan>>> {
        val ordered = plans.sortedWith(compareBy({ it.photo.takenAt ?: Long.MAX_VALUE }, { it.photo.path }))
        val clusters = PhotoClusterer.cluster(ordered.map { vectors.getValue(it.photo.id) }, settings.groupSimilarity, onProgress)
        return clusters.filter { it.size >= MIN_GROUP }.mapIndexed { n, c ->
            val members = c.map { ordered[it] }
            val photos = members.map { it.photo }
            val name = if (isPrivate) "Private group ${n + 1}" else hints(photos, photos.map { vectors.getValue(it.id) }, people, names).full ?: "New group ${n + 1}"
            if (!isPrivate) members.forEach { it.queue = Queue.GROUPED }
            Triple(unusedName(name, used), isPrivate, members)
        }
    }

    private fun unusedName(name: String, used: MutableSet<String>): String {
        var n = 1
        while (true) { val s = if (n == 1) name else "$name ($n)"; if (used.add(s)) return s; n++ }
    }

    /** What most of the photos share: a person or subject, a place and a month. */
    private class Hints(val who: String?, val what: String?, val where: String?, val whenText: String?) {
        val full = listOfNotNull(who ?: what, where, whenText).takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    private fun hints(photos: List<Photo>, vectors: List<FloatArray>, people: Map<Long, Set<Long>>, names: Map<Long, String>): Hints {
        val most = photos.size * 0.6
        val who = photos.flatMap { people[it.id].orEmpty() }.groupingBy { it }.eachCount()
            .filter { it.value >= most }.keys.mapNotNull(names::get).sorted().take(2).joinToString(" and ").ifEmpty { null }
        val where = photos.mapNotNull(::placeName).groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= most }?.key?.substringBefore(',')
        val dates = photos.mapNotNull { it.takenAt }.sorted()
        val whenText = if (dates.isNotEmpty() && dates.size >= most && dates.last() - dates.first() < 32L * 86_400_000) month(dates[dates.size / 2]) else null
        return Hints(who, subjects.clear(vectors), where, whenText)
    }

    /** Names to offer for a group or folder, best first. None for private photos. */
    fun nameIdeas(photos: List<Photo>): List<String> {
        if (photos.isEmpty() || photos.any { it.queue == Queue.PRIVATE }) return emptyList()
        // A sample is enough to name a large set, and keeps this quick.
        val some = if (photos.size <= 60) photos else List(60) { photos[it * photos.size / 60] }
        val vectors = some.mapNotNull { db.vector(it.id) }
        val h = hints(some, vectors, db.namedPeople(), db.people().filter { it.name != null }.associate { it.id to it.name!! })
        val subject = subjects.ideas(vectors)
        // The place and month are known, so they come before the less likely subjects.
        val whereWhen = listOfNotNull(h.where, h.whenText).takeIf { it.size == 2 }?.joinToString(", ")
        return (listOfNotNull(h.full, h.who, subject.firstOrNull(), h.where, whereWhen, h.whenText) + subject.drop(1))
            .distinct().filter { MovePlanner.folderNameProblem(it) == null }.take(7)
    }

    /** [candidates] in order of likeness to [group], most alike first. */
    fun byLikeness(candidates: List<Photo>, group: List<Photo>): List<Photo> {
        val inGroup = group.mapNotNull { db.vector(it.id) }
        if (inGroup.isEmpty()) return candidates
        val centre = FloatArray(inGroup[0].size)
        inGroup.forEach { Vectors.addTo(centre, it) }
        val vectors = candidates.map { it.folderId }.distinct().flatMap(db::vectors).toMap()
        return candidates.sortedByDescending { p -> vectors[p.id]?.let { Vectors.dot(it, centre) } ?: -Float.MAX_VALUE }
    }

    /** Other people in order of how alike their faces are to [personId]'s. */
    fun peopleByLikeness(personId: Long): List<Pair<Long, Float>> {
        val centres = db.faces().filter { it.personId != null }.groupBy { it.personId!! }.mapValues { (_, f) ->
            FloatArray(f[0].vector.size).also { c -> f.forEach { Vectors.addTo(c, it.vector) } }.let(Vectors::normalise)
        }
        val mine = centres[personId] ?: return emptyList()
        return centres.filterKeys { it != personId }.map { it.key to Vectors.dot(it.value, mine) }.sortedByDescending { it.second }
    }

    private fun month(time: Long) = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK).format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    fun placeName(p: Photo): String? {
        val place = places.nearest(p.lat ?: return null, p.lon ?: return null) ?: return null
        return "${place.name}, ${Locale.Builder().setRegion(place.country).build().getDisplayCountry(Locale.UK)}"
    }

    private fun reason(m: Match, p: Photo, isPrivate: Boolean, folder: String, names: Map<Long, String>): String {
        val e = m.evidence
        val parts = ArrayList<String>()
        parts += when {
            e.knn >= 0.88f -> "Very like photos already in $folder"
            e.knn - e.average > 0.12f -> "Like a few of the photos in $folder"
            else -> "Like photos in $folder"
        }
        if (!isPrivate) {
            val who = e.peopleShared.mapNotNull(names::get).sorted()
            if (who.isNotEmpty()) parts += "includes " + who.joinToString(" and ")
            if (e.nearbyPhotos > 0) parts += "taken near ${placeName(p) ?: "the same place"}, like ${e.nearbyPhotos} there"
            if (e.sameTimePhotos > 0) parts += "same day as ${e.sameTimePhotos} there"
        }
        return parts.joinToString("; ")
    }

    /** Groups all faces into people again, keeping names and the user's corrections. Returns counts for the report. */
    fun regroupPeople(step: Step = { _, _, _ -> }): String {
        val people = db.people()
        val ids = people.map { it.id }.toSet()
        val faces = db.faces().map {
            FaceClusterer.Face(it.id, it.photoId, it.vector, it.left, it.top, it.right, it.bottom, it.confidence, it.personId?.takeIf { p -> p in ids }?.toString())
        }
        val rules = db.faceRules().map { FaceClusterer.FaceAssertion(it.photoId, it.l, it.t, it.r, it.b, it.personId.toString(), it.include) }
        val result = FaceClusterer.cluster(
            faces, people.map { FaceClusterer.PersonSeed(it.id.toString(), it.name != null, it.faces) }, rules, emptyList(),
            onProgress = { n, all -> step("Grouping faces", n.toFloat(), all) },
        )
        val before = faces.associate { it.id to it.personId?.toLong() }
        db.inTransaction {
            // A face the user changed in the meantime is left as they put it.
            val now = db.facePeople()
            val after = HashMap<Long, Long?>()
            result.resolved.forEach { (person, c) -> c.faceIds.forEach { after[it] = person.toLong() } }
            result.fresh.filter { it.faceIds.size >= 2 }.forEach { c ->
                val person = db.addPerson()
                c.faceIds.forEach { after[it] = person }
            }
            for ((id, old) in before) {
                if (id in now && now[id]?.takeIf { it in ids } == old && after[id] != now[id]) db.setFacePerson(id, after[id])
            }
            db.removeEmptyPeople()
        }
        val named = people.filter { it.name != null }.map { it.id.toString() }.toSet()
        val sizes = result.resolved.map { it.second.faceIds.size } + result.fresh.map { it.faceIds.size }.filter { it >= 2 }
        return "Faces: ${faces.size}, clear ${faces.count(FaceClusterer::sure)}, in groups ${sizes.sum()}, groups ${sizes.size}, largest ${sizes.maxOrNull() ?: 0}, " +
            "named people ${named.size} (${result.resolved.count { it.first in named }} with faces), corrections ${rules.size}"
    }

    fun selfTest(): SelfTest? = db.setting("self_test")?.split(",")?.mapNotNull { it.toIntOrNull() }
        ?.takeIf { it.size == 4 && it[0] > 0 }?.let { SelfTest(it[0], it[1], it[2], it[3]) }

    companion object {
        const val MIN_GROUP = 3
    }
}
