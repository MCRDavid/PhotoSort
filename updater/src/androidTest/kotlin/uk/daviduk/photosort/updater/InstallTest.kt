package uk.daviduk.photosort.updater

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.core.UpdateTarget

/** Hands a checked PhotoSort to the user to install. Runs first, on an emulator without PhotoSort. */
@RunWith(AndroidJUnit4::class)
class InstallTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext
    private val device = UiDevice.getInstance(instrumentation)

    private fun waitFor(what: String, seconds: Int, done: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1000
        while (!done()) {
            assertTrue("$what: ${Updates.state.value}", SystemClock.uptimeMillis() < end)
            SystemClock.sleep(300)
        }
    }

    @Test fun savesACheckedPhotoSortForTheUserToOpen() {
        assertNull("PhotoSort must not be installed yet", Updates.installed(UpdateTarget.PHOTOSORT))
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("the Updater did not open", 30) { device.hasObject(By.textContains("PhotoSort Updater")) }

        val apk = File(app.cacheDir, "test.apk")
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photosort.apk")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { i -> apk.outputStream().use(i::copyTo) }

        // The wrong app, or a damaged file, is never handed over.
        Updates.installFile(apk, UpdateTarget.UPDATER)
        assertEquals("The download is a different app, so it was rejected.", Updates.state.value.message)
        val broken = File(app.cacheDir, "broken.apk").apply { writeBytes(apk.inputStream().use { it.readNBytes(200_000) }) }
        Updates.installFile(broken, UpdateTarget.PHOTOSORT)
        assertEquals("The download is not a valid app.", Updates.state.value.message)

        assertTrue("nothing should be saved yet", saved().isEmpty())

        // Twice, because the second download must replace the first.
        repeat(2) { Updates.installFile(apk, UpdateTarget.PHOTOSORT) }
        assertEquals(UpdateTarget.PHOTOSORT, Updates.state.value.saved)
        val copy = saved().single()
        assertTrue("the saved file is not the same", hash(app.contentResolver.openInputStream(copy)!!) == hash(apk.inputStream()))

        // Opens the phone's own Downloads screen with the file in it.
        DownloadsCopy.open(app)
        waitFor("Downloads did not show the file", 30) { device.hasObject(By.textContains(DownloadsCopy.nameFor(UpdateTarget.PHOTOSORT))) }
    }

    /** A little at a time: the whole app does not fit in memory twice. */
    private fun hash(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, digest).use { s -> val b = ByteArray(65536); while (s.read(b) >= 0) { /* the digest fills as it reads */ } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun saved(): List<Uri> {
        val all = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        return app.contentResolver.query(all, arrayOf(MediaStore.MediaColumns._ID), null, null, null)!!.use { c ->
            buildList { while (c.moveToNext()) add(ContentUris.withAppendedId(all, c.getLong(0))) }
        }
    }
}
