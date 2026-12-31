package uk.daviduk.photosort.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.core.ModelFile
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.scan.ScanService

@Composable
fun LockScreen(message: String?, onUnlock: () -> Unit) = Surface(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("PhotoSort is locked", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        if (message != null) { Text(message, textAlign = TextAlign.Center); Spacer(Modifier.height(12.dp)) }
        Button(onUnlock) { Text("Unlock") }
    }
}

/** Which screen is showing: a name, with an id after a colon where needed. */
@Composable
fun PhotoSortScreens(app: PhotoSortApp, resumes: Int, onAskPermission: () -> Unit = {}) {
    var path by rememberSaveable { mutableStateOf("home") }
    val here = path.substringAfterLast('/')
    // Remembers how far each screen was scrolled while another is open on top of it.
    val places = rememberSaveableStateHolder()
    val back = { val old = path; path = path.substringBeforeLast('/', "home"); if (old != path) places.removeState(old) }
    val open = { next: String -> path = "$path/$next" }
    val id = here.substringAfter(':', "").toLongOrNull() ?: 0
    places.SaveableStateProvider(path) { when (here.substringBefore(':')) {
        "folders" -> FoldersScreen(app, back)
        "review" -> ReviewScreen(app, isPrivate = false, open, back)
        "private" -> ReviewScreen(app, isPrivate = true, open, back)
        "groups" -> GroupsScreen(app, open, back)
        "group" -> GroupScreen(app, id, open, back)
        "pick" -> PickScreen(app, id, back)
        "people" -> PeopleScreen(app, open, back)
        "person" -> PersonScreen(app, id, back)
        "moves" -> MovesScreen(app, back)
        "settings" -> SettingsScreen(app, back)
        else -> HomeScreen(app, resumes, onAskPermission, open)
    } }
}

private class HomeCounts(
    val suggested: Int, val groups: Int, val grouped: Int, val unmatched: Int, val private: Int,
    val approved: Int, val people: Int, val unreadable: Int, val sortFolders: Int, val learnFolders: Int, val timing: String?,
)

