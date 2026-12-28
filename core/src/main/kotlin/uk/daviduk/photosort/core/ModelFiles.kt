package uk.daviduk.photosort.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.zip.GZIPInputStream
import java.security.MessageDigest

/** One model file: where it comes from and exactly what it must be. */
data class ModelFile(
    val name: String,
    val title: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
    val licence: String,
)

/** The only model files either app accepts. Addresses are pinned to one commit. */
object ModelFiles {
    val EXPLICIT = ModelFile(
        "nsfw_image_detector_int8.tflite", "Explicit check (Freepik)",
        "https://huggingface.co/Dineshsoudagar/freepik-nsfw-detector-litert/resolve/ff8a129a59d788c2b2f7adafc6b3f595710703ce/nsfw_image_detector_int8.tflite",
        90_971_632, "53d6fe8cffaeafd0509c7e2c878548980d0ac15bf171056617b042c64a2db554", "MIT",
    )
    val SIMILARITY = ModelFile(
        "siglip2_base_224_fp16.tflite", "Similarity (SigLIP 2)",
        "https://huggingface.co/litert-community/SigLIP2-base-patch16-224/resolve/93716993cac555d3dbbf5e72887083d37427fa1e/siglip2_base_224_fp16.tflite",
        185_437_744, "a30ebb7b3ee15eaa68a18f9ab6a2ed740c15c343d25d898dc482317473320854", "Apache-2.0",
    )
    private const val ZOO = "https://media.githubusercontent.com/media/opencv/opencv_zoo/48b10fa505aeb51fbd127fc60a5c660040e823b7/models"
    val FACE_FIND = ModelFile(
        "face_detection_yunet_2026may.onnx", "Finding faces (YuNet)",
        "$ZOO/face_detection_yunet/face_detection_yunet_2026may.onnx",
        229_738, "ebafce4e3c118d6554634be5c27ab333b4c047a9a8c3faf1d7cf93101c22f0f0", "MIT",
    )
    val FACE_MATCH = ModelFile(
        "face_recognition_sface_2021dec.onnx", "Recognising faces (SFace)",
        "$ZOO/face_recognition_sface/face_recognition_sface_2021dec.onnx",
        38_696_353, "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79", "Apache-2.0",
    )
    val ALL = listOf(FACE_FIND, FACE_MATCH, EXPLICIT, SIMILARITY)

    fun byName(name: String?): ModelFile? = ALL.firstOrNull { it.name == name }
}

/**
 * The explicit check with its steps rearranged so the graphics chip can run them. The weights and
 * the answers are the same. Made on the phone from the checked [ModelFiles.EXPLICIT] and a new
 * description of the steps, which scripts/build-explicit-graph.py writes.
 */
object FastExplicit {
    const val NAME = "nsfw_image_detector_int8_gpu.tflite"
    const val WEIGHTS_AT = 1_479_152L
    const val SHA256 = "600fd631fb61b44836403e35849e205e180fdd78358ce0011fca7bcca273ee22"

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

/** Copies a stream to a file and keeps it only if its size and SHA-256 are exactly right. */
object VerifiedCopy {
    fun copy(
        input: InputStream,
        target: File,
        expectedBytes: Long,
        expectedSha256: String,
        onProgress: (Long) -> Unit = {},
    ) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        try {
            part.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    done += n
                    // Stop early rather than fill the phone with an endless download.
                    if (done > expectedBytes) throw IOException("The file is larger than expected")
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                    onProgress(done)
                }
                out.fd.sync()
            }
            if (done != expectedBytes) throw IOException("The file is incomplete ($done of $expectedBytes bytes)")
            val actual = hex(digest.digest())
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("The file does not match its SHA-256, so it was rejected")
            }
            if (!part.renameTo(target)) throw IOException("Could not save the file")
        } finally {
            part.delete()
        }
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
