package uk.daviduk.photosort.engine

import android.graphics.Bitmap
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.core.Vectors
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Face

/** One LiteRT model with one image in and one list of numbers out. */
private class ImageModel(file: File, private val side: Int, accelerator: Accelerator) : AutoCloseable {
    private val model: CompiledModel
    private val input: List<TensorBuffer>
    private val output: List<TensorBuffer>
    private val pixels = IntArray(side * side)
    private val values = FloatArray(3 * side * side)

    init {
        val options = CompiledModel.Options(accelerator)
        if (accelerator == Accelerator.CPU) options.cpuOptions = CompiledModel.CpuOptions(THREADS)
        model = CompiledModel.create(file.path, options)
        input = model.createInputBuffers()
        output = model.createOutputBuffers()
    }

    /** Squashes the whole photo to a square, as both models were trained to expect. */
    fun run(photo: Bitmap, mean: FloatArray, std: FloatArray): FloatArray {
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
 * All four models. Not thread safe: use from one thread and [close] when done.
 * Runs entirely on the phone.
 */
class Engines(store: ModelStore, db: Db) : AutoCloseable {
    private val explicit = ImageModel(store.file(ModelFiles.EXPLICIT), 448, Accelerator.CPU)
    private val similarity: ImageModel
    /** "GPU" or "CPU", shown with the timings. */
    val similarityOn: String
    private val finder: FaceDetectorYN
    private val matcher: FaceRecognizerSF

    init {
        val file = store.file(ModelFiles.SIMILARITY)
        val (model, name) = chooseSimilarity(file, db)
        similarity = model
        similarityOn = name
        check(OpenCVLoader.initLocal()) { "OpenCV did not load" }
        finder = FaceDetectorYN.create(store.file(ModelFiles.FACE_FIND).path, "", Size(320.0, 320.0), 0.8f, 0.3f, 200)
        matcher = FaceRecognizerSF.create(store.file(ModelFiles.FACE_MATCH).path, "")
    }

    /**
     * Uses the graphics chip only when it gives the same answer as the processor. Some
     * phones run the model there without an error but get the numbers wrong.
     */
    private fun chooseSimilarity(file: File, db: Db): Pair<ImageModel, String> {
        val key = "similarity_engine"
        val known = db.setting(key)
        // "trying" left over means the last attempt crashed the app, so do not try again.
        if (known == "cpu" || known == "trying") return ImageModel(file, 224, Accelerator.CPU) to "CPU"
        db.setSetting(key, "trying")
        val gpu = try { ImageModel(file, 224, Accelerator.GPU) } catch (e: Throwable) { null }
        if (gpu == null) {
            db.setSetting(key, "cpu")
            return ImageModel(file, 224, Accelerator.CPU) to "CPU"
        }
        if (known != "gpu") {
            val test = testPicture()
            val onGpu = try { embed(gpu, test) } catch (e: Throwable) { FloatArray(768) }
            val cpu = ImageModel(file, 224, Accelerator.CPU)
            if (Vectors.dot(onGpu, embed(cpu, test)) < 0.99f) {
                gpu.close()
                db.setSetting(key, "cpu")
                return cpu to "CPU"
            }
            cpu.close()
        }
        db.setSetting(key, "gpu")
        return gpu to "GPU"
    }

    private fun testPicture(): Bitmap {
        val px = IntArray(224 * 224) { i ->
            val x = i % 224; val y = i / 224
            val c = if ((x / 28 + y / 28) % 2 == 0) x else 255 - y
            (0xFF shl 24) or (c shl 16) or (y shl 8) or ((x * y) and 255)
        }
        return Bitmap.createBitmap(px, 224, 224, Bitmap.Config.ARGB_8888)
    }

    /** Chance the photo is explicit: medium + high, from 0 to 1. */
    fun explicitScore(photo: Bitmap): Float {
        val p = explicit.run(photo, CLIP_MEAN, CLIP_STD)
        check(p.size == 4 && p.all { it.isFinite() }) { "The explicit check gave no usable answer" }
        return (p[2] + p[3]).coerceIn(0f, 1f)
    }

    fun embed(photo: Bitmap): FloatArray = embed(similarity, photo)

    private fun embed(model: ImageModel, photo: Bitmap): FloatArray {
        val v = model.run(photo, HALF, HALF)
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
        private val CLIP_MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        private val CLIP_STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)
        private val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}
