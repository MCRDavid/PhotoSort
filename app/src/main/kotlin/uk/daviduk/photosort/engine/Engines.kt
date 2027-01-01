package uk.daviduk.photosort.engine

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import uk.daviduk.photosort.core.ExplicitScore
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.core.Vectors
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Face
import uk.daviduk.photosort.data.Settings

/** Turns a photo into a list of numbers. */
internal interface Runner : AutoCloseable {
    fun run(photo: Bitmap, mean: FloatArray, std: FloatArray): FloatArray
}

/**
 * The one connection to the graphics chip, and the one thread that uses it. Both last as long as
 * the app does. Each model used to open its own and close it when a scan ended, and on an S23 Ultra
 * the chip's driver crashed the app while closing one (clReleaseContext, 31 December 2026). Closing
 * a model still gives back the model's own memory.
 */
internal object Graphics {
    val thread: ExecutorService = Executors.newSingleThreadExecutor { work -> Thread(work, "graphics").apply { isDaemon = true } }
    /** Opened by the first model that needs it, on [thread]. */
    val connection: Environment by lazy { Environment.create() }
}

/** One LiteRT model with one image in and one list of numbers out. */
internal class ImageModel(
    file: File, private val side: Int, vararg accelerators: Accelerator,
    precision: CompiledModel.GpuOptions.Precision = CompiledModel.GpuOptions.Precision.DEFAULT,
    threads: Int = THREADS,
) : Runner {
    private val model: CompiledModel
    private val input: List<TensorBuffer>
    private val output: List<TensorBuffer>
    private val pixels = IntArray(side * side)
    private val values = FloatArray(3 * side * side)

    init {
        val options = CompiledModel.Options(*accelerators)
        if (Accelerator.CPU in accelerators) options.cpuOptions = CompiledModel.CpuOptions(threads)
        if (Accelerator.GPU in accelerators) options.gpuOptions = CompiledModel.GpuOptions(precision = precision)
        // On the processor a model keeps to itself, and closing everything is safe.
        model = CompiledModel.create(file.path, options, if (Accelerator.GPU in accelerators) Graphics.connection else null)
        input = model.createInputBuffers()
        output = model.createOutputBuffers()
    }

    /** Squashes the whole photo to a square, as both models were trained to expect. */
    override fun run(photo: Bitmap, mean: FloatArray, std: FloatArray): FloatArray {
        val square = shrink(photo, side)
        square.getPixels(pixels, 0, side, 0, 0, side, side)
        if (square !== photo) square.recycle()
        val plane = side * side
        for (i in 0 until plane) {
            val p = pixels[i]
            values[i] = ((p shr 16 and 255) / 255f - mean[0]) / std[0]
            values[plane + i] = ((p shr 8 and 255) / 255f - mean[1]) / std[1]
            values[2 * plane + i] = ((p and 255) / 255f - mean[2]) / std[2]
        }
        input[0].writeFloat(values)
        model.run(input, output)
        return output[0].readFloat()
    }

    /** Halves until close, then scales: a single big step would skip pixels. */
    private fun shrink(photo: Bitmap, side: Int): Bitmap {
        var current = photo
        while (current.width > side * 2 || current.height > side * 2) {
            val next = Bitmap.createScaledBitmap(
                current,
                if (current.width > side * 2) current.width / 2 else current.width,
                if (current.height > side * 2) current.height / 2 else current.height,
                true,
            )
            if (current !== photo) current.recycle()
            current = next
        }
        val done = Bitmap.createScaledBitmap(current, side, side, true)
        if (current !== photo && current !== done) current.recycle()
        return done
    }

    override fun close() {
        input.forEach { it.close() }
        output.forEach { it.close() }
        model.close()
    }

    companion object {
        /** The S23 Ultra has five fast cores. Four keeps the phone usable. */
        val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}

/**
 * A model that uses the graphics chip when that is safe. Some phones run a model there without
 * an error but get the numbers wrong, so the processor marks its work: on test pictures, on the
 * first real photos of every scan, on one in [EVERY] after that, and whenever [unsure] says so.
 * One answer that [same] calls wrong and that way of using the chip is never used again: the next, more exact way
 * gets its turn, and after the last one the processor does everything.
 */
/** A way of using the graphics chip. */
internal class Way(val title: String, val precision: CompiledModel.GpuOptions.Precision, vararg val chips: Accelerator)

internal class FastModel(
    name: String, private val db: Db,
    /** Opens the model one [Way], or on the processor for null. */
    private val open: (Way?) -> Runner,
    private val graphics: ExecutorService,
    private val mean: FloatArray, private val std: FloatArray,
    private val same: (FloatArray, FloatArray) -> Boolean,
    /** Two answers in a few words, for Settings. */
    private val brief: (FloatArray, FloatArray) -> String,
    private val unsure: (FloatArray) -> Boolean = { false },
    /** Called when a way is found wrong after some of its answers were used without a check. */
    private val onDoubt: () -> Unit = {},
) : AutoCloseable {
    private val cpu = lazy { open(null) }
    // Set by the scan and read by the graphics thread.
    @Volatile private var gpu: Runner? = null
    private var runs = 0
    /** Photos in a row that must match before any answer is used without a check. */
    private var proof = UNPROVEN
    private var unchecked = false
    private val key = "gpu7_$name"
    @Volatile private var way: Way? = null
    val on get() = if (gpu != null) "GPU" else "CPU"
    /** How many photos have been worked out twice so far, and how many must be before the chip is trusted. */
    val proving get() = if (gpu != null && runs < proof) runs to proof else null
    /** Work so far: on the chip, and on the processor to check the chip. */
    var chipRuns = 0; private set
    var chipMs = 0L; private set
    var checks = 0; private set
    var checkMs = 0L; private set

    init { start() }

    private fun slow(photo: Bitmap) = cpu.value.run(photo, mean, std)

    /** Everything for the graphics chip happens on one thread, which some drivers insist on. */
    private fun <T> onGraphics(work: () -> T): T = try {
        graphics.submit(Callable { work() }).get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }

    private fun start() {
        val before = db.setting(key).orEmpty()
        if (before == "no") return
        // A try that never finished probably crashed the app. Give up after three.
        val tries = before.removePrefix("try ").toIntOrNull() ?: 0
        if (tries >= 3) return giveUp("it stopped the app")
        db.setSetting(key, "try ${tries + 1}")
        val problems = ArrayList<String>()
        val pictures = PICTURES.map(::testPicture)
        val right = pictures.map(::slow)
        val slowMs = quickest { slow(pictures[0]) }
        for (way in WAYS) {
            val ruledOut = db.setting("${key}_out_${way.title}")
            if (!ruledOut.isNullOrEmpty()) { problems += "${way.title}: $ruledOut"; continue }
            var model: Runner? = null
            val problem = try {
                model = onGraphics { open(way) }
                val loaded = model
                if (!pictures.indices.all { same(onGraphics { loaded.run(pictures[it], mean, std) }, right[it]) }) {
                    "wrong answers".also { db.setSetting("${key}_out_${way.title}", it) }
                }
                else {
                    val ms = quickest { onGraphics { loaded.run(pictures[0], mean, std) } }
                    if (ms < slowMs) {
                        this.way = way
                        // Trust belongs to the way that earned it, not to the chip.
                        proof = if (db.setting("${key}_proven") == way.title) PROVEN else UNPROVEN
                        gpu = loaded
                        db.setSetting("${key}_way", "${way.title}, $ms ms against $slowMs")
                        return
                    }
                    "$ms ms against $slowMs"
                }
            } catch (e: Throwable) {
                "failed, " + (e.message ?: e.javaClass.simpleName).lineSequence().first().substringAfterLast("ERROR: ").take(80)
            }
            problems += "${way.title}: $problem"
            model?.let { m -> try { onGraphics { m.close() } } catch (_: Throwable) {} }
        }
        giveUp(problems.joinToString("; "))
    }

    /** The best of three, because the first run also sets things up. */
    private fun quickest(work: () -> Unit): Long = (1..3).minOf {
        val t = SystemClock.elapsedRealtime(); work(); SystemClock.elapsedRealtime() - t
    }

    private fun giveUp(why: String) {
        db.setSetting(key, "no")
        db.setSetting("${key}_why", why)
        dropGpu()
    }

    /** The graphics chip's answer, still to be checked by [settle]. No [values] means it failed. */
    class Fast(val values: FloatArray?, val way: Way?, val ms: Long)

    /** Only ever called on the graphics thread. Null when the chip is not in use. */
    fun fast(photo: Bitmap): Fast? {
        val model = gpu ?: return null
        val by = way
        val t = SystemClock.elapsedRealtime()
        val values = try { model.run(photo, mean, std) } catch (e: Throwable) { null }
        return Fast(values, by, SystemClock.elapsedRealtime() - t)
    }

    /** The answer to use, given what the graphics chip said earlier, if anything. */
    fun settle(photo: Bitmap, early: Fast?): FloatArray {
        // An early answer may come from a way that has since been ruled out. Ask again.
        val fast = early?.takeIf { gpu != null && it.way === way }
            ?: onGraphics { fast(photo) }
            ?: return slow(photo)
        if (fast.values == null) {
            giveUp("it stopped part way")
            return slow(photo)
        }
        runs++
        chipRuns++; chipMs += fast.ms
        if (runs == PROVEN) db.setSetting(key, "yes")
        if (runs > proof && runs % EVERY != 0 && fast.values.all { it.isFinite() } && !unsure(fast.values)) {
            unchecked = true
            return fast.values
        }
        val t = SystemClock.elapsedRealtime()
        val sure = slow(photo)
        checks++; checkMs += SystemClock.elapsedRealtime() - t
        if (!same(fast.values, sure)) tryNextWay("wrong on a photo, ${brief(fast.values, sure)}")
        else if (runs == UNPROVEN) way?.let { db.setSetting("${key}_proven", it.title) }
        return sure
    }

    /** Waits for any photo the graphics thread is working on, then lets go of the model. */
    private fun dropGpu() {
        val old = gpu
        gpu = null
        old?.let { m -> try { onGraphics { m.close() } } catch (_: Throwable) {} }
    }

    private fun tryNextWay(why: String) {
        way?.let { db.setSetting("${key}_out_${it.title}", why) }
        dropGpu()
        runs = 0
        if (unchecked) onDoubt()
        unchecked = false
        // Not a failed try, because the app did not crash.
        db.setSetting(key, "yes")
        start()
    }

    override fun close() {
        // A short scan that ended normally is not a crash.
        if (gpu != null) db.setSetting(key, "yes")
        dropGpu()
        if (cpu.isInitialized()) cpu.value.close()
    }

    companion object {
        // Quickest first. The last lets the processor do the parts the graphics chip cannot.
        val WAYS = listOf(
            Way("normal", CompiledModel.GpuOptions.Precision.DEFAULT, Accelerator.GPU),
            Way("balanced", CompiledModel.GpuOptions.Precision.FP16_WITH_FP32_ACCUM, Accelerator.GPU),
            Way("precise", CompiledModel.GpuOptions.Precision.FP32, Accelerator.GPU),
            Way("shared", CompiledModel.GpuOptions.Precision.FP32, Accelerator.GPU, Accelerator.CPU),
        )
        private const val PROVEN = 10
        private const val UNPROVEN = 30
        private const val EVERY = 50
        val PICTURES = 1..3

        fun testPicture(n: Int): Bitmap {
            val px = IntArray(448 * 448) { i ->
                val x = i % 448 / 2; val y = i / 448 / 2
                val c = if ((x / (28 * n) + y / 28) % 2 == 0) x else 255 - y
                (0xFF shl 24) or (c shl 16) or ((y * n and 255) shl 8) or ((x * y / n) and 255)
            }
            return Bitmap.createBitmap(px, 448, 448, Bitmap.Config.ARGB_8888)
        }
    }
}

/**
 * All four models. Not thread safe: use from one thread and [close] when done.
 * Runs entirely on the phone.
 */
class Engines(store: ModelStore, db: Db) : AutoCloseable {
    private val graphics = Graphics.thread
    private val limit = Settings(db).explicitLimit
    private val explicit = FastModel(
        "explicit", db, opener(store.explicitForGraphics(), 448), graphics, CLIP_MEAN, CLIP_STD,
        same = { a, b -> a.size == 4 && b.size == 4 && ExplicitScore.holds(limit, a[2] + a[3], b[2] + b[3]) },
        brief = { a, b -> "%.3f against %.3f".format(a[2] + a[3], b[2] + b[3]) },
        // Only a clear yes or no is taken from the graphics chip.
        unsure = { it.size != 4 || ExplicitScore.near(limit, it[2] + it[3]) },
        onDoubt = { db.setSetting(RECHECK, "needed") },
    )
    private val similarity = FastModel(
        "similarity", db, opener(store.file(ModelFiles.SIMILARITY), 224), graphics, HALF, HALF,
        same = { a, b -> a.size == b.size && a.all { it.isFinite() } && Vectors.dot(Vectors.normalise(a.copyOf()), Vectors.normalise(b.copyOf())) >= 0.99f },
        brief = { a, b -> "likeness %.3f".format(likeness(a, b)) },
    )
    /** "GPU" or "CPU", shown with the timings. */
    val explicitOn get() = explicit.on
    val similarityOn get() = similarity.on
    /** While the graphics chip is still proving itself: photos worked out twice so far, and in all. */
    val proving get() = explicit.proving ?: similarity.proving
    /** Answers worked out twice so far. */
    val checks get() = explicit.checks + similarity.checks

    /** For Settings: what the graphics chip took by itself, and how much went on checking it. */
    fun describeWork() = listOf("explicit check" to explicit, "similarity" to similarity).filter { it.second.chipRuns > 0 }.joinToString("\n") { (title, m) ->
        "Graphics chip alone, $title: ${m.chipMs / m.chipRuns} ms" + if (m.checks > 0) ". Checked by the processor ${m.checks} of ${m.chipRuns} times, ${m.checkMs / m.checks} ms each" else ""
    }
    private val finder: FaceDetectorYN
    private val matcher: FaceRecognizerSF

    init {
        check(OpenCVLoader.initLocal()) { "OpenCV did not load" }
        finder = FaceDetectorYN.create(store.file(ModelFiles.FACE_FIND).path, "", Size(320.0, 320.0), 0.8f, 0.3f, 200)
        matcher = FaceRecognizerSF.create(store.file(ModelFiles.FACE_MATCH).path, "")
    }

    class Answer(val explicit: Float, val vector: FloatArray, val explicitMs: Long, val similarityMs: Long)

    /** What the graphics chip said about a photo before its turn came. Not yet checked. */
    class Early internal constructor(internal val explicit: FastModel.Fast?, internal val similarity: FastModel.Fast?)

    /**
     * Puts a photo in the graphics chip's queue, so it is ready by the time the processor has
     * finished the photo before. The photo must not be recycled until this is done.
     */
    fun early(photo: Bitmap): Future<Early> = graphics.submit(Callable { Early(explicit.fast(photo), similarity.fast(photo)) })

    /** The explicit check and similarity. Everything [early] said is checked here. */
    fun look(photo: Bitmap, early: Early = early(photo).get()): Answer {
        val t0 = SystemClock.elapsedRealtime()
        val score = score(explicit.settle(photo, early.explicit))
        val t1 = SystemClock.elapsedRealtime()
        val vector = direction(similarity.settle(photo, early.similarity))
        val t2 = SystemClock.elapsedRealtime()
        return Answer(score, vector, t1 - t0 + (early.explicit?.ms ?: 0), t2 - t1 + (early.similarity?.ms ?: 0))
    }

    /** Chance the photo is explicit: medium + high, from 0 to 1. */
    fun explicitScore(photo: Bitmap): Float {
        return score(explicit.settle(photo, null))
    }

    private fun score(p: FloatArray): Float {
        check(p.size == 4 && p.all { it.isFinite() }) { "The explicit check gave no usable answer" }
        return (p[2] + p[3]).coerceIn(0f, 1f)
    }

    fun embed(photo: Bitmap): FloatArray {
        return direction(similarity.settle(photo, null))
    }

    private fun direction(v: FloatArray): FloatArray {
        check(v.all { it.isFinite() }) { "The similarity model gave no usable answer" }
        return Vectors.normalise(v)
    }

    /** Finds faces and measures each one. Never call this for a flagged or private photo. */
    fun faces(photoId: Long, photo: Bitmap): List<Face> {
        val rgba = Mat(); val bgr = Mat(); val found = Mat()
        try {
            Utils.bitmapToMat(photo, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            finder.setInputSize(Size(bgr.cols().toDouble(), bgr.rows().toDouble()))
            finder.detect(bgr, found)
            val w = bgr.cols().toFloat(); val h = bgr.rows().toFloat()
            return (0 until found.rows()).mapNotNull { i ->
                val row = found.row(i)
                val f = FloatArray(15).also { row.get(0, 0, it) }
                // Faces under about 24 pixels are too small to recognise reliably.
                if (minOf(f[2], f[3]) < 24) { row.release(); return@mapNotNull null }
                val crop = Mat(); val feature = Mat()
                try {
                    matcher.alignCrop(bgr, row, crop)
                    matcher.feature(crop, feature)
                    check(feature.type() == CvType.CV_32F)
                    val v = FloatArray(feature.total().toInt()).also { feature.get(0, 0, it) }
                    if (v.any { !it.isFinite() }) null else Face(
                        0, photoId, Vectors.normalise(v),
                        (f[0] / w).coerceIn(0f, 1f), (f[1] / h).coerceIn(0f, 1f),
                        ((f[0] + f[2]) / w).coerceIn(0f, 1f), ((f[1] + f[3]) / h).coerceIn(0f, 1f), f[14], null,
                    )
                } finally {
                    crop.release(); feature.release(); row.release()
                }
            }
        } finally {
            rgba.release(); bgr.release(); found.release()
        }
    }

    override fun close() {
        explicit.close()
        similarity.close()
    }

    companion object {
        /** Large enough for small faces, small enough to be quick. */
        const val PHOTO_SIDE = 1024
        internal val CLIP_MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        internal val CLIP_STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)
        internal val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)
        private fun opener(file: File, side: Int): (Way?) -> Runner = { way ->
            if (way == null) ImageModel(file, side, Accelerator.CPU) else ImageModel(file, side, *way.chips, precision = way.precision)
        }
        /** "needed" when explicit scores must be worked out again. See Scanner. */
        const val RECHECK = "recheck"
        internal val WAYS get() = FastModel.WAYS

        /** For Settings: whether each model runs on the graphics chip, how, and why any quicker way was given up. */
        fun graphicsNote(db: Db) = listOf("explicit" to "Explicit check", "similarity" to "Similarity").joinToString("\n") { (name, title) ->
            val key = "gpu7_$name"
            if (db.setting(key) == "no") "$title: not used (${db.setting("${key}_why")})"
            else if (db.setting("${key}_way").isNullOrEmpty()) "$title: to be tried on the next scan"
            else "$title: used (${db.setting("${key}_way")})" + WAYS.mapNotNull { w ->
                db.setting("${key}_out_${w.title}")?.takeIf { it.isNotEmpty() }?.let { "\n  ${w.title} given up: $it" }
            }.joinToString("")
        }
        internal fun testPictures() = FastModel.PICTURES.map(FastModel::testPicture)
        internal fun likeness(a: FloatArray, b: FloatArray) = Vectors.dot(Vectors.normalise(a.copyOf()), Vectors.normalise(b.copyOf()))
    }
}
