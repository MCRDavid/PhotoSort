package uk.daviduk.photosort.engine

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import uk.daviduk.photosort.core.ExplicitScore
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.data.Db

/**
 * Runs both big models every way the phone might, on the same pictures, and writes down how
 * long each took and how far its answers were from the processor's. The owner can copy the
 * result, so it must never hold a path, a name, a date or anything else about a photo.
 * It changes nothing that a scan uses.
 */
class ChipTest(private val store: ModelStore, private val db: Db, private val build: String, private val report: (String) -> Unit) {
    private val lines = ArrayList<String>()

    /** Saved line by line: if the chip's software crashes the app, the last line shows where. */
    private fun note(line: String) { lines += line; db.setSetting(RESULT, lines.joinToString("\n")) }

    fun run() {
        note("PhotoSort $build")
        note("${Build.MANUFACTURER} ${Build.MODEL}, ${Build.SOC_MODEL}, Android ${Build.VERSION.RELEASE}")
        report("opening photos")
        val pictures = ArrayList<Bitmap>(Engines.testPictures())
        val tests = pictures.size
        try {
            for (p in db.photosAcrossScores(PHOTOS)) {
                try { pictures += PhotoReader.decode(File(p.path), SIDE) } catch (_: Exception) {}
            }
            note("${pictures.size - tests} photos and $tests test pictures")
            model("Explicit check", store.explicitForGraphics(), 448, Engines.CLIP_MEAN, Engines.CLIP_STD, pictures, tests, ::explicit)
            model("Similarity", store.file(ModelFiles.SIMILARITY), 224, Engines.HALF, Engines.HALF, pictures, tests, ::similarity)
            note("Finished")
        } finally {
            pictures.forEach { it.recycle() }
        }
    }

    private fun model(
        title: String, file: File, side: Int, mean: FloatArray, std: FloatArray,
        pictures: List<Bitmap>, tests: Int, compare: (List<FloatArray>, List<FloatArray>) -> String,
    ) {
        note("$title${if (title.startsWith("E") && !file.name.contains("gpu")) " (as published)" else ""}")
        lateinit var right: List<FloatArray>
        for (threads in listOf(4, 2, 6)) {
            report("$title, processor with $threads threads")
            ImageModel(file, side, Accelerator.CPU, threads = threads).use { m ->
                m.run(pictures[0], mean, std)
                if (threads == 4) {
                    val t = SystemClock.elapsedRealtime()
                    right = pictures.map { m.run(it, mean, std) }
                    note("processor, 4 threads: ${(SystemClock.elapsedRealtime() - t) / pictures.size} ms")
                } else {
                    val t = SystemClock.elapsedRealtime()
                    repeat(4) { m.run(pictures[it % pictures.size], mean, std) }
                    note("processor, $threads threads: ${(SystemClock.elapsedRealtime() - t) / 4} ms")
                }
            }
        }
        for (way in Engines.WAYS) {
            report("$title, graphics chip, ${way.title}")
            note("${way.title}: started")
            val line = attempt(way, file, side, mean, std, pictures, tests, right, compare)
            lines.removeAt(lines.size - 1)
            note("${way.title}: $line")
        }
    }

    /** One graphics thread for each try, because some drivers insist on a single thread. */
    private fun attempt(
        way: Way, file: File, side: Int, mean: FloatArray, std: FloatArray,
        pictures: List<Bitmap>, tests: Int, right: List<FloatArray>, compare: (List<FloatArray>, List<FloatArray>) -> String,
    ): String {
        val thread = Executors.newSingleThreadExecutor()
        try {
            return thread.submit(Callable {
                val t0 = SystemClock.elapsedRealtime()
                ImageModel(file, side, *way.chips, precision = way.precision).use { m ->
                    m.run(pictures[0], mean, std)
                    val t1 = SystemClock.elapsedRealtime()
                    val got = pictures.map { m.run(it, mean, std) }
                    val ms = (SystemClock.elapsedRealtime() - t1) / pictures.size
                    val tried = compare(got.take(tests), right.take(tests))
                    val real = if (pictures.size > tests) "; photos ${compare(got.drop(tests), right.drop(tests))}" else ""
                    "$ms ms, ready in ${t1 - t0} ms; test pictures $tried$real"
                }
            }).get()
        } catch (e: ExecutionException) {
            val why = e.cause ?: e
            return "failed, " + (why.message ?: why.javaClass.simpleName).lineSequence().first().substringAfterLast("ERROR: ").take(120)
        } finally {
            thread.shutdown()
        }
    }

    private fun explicit(got: List<FloatArray>, right: List<FloatArray>): String {
        val pairs = got.map { it[2] + it[3] }.zip(right.map { it[2] + it[3] })
        val usable = pairs.filter { it.first.isFinite() }
        val worst = usable.sortedByDescending { (a, b) -> ExplicitScore.gap(a, b) }.take(3)
        return "${pairs.count { (a, b) -> ExplicitScore.agree(a, b) }} of ${pairs.size} agree" +
            (if (usable.size < pairs.size) ", ${pairs.size - usable.size} unusable" else "") +
            worst.joinToString(prefix = ", furthest ") { (a, b) -> "%.3f for %.3f".format(a, b) }
    }

    private fun similarity(got: List<FloatArray>, right: List<FloatArray>): String {
        val alike = got.zip(right) { a, b -> if (a.all { it.isFinite() }) Engines.likeness(a, b) else 0f }
        return "${alike.count { it >= 0.99f }} of ${alike.size} agree, least alike %.4f".format(alike.min())
    }

    companion object {
        const val RESULT = "chip_test"
        const val PHOTOS = 30
        private const val SIDE = 896
    }
}
