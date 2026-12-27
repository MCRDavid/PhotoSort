package uk.daviduk.photosort

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest

/** Sample photos on the emulator's shared storage, made from the images in assets. */
object TestFiles {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app get() = instrumentation.targetContext.applicationContext as PhotoSortApp
    val root = File(Environment.getExternalStorageDirectory(), "PhotoSortTest")

    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    fun reset() {
        check(root.path.endsWith("/PhotoSortTest"))
        root.deleteRecursively()
        app.deleteDatabase("photosort-test.db")
    }

    /** A different picture of the same subject: cropped, turned and brightened by [variant]. */
    fun make(subject: String, variant: Int, file: File, taken: String? = null, lat: Double? = null, lon: Double? = null): File {
        file.parentFile!!.mkdirs()
        val full = instrumentation.context.assets.open("$subject.jpg").use(BitmapFactory::decodeStream)
        val cut = 6 + variant * 5
        val turn = Matrix().apply { postRotate((variant % 3 - 1) * 3f) }
        val out = Bitmap.createBitmap(full, cut, cut / 2, full.width - 2 * cut, full.height - cut, turn, true)
        file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92 - variant, it) }
        if (taken != null || lat != null) ExifInterface(file).apply {
            taken?.let { setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, it) }
            if (lat != null && lon != null) setLatLong(lat, lon)
            saveAttributes()
        }
        return file
    }

    fun sha(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    /** Models pushed by the test script, taken in through the app's own checked import. */
    fun installModels() {
        for (m in app.models.missing()) {
            val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/models/${m.name}")
            app.models.import(m, ParcelFileDescriptor.AutoCloseInputStream(pipe))
        }
    }
}
