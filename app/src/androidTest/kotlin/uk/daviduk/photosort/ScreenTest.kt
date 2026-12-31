package uk.daviduk.photosort

import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.data.Role

/** Drives the real screens. scripts/emulator-tests.sh runs these one at a time, in order. */
@RunWith(AndroidJUnit4::class)
class ScreenTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val app get() = TestFiles.app
    private val pictures = File("/sdcard/Download/photosort-shots").apply { mkdirs() }

    private fun start(activity: Class<*>) =
        app.startActivity(Intent(app, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    /** The item with [text] once it has kept still, or null. Lists move and redraw while they load, and a tap then goes astray. */
    private fun settled(text: String): UiObject2? = try {
        val before = device.findObject(By.textContains(text))?.visibleBounds
        if (before == null) null else {
            SystemClock.sleep(250)
            device.findObject(By.textContains(text))?.takeIf { it.visibleBounds == before }
        }
    } catch (_: StaleObjectException) { null }

    private fun find(text: String, wait: Long = 15_000): UiObject2 {
        val end = SystemClock.uptimeMillis() + wait
        while (SystemClock.uptimeMillis() < end) {
            settled(text)?.let { return it }
            // Another app on the emulator froze and its box is in the way.
            if (device.hasObject(By.textContains("isn't responding"))) {
                val ours = device.hasObject(By.textContains("PhotoSort"))
                if (!ours) device.findObject(By.text("Close app"))?.click()
            }
            SystemClock.sleep(300)
        }
        picture("missing-${text.filter { it.isLetterOrDigit() }.take(20)}")
        val seen = device.findObjects(By.textContains("")).mapNotNull { it.text }.take(40)
        throw AssertionError("\"$text\" is not on screen. On screen: $seen")
    }

    /** Drags the list by a third of the screen and lets it come to rest. A tap on a moving list only stops it. */
    private fun drag(down: Boolean) {
        val low = device.displayHeight * 7 / 10; val high = device.displayHeight * 4 / 10
        device.swipe(device.displayWidth / 2, if (down) low else high, device.displayWidth / 2, if (down) high else low, 20)
        device.waitForIdle()
        SystemClock.sleep(800)
    }

    /** Scrolls until [text] shows, first down and then up, because screens stay where they were scrolled to. */
    private fun reach(text: String): UiObject2 {
        // The screen may still be opening.
        device.wait(Until.hasObject(By.textContains(text)), 2000)
        for (down in List(8) { true } + List(10) { false }) {
            try {
                (settled(text) ?: settled(text))?.let {
                    val b = it.visibleBounds
                    if (b.height() > 20 && b.bottom < device.displayHeight * 0.93 && b.top > device.displayHeight * 0.13) return it
                }
            } catch (_: StaleObjectException) { continue }
            drag(down)
        }
        return find(text, 2000)
    }

    /** After a copy, Android shows its own pop-up in the corner for a few seconds, and a tap can land on that instead. */
    private fun letClipboardPopUpGo() {
        SystemClock.sleep(1500)
        val end = SystemClock.uptimeMillis() + 30_000
        while ("ClipboardOverlay" in device.executeShellCommand("dumpsys window windows")) {
            assertTrue("Android's clipboard pop-up did not go away", SystemClock.uptimeMillis() < end)
            SystemClock.sleep(500)
        }
    }

    private fun picture(name: String) { SystemClock.sleep(700); device.takeScreenshot(File(pictures, "$name.png")) }

    @Test fun step1_updaterDownloadsModelsAndPhotoSortTakesThem() {
        assertFalse("models should not be there yet", app.models.ready)
        app.startActivity(app.packageManager.getLaunchIntentForPackage("uk.daviduk.photosort.updater")!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        find("PhotoSort Updater")
        picture("updater-start")
        reach("Download 315 MB").click()
        find("Each file is checked")
        device.wait(Until.findObject(By.text("Download")), 5000).click()
        find("All models are downloaded and checked", 420_000)
        picture("updater-done")
        start(UnlockedForTests::class.java)
        val end = SystemClock.uptimeMillis() + 90_000
        while (!app.models.ready && SystemClock.uptimeMillis() < end) SystemClock.sleep(500)
        assertTrue("missing: ${app.models.missing().map { it.name }}", app.models.ready)
        picture("home-start")
    }

    @Test fun step2_scanReviewMoveUndo() {
        TestFiles.reset()
        val inbox = File(TestFiles.root, "Inbox"); val cats = File(TestFiles.root, "Cats"); val secret = File(TestFiles.root, "Secret")
        repeat(4) { TestFiles.make("cat", it, File(cats, "cat$it.jpg")); TestFiles.make("astro", it, File(secret, "s$it.jpg")) }
        val photo = TestFiles.make("cat", 5, File(inbox, "newcat.jpg"), "2024:06:01 12:30:00", 53.4808, -2.2426)
        TestFiles.make("astro", 5, File(inbox, "newsecret.jpg"))
        repeat(3) { TestFiles.make("coffee", it, File(inbox, "coffee$it.jpg"), "2025:03:0${it + 1} 09:00:00", 52.52, 13.405) }
        val sha = TestFiles.sha(photo)
        app.actions.setRole(cats.path, Role.LEARN); app.actions.setRole(secret.path, Role.PRIVATE); app.actions.setRole(inbox.path, Role.SORT)

        start(UnlockedForTests::class.java)
        reach("Folders").click()
        find("Inbox"); picture("folders")
        find("Back").click()
        find("Start scan").click()
        find("Show details", 60_000).click()
        find("phone is", 60_000)
        assertNotNull("no live photo was shown", device.wait(Until.findObject(By.desc("The photo just checked")), 120_000)); picture("scan-details")
        find("Scan finished", 240_000)
        picture("home-after-scan")

        reach("Review suggestions").click()
        find("confident"); picture("review")
        device.findObject(By.text("Approve")).click()
        find("Move 1 approved photo").click()
        find("Dates and photo details"); picture("confirm-move")
        assertTrue("nothing may move before the user confirms", photo.exists())
        find("Move photos").click()
        find("Moved 1 photo"); picture("moved")
        val moved = File(cats, "newcat.jpg")
        assertEquals(sha, TestFiles.sha(moved)); assertFalse(photo.exists())
        find("Back").click()

        reach("Moves and undo").click()
        find("Undo move").click()
        find("Put back 1 photo?"); find("Put back 1 photo?")
        device.wait(Until.findObject(By.text("Put back")), 5000).click()
        find("Put back 1 photo."); picture("undone")
        assertEquals(sha, TestFiles.sha(photo)); assertFalse(moved.exists())
        find("Back").click()

        reach("Groups").click()
        find("Berlin, March 2025").click()
        find("Choose a folder"); picture("group")
        find("Reject group"); find("Rename").click()
        find("Ideas from these photos"); picture("rename-ideas")
        find("Cancel").click()
        find("Back").click()

        find("Make my own group").click()
        find("newest first")
        device.wait(Until.findObject(By.desc("coffee0.jpg")), 10_000).click()
        device.wait(Until.findObject(By.desc("newcat.jpg")), 10_000).click()
        find("Group 2 photos"); picture("own-group")
        find("Group 2 photos").click()
        find("Name your group")
        device.findObject(By.clazz("android.widget.EditText")).text = "Cat cafe"
        find("Make group").click()
        find("Cat cafe"); find("kept as you left it"); picture("groups")
        // A photo in the user's own group no longer shows as a suggestion.
        find("Back").click()
        reach("Review suggestions"); find("Nothing waiting")
        reach("Private queue").click()
        find("Not private")
        // The picture loads a moment after the words.
        assertNotNull(device.wait(Until.findObject(By.desc("Private photo, blurred")), 10_000)); picture("private")
        find("Back").click()
        // Delete one photo from its full screen view, then put it back.
        reach("Groups").click()
        find("Cat cafe").click()
        find("hold one to see it full screen")
        device.wait(Until.findObject(By.desc("coffee0.jpg")), 10_000).longClick()
        val coffee = File(inbox, "coffee0.jpg")
        // Swipe to the other photo of the group and back, so Delete must be about the one on screen.
        val at = Regex("[12] of 2").find(find(" of 2.").text)!!.value
        val other = if (at == "1 of 2") "2 of 2" else "1 of 2"
        fun swipe(next: Boolean) {
            val w = device.displayWidth; val y = device.displayHeight / 2
            device.swipe(if (next) w * 8 / 10 else w * 2 / 10, y, if (next) w * 2 / 10 else w * 8 / 10, y, 15)
        }
        swipe(next = at == "1 of 2"); find(other); find("newcat.jpg"); picture("swiped")
        swipe(next = at != "1 of 2"); find(at); find("coffee0.jpg")
        find("Close"); picture("full-screen"); device.findObject(By.text("Delete")).click()
        find("Delete 1 photo?"); assertTrue(coffee.exists())
        device.findObjects(By.text("Delete")).last().click()
        find("moved to the bin"); picture("deleted"); assertFalse(coffee.exists())
        device.findObject(By.text("Undo")).click()
        find("Put back 1 photo"); assertTrue(coffee.exists())
        repeat(2) { find("Back").click(); device.waitForIdle() }

        drag(down = true)
        val before = find("Settings").visibleBounds
        find("Settings").click()
        find("Explicit check limit"); picture("settings")
        find("Back").click(); find("PhotoSort"); SystemClock.sleep(1500)
        assertEquals("home did not stay where it was", before.top.toFloat(), find("Settings").visibleBounds.top.toFloat(), 60f)
        find("Settings").click(); find("Explicit check limit")
        reach("Graphics chip"); reach("Copy").click(); picture("timings")
        letClipboardPopUpGo()
        reach("Start test").click()
        // The result is long, so its Copy button can start below the screen.
        find("Finished", 240_000); reach("Copy test result").click(); picture("chip-test")
        val chip = app.db.setting(uk.daviduk.photosort.engine.ChipTest.RESULT)!!
        android.util.Log.i("PhotoSortTest", chip.replace("\n", " | "))
        assertTrue(chip, chip.endsWith("Finished"))
        assertFalse("the result must say nothing about photos", listOf("/", ".jpg", "Inbox", "Cats").any { it in chip })
        TestFiles.reset()
    }

    /** Needs the PIN 1234, which the script sets first. */
    @Test fun step3_lockAndScreenshotBlock() {
        start(MainActivity::class.java)
        unlock()
        find("Private queue", 20_000)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        if (shot != null) {
            // Everything PhotoSort draws must come out black.
            val middle = (0 until 400).map { shot.getPixel(shot.width / 20 * (it % 19 + 1), shot.height / 4 + it * shot.height / 1000) }
            assertTrue("the screen could be captured", middle.all { Color.red(it) + Color.green(it) + Color.blue(it) < 12 })
        }
        // Coming straight back can beat Android to stopping the app, so try that as well.
        for (away in listOf(1500L, 0L, 5000L)) {
            device.pressHome()
            SystemClock.sleep(away)
            app.startActivity(app.packageManager.getLaunchIntentForPackage(app.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SystemClock.sleep(2500)
            assertFalse("content showed without unlocking after $away ms away", device.hasObject(By.textContains("Private queue")))
            unlock()
            find("Private queue", 20_000)
        }
    }

    private fun unlock() {
        find("Unlock PhotoSort", 20_000)
        SystemClock.sleep(1500)
        TestFiles.shell("input text 1234")
        SystemClock.sleep(300)
        TestFiles.shell("input keyevent 66")
    }
}
