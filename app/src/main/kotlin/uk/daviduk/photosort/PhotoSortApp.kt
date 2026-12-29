package uk.daviduk.photosort

import android.app.Application
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import uk.daviduk.photosort.core.Places
import uk.daviduk.photosort.core.Subjects
import uk.daviduk.photosort.data.Db
import uk.daviduk.photosort.data.Settings
import uk.daviduk.photosort.engine.ChipTest
import uk.daviduk.photosort.engine.ModelStore
import uk.daviduk.photosort.engine.UpdaterLink
import uk.daviduk.photosort.move.Mover
import uk.daviduk.photosort.scan.ScanProgress
import uk.daviduk.photosort.scan.Sorter

class PhotoSortApp : Application() {
    val db by lazy { Db(this) }
    val settings by lazy { Settings(db) }
    val models by lazy { ModelStore(this) }
    val updater by lazy { UpdaterLink(this) }
    val sorter by lazy { Sorter(db, settings, { Places.load(assets.open("places.bin")) }, { Subjects.load(assets.open("subjects.bin")) }) }
    val mover by lazy {
        // Tells the phone's gallery about the new location.
        Mover(db) { paths -> MediaScannerConnection.scanFile(this, paths.toTypedArray(), null, null) }
    }

    /** Which build this is, such as "pr-6 995d468". Kept with timings, so results are never mixed up. */
    val build by lazy {
        val meta = packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())).metaData
        val commit = meta?.getString("photosort.commit").orEmpty().removePrefix("sha-").take(7)
        "${meta?.getString("photosort.source") ?: BuildConfig.VERSION_NAME} $commit".trim()
    }

    val actions by lazy { Actions(this) }

    /** One job at a time, so a move and a scan can never overlap. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val work = Dispatchers.IO.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Goes up whenever stored data changes, so screens reload. */
    val changes = MutableStateFlow(0)
    val scan = MutableStateFlow<ScanProgress?>(null)
    /** Whether the scan panel shows its details. Off until asked for, so a scan does no extra work. */
    val scanDetails = MutableStateFlow(false)
    /** What the graphics chip test is doing now, or null when it is not running. */
    val chipTest = MutableStateFlow<String?>(null)
    val scanMessage = MutableStateFlow<String?>(null)

    override fun onCreate() {
        super.onCreate()
        scope.launch(work) { mover.recover() }
    }

    fun testChip() {
        if (chipTest.value != null || scan.value != null) return
        chipTest.value = "Starting"
        scope.launch(work) {
            try { ChipTest(models, db, build) { chipTest.value = it }.run() }
            catch (e: Throwable) { db.setSetting(ChipTest.RESULT, db.setting(ChipTest.RESULT).orEmpty() + "\nStopped: ${e.javaClass.simpleName}") }
            finally { chipTest.value = null; changed() }
        }
    }

    fun changed() { changes.value++ }
}