@Composable
fun HomeScreen(app: PhotoSortApp, resumes: Int, onAskPermission: () -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    var checks by remember { mutableIntStateOf(0) }
    val files = remember(resumes, checks) { Environment.isExternalStorageManager() }
    val location = remember(resumes, checks) {
        context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { checks++ }
    val scan by app.scan.collectAsState()
    val message by app.scanMessage.collectAsState()
    var missing by remember { mutableStateOf<List<ModelFile>?>(null) }
    var updateReady by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf<String?>(null) }
    var importProblem by remember { mutableStateOf<String?>(null) }

    // Bring in any model the Updater has ready, and see whether it found an update.
    LaunchedEffect(resumes) {
        withContext(Dispatchers.IO) {
            missing = app.models.missing()
            repeat(3) {
                val status = app.updater.status()
                updateReady = status?.updateReady == true
                for (m in app.models.missing()) if (status != null && m.name in status.readyModels) {
                    try {
                        importProblem = null
                        app.updater.fetch(app.models, m) { done -> importing = "Checking ${m.title}: ${done * 100 / m.bytes}%" }
                    } catch (e: Exception) {
                        importProblem = "${m.title}: ${e.message}"
                    }
                    importing = null
                    missing = app.models.missing()
                }
                // The Updater may still be asking GitHub, so look again shortly.
                delay(4000)
            }
        }
    }
    val counts by load(app, scan == null) { a ->
        val db = a.db
        val folders = db.folders()
        HomeCounts(
            db.count("queue='SUGGESTED' AND review='OPEN'"), db.groups().count { !it.isPrivate },
            db.count("queue='GROUPED' AND review='OPEN'"), db.count("queue='UNMATCHED' AND review='OPEN'"),
            db.count("queue='PRIVATE' AND review='OPEN'"), db.approved().size, db.people().size,
            db.count("problem IS NOT NULL"), folders.count { it.role == Role.SORT }, folders.count { it.role == Role.LEARN || it.role == Role.PRIVATE },
            db.setting("timing"),
        )
    }

    Page("PhotoSort", null) { pad ->
        // Drawn once everything is known. Half a list would jump, and lose where it was scrolled to.
        if (counts == null || missing == null) return@Page
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (updateReady) item {
                Panel(highlight = true) {
                    Text("An update is ready", fontWeight = FontWeight.SemiBold)
                    Button({ app.updater.openIntent()?.let(context::startActivity) }) { Text("Open PhotoSort Updater") }
                }
            }
            if (!files) item {
                Panel(highlight = true) {
                    Text("Allow access to all files", fontWeight = FontWeight.SemiBold)
                    Text("Your folders are in different places, so PhotoSort needs this to read and move photos. It has no internet access, so nothing can leave your phone.")
                    Button({
                        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
                    }) { Text("Open the setting") }
                }
            }
            if (files && !location) item {
                Panel(highlight = true) {
                    Text("Allow photo locations", fontWeight = FontWeight.SemiBold)
                    Text("Android hides where photos were taken unless you allow this. Choose \"Allow all\" when asked.")
                    Button({
                        onAskPermission()
                        ask.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
                    }) { Text("Allow") }
                }
            }
            missing?.takeIf { it.isNotEmpty() }?.let { list ->
                item { ModelsPanel(app, list, importing, importProblem) }
            }
            item { ScanPanel(app, files && missing?.isEmpty() == true, scan, message, counts, open) }
            counts?.let { c ->
                item { Entry("Review suggestions", if (c.suggested == 0) "Nothing waiting" else "${count(c.suggested, "photo")} with a suggested folder", c.approved.takeIf { it > 0 }?.let { "$it approved and ready to move" }) { open("review") } }
                item { Entry("Groups", if (c.groups == 0) "No proposed groups" else "${count(c.groups, "group")}, ${count(c.grouped, "photo")}", c.unmatched.takeIf { it > 0 }?.let { "${count(it, "photo")} with no match" }) { open("groups") } }
                item { Entry("Private queue", if (c.private == 0) "Nothing waiting" else "${count(c.private, "photo")} to review", "Blurred until you choose to look") { open("private") } }
                item { Entry("People", if (c.people == 0) "Faces appear here after a scan" else count(c.people, "person", "people"), null) { open("people") } }
                item { Entry("Folders", "Sorting from ${c.sortFolders}, learning from ${c.learnFolders}", null) { open("folders") } }
                item { Entry("Moves and undo", "Every move is listed here", null) { open("moves") } }
                item { Entry("Settings", "Limits, timings and licences", null) { open("settings") } }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun Entry(title: String, detail: String, extra: String?, onClick: () -> Unit) = Panel(onClick = onClick) {
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Quiet(detail)
        if (extra != null) Quiet(extra)
    }
}

@Composable
private fun ModelsPanel(app: PhotoSortApp, missing: List<ModelFile>, importing: String?, problem: String?) = Panel(highlight = true) {
    val context = LocalContext.current
    Text("Models needed: ${missing.size} of 4 to go", fontWeight = FontWeight.SemiBold)
    when {
        importing != null -> Text(importing)
        app.updater.installedButDifferentKey -> Text("PhotoSort Updater is installed but signed with a different key, so it is not trusted. Remove it and install the one from the same release as PhotoSort.")
        !app.updater.installed -> Text("Install the PhotoSort Updater app from the same release as PhotoSort. It downloads the models, because PhotoSort itself has no internet access.")
        else -> {
            Text("PhotoSort Updater downloads these. PhotoSort then checks each file itself before using it.")
            Button({ app.updater.openIntent()?.let(context::startActivity) }) { Text("Open PhotoSort Updater") }
        }
    }
    if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
}

/** What the scan is doing, for the curious. Hidden to start with, and nothing extra is done until it is opened. */
@Composable
private fun ScanDetails(scan: uk.daviduk.photosort.scan.ScanProgress) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val context = LocalContext.current
    val newest = scan.looks.firstOrNull()
    // Always the same height, so the screen does not jump from photo to photo.
    if (newest != null) Box(Modifier.fillMaxWidth().height(180.dp), Alignment.CenterStart) {
        if (newest.preview == null) Quiet("Private photo, not shown")
        else Image(newest.preview.asImageBitmap(), "The photo just checked", Modifier.fillMaxSize(), Alignment.CenterStart)
    }
    val t = scan.timing
    val lines = buildList {
        scan.looks.forEachIndexed { n, look -> add((if (n == 0) "now   " else "      ") + look.line) }
        if (t.photos > 0) {
            add("average for ${count(t.photos, "photo")}:")
            add("  read ${t.read / t.photos}, explicit ${t.explicit / t.photos}, similarity ${t.similarity / t.photos}" + if (t.facePhotos > 0) ", faces ${t.faces / t.facePhotos} ms" else " ms")
        }
        val heat = context.getSystemService(PowerManager::class.java).currentThermalStatus
        add("phone is " + when {
            heat <= PowerManager.THERMAL_STATUS_NONE -> "cool"
            heat < PowerManager.THERMAL_STATUS_MODERATE -> "a little warm"
            heat < PowerManager.THERMAL_STATUS_SEVERE -> "warm, so the scan takes rests"
            else -> "too hot, so the scan waits"
        })
    }
    Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

@Composable
private fun ScanPanel(
    app: PhotoSortApp, ready: Boolean, scan: uk.daviduk.photosort.scan.ScanProgress?, message: String?, counts: HomeCounts?, open: (String) -> Unit,
) = Panel {
    val context = LocalContext.current
    if (scan != null) {
        Text(scan.stage, style = MaterialTheme.typography.titleMedium)
        if (scan.total > 0) {
            LinearProgressIndicator({ scan.done.toFloat() / scan.total }, Modifier.fillMaxWidth())
            Text(scan.summary)
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
        val each = scan.each
        // The making of groups and the like have no meaningful time for one photo.
        if (each != null && each >= 10) Quiet("${each.toInt()} ms each lately" + if (scan.timing.photos > 0) ", ${scan.timing.average} ms on average for this scan" else "")
        scan.note?.let { Quiet(it) }
        val details by app.scanDetails.collectAsState()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ ScanService.stop(context) }) { Text("Stop") }
            TextButton({ app.scanDetails.value = !details }) { Text(if (details) "Hide details" else "Show details") }
        }
        if (details) ScanDetails(scan)
    } else {
        Text("Scan", style = MaterialTheme.typography.titleMedium)
        if (message != null) Text(message)
        val setUp = counts != null && counts.sortFolders > 0
        Quiet(
            when {
                !setUp -> "Choose which folders to sort and which to learn from."
                else -> "Scanning only makes suggestions. No photo is moved until you approve it and confirm."
            },
        )
        counts?.timing?.let { Quiet(it) }
        if (counts != null && counts.unreadable > 0) Quiet("${count(counts.unreadable, "photo")} could not be read and will be left alone.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (setUp) Button({ ScanService.start(context) }, enabled = ready) { Text("Start scan") }
            else Button({ open("folders") }, enabled = ready || Environment.isExternalStorageManager()) { Text("Choose folders") }
        }
    }
}
