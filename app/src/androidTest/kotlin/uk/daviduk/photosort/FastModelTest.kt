package uk.daviduk.photosort

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.engine.FastModel
import uk.daviduk.photosort.engine.Runner
import uk.daviduk.photosort.engine.Way

/** The emulator has no usable graphics chip, so a pretend one shows what happens when it goes wrong. */
@RunWith(AndroidJUnit4::class)
class FastModelTest {
    private lateinit var db: Db
    private val graphics = Executors.newSingleThreadExecutor()
    private val opened = ArrayList<String>()
    private var stillOpen = 0
    private var doubts = 0
    private val none = FloatArray(3)

    @Before fun setUp() { TestFiles.reset(); db = Db(TestFiles.app, "photosort-test.db") }
    @After fun tearDown() { graphics.shutdown(); db.close(); TestFiles.reset() }

    /** The right answer is the photo's width. [wrong] says when a way answers 1000 too much. */
    private fun model(unsure: (FloatArray) -> Boolean = { false }, wrong: (Way, Int) -> Boolean) = FastModel(
        "pretend", db, { way ->
            opened += way?.title ?: "processor"
            stillOpen++
            object : Runner {
                var closed = false
                override fun run(photo: Bitmap, mean: FloatArray, std: FloatArray): FloatArray {
                    check(!closed) { "used after closing" }
                    if (way == null) Thread.sleep(15)
                    return floatArrayOf(photo.width + if (way != null && wrong(way, photo.width)) 1000f else 0f)
                }
                override fun close() { closed = true; stillOpen-- }
            }
        }, graphics, none, none,
        same = { a, b -> abs(a[0] - b[0]) < 1f }, brief = { a, b -> "${a[0]} against ${b[0]}" }, unsure = unsure, onDoubt = { doubts++ },
    )

    private fun photo(width: Int) = Bitmap.createBitmap(width, 1, Bitmap.Config.ARGB_8888)

    @Test fun oneWrongAnswerMovesToTheNextWayAndDropsAnswersAlreadyWaiting() {
        // The quick way is wrong on photos over 60 wide, but not on the 448 wide test pictures.
        model { way, w -> way.title == "normal" && w in 61..447 }.use { m ->
            for (w in 1..30) assertEquals(w.toFloat(), m.settle(photo(w), null)[0])
            // Three photos are answered early, and the first mistake is found on number 50.
            assertEquals(0, doubts)
            for (w in 31..49) m.settle(photo(w), null)
            val photos = listOf(100, 101, 102).map(::photo)
            val early = photos.map { graphics.submit(Callable { m.fast(it) }).get() }
            assertEquals(1101f, early[1]!!.values!![0])
            for (i in photos.indices) assertEquals(photos[i].width.toFloat(), m.settle(photos[i], early[i])[0])
            assertEquals("GPU", m.on)
            assertEquals(listOf("processor", "normal", "balanced"), opened)
            assertEquals("answers used without a check are in doubt", 1, doubts)
        }
        assertEquals(0, stillOpen)
        // The next scan remembers.
        opened.clear()
        model { way, w -> way.title == "normal" && w in 61..447 }.close()
        assertEquals(listOf("processor", "balanced"), opened)
    }

    @Test fun whenEveryWayIsWrongTheProcessorDoesTheRest() {
        model { _, w -> w in 5..447 }.use { m ->
            for (w in 1..20) assertEquals(w.toFloat(), m.settle(photo(w), null)[0])
            assertEquals("CPU", m.on)
            assertEquals("every answer was checked", 0, doubts)
        }
        assertEquals(0, stillOpen)
        assertTrue(db.setting("gpu6_pretend_why")!!, db.setting("gpu6_pretend_why")!!.contains("shared: wrong on a photo"))
    }

    @Test fun doubtfulAnswersAreAlwaysChecked() {
        model(unsure = { it[0] > 1000 }) { _, w -> w in 200..447 }.use { m ->
            for (w in 1..35) m.settle(photo(w), null)
            assertEquals(300f, m.settle(photo(300), null)[0])
        }
    }
}
