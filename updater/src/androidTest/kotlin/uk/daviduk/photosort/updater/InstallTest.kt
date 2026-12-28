package uk.daviduk.photosort.updater

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.core.UpdateTarget

/** Installs PhotoSort through Android's prompt. Runs first, on an emulator without PhotoSort. */
@RunWith(AndroidJUnit4::class)
class InstallTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext
    private val device = UiDevice.getInstance(instrumentation)

    private fun tap(text: String, wait: Long = 30_000) {
        val end = SystemClock.uptimeMillis() + wait
        while (SystemClock.uptimeMillis() < end) {
            device.findObject(By.text(text).clickable(true))?.let { it.click(); return }
            device.findObject(By.textContains("isn't responding"))?.let { device.findObject(By.text("Close app"))?.click() }
            SystemClock.sleep(300)
        }
        throw AssertionError("\"$text\" did not show. On screen: ${device.findObjects(By.textContains("")).mapNotNull { it.text }.take(30)}")
    }

    private fun waitFor(what: String, seconds: Int, done: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1000
        while (!done()) {
            assertTrue("$what: ${Updates.state.value}", SystemClock.uptimeMillis() < end)
            SystemClock.sleep(300)
        }
    }

    @Test fun installsPhotoSortWithAndroidsPrompt() {
        assertNull("PhotoSort must not be installed yet", Updates.installed(UpdateTarget.PHOTOSORT))
        assertTrue(PromptInstaller.allowed(app))
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("the Updater did not open", 30) { device.hasObject(By.textContains("PhotoSort Updater")) }

        val apk = File(app.cacheDir, "test.apk")
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photosort.apk")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { i -> apk.outputStream().use(i::copyTo) }

        // The wrong app, or a damaged file, never reaches Android's prompt.
        Updates.installFile(apk, UpdateTarget.UPDATER)
        assertEquals("The download is a different app, so it was rejected.", Updates.state.value.message)
        val broken = File(app.cacheDir, "broken.apk").apply { writeBytes(apk.inputStream().use { it.readNBytes(200_000) }) }
        Updates.installFile(broken, UpdateTarget.PHOTOSORT)
        assertEquals("The download is not a valid app.", Updates.state.value.message)

        // Saying no installs nothing.
        Updates.installFile(apk, UpdateTarget.PHOTOSORT)
        tap("Cancel")
        waitFor("cancelling was not noticed", 20) { Updates.state.value.message.orEmpty().contains("not installed") }
        assertNull(Updates.installed(UpdateTarget.PHOTOSORT))

        Updates.installFile(apk, UpdateTarget.PHOTOSORT)
        tap("Install")
        waitFor("PhotoSort was not installed", 90) { Updates.state.value.message == "PhotoSort is installed." }
        assertNotNull(Updates.installed(UpdateTarget.PHOTOSORT))
    }
}
