package uk.daviduk.photosort.core

/**
 * Works out the time left from how fast things went lately, so it follows the phone as it slows
 * down in the background or speeds up again.
 */
class Pace(private val now: () -> Long) {
    private class Mark(val at: Long, val done: Float)
    private val marks = ArrayDeque<Mark>()

    /** Milliseconds for one item lately, or null while it is too early to say. */
    var each: Float? = null
        private set

    fun start(done: Float = 0f) {
        marks.clear(); each = null
        marks += Mark(now(), done)
    }

    /** Call as work is done. Gives the milliseconds left, or null while it is too early to say. */
    fun left(done: Float, total: Float): Long? {
        val t = now()
        // Marks half a second apart, so a stage with thousands of quick steps stays cheap.
        if (marks.size < 2 || t - marks[marks.size - 2].at >= GAP_MS) marks += Mark(t, done)
        else marks[marks.size - 1] = Mark(t, done)
        while (marks.size > 2 && t - marks[1].at > WINDOW_MS) marks.removeFirst()
        val first = marks.first()
        if (t - first.at < EARLY_MS || done <= first.done) return null
        val pace = (t - first.at) / (done - first.done)
        each = pace
        return (pace * (total - done).coerceAtLeast(0f)).toLong()
    }

    companion object {
        private const val GAP_MS = 500L
        private const val EARLY_MS = 2_000L
        private const val WINDOW_MS = 60_000L

        fun words(left: Long): String {
            val minutes = (left + 30_000) / 60_000
            return when {
                minutes < 1 -> "less than a minute left"
                minutes == 1L -> "about 1 minute left"
                minutes < 120 -> "about $minutes minutes left"
                else -> "about ${(minutes + 30) / 60} hours left"
            }
        }
    }
}
