package uk.daviduk.photosort.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uk.daviduk.photosort.BuildConfig
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.data.MoveRecord
import uk.daviduk.photosort.data.MoveState
import uk.daviduk.photosort.engine.ChipTest
import uk.daviduk.photosort.engine.Engines
import uk.daviduk.photosort.move.Mover

private val time = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm", Locale.UK)

@Composable
fun MovesScreen(app: PhotoSortApp, back: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scan by app.scan.collectAsState()
    val batches by load(app) { a -> a.db.moves().groupBy { it.batch }.values.toList() }
    var opened by remember { mutableStateOf<Long?>(null) }
    var undoing by remember { mutableStateOf<List<MoveRecord>?>(null) }
    val bin by load(app) { a -> a.mover.inBin() }
    var emptying by remember { mutableStateOf<List<MoveRecord>?>(null) }
    Page("Moves and undo", back, snackbar) { pad ->
        val list = batches ?: return@Page
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (list.isEmpty()) item { Quiet("No photos have been moved.") }
            if (scan != null) item { Quiet("Stop the scan to undo a move.") }
            val inBin = bin.orEmpty()
            if (inBin.isNotEmpty()) item {
                Panel {
                    Text("Bin", style = MaterialTheme.typography.titleMedium)
                    Quiet("${count(inBin.size, "deleted photo")}, using ${"%,.1f".format(inBin.sumOf { it.bytes } / 1e6)} MB. Undo a delete below to put photos back.")
                    TextButton({ emptying = inBin }, enabled = scan == null) { Text("Empty bin") }
                }
            }
            items(list, key = { it.first().batch }) { batch ->
                val emptied = batch.count { it.note == Mover.EMPTIED }
                val done = batch.filter { it.state == MoveState.DONE && it.note != Mover.EMPTIED }
                val deleted = Mover.isBin(File(batch.first().to).parentFile)
                val first = batch.first()
                Panel {
                    Text(time.format(Instant.ofEpochMilli(first.at).atZone(ZoneId.systemDefault())), style = MaterialTheme.typography.titleMedium)
                    val places = batch.map { File(it.to).parentFile?.name }.distinct()
                    if (emptied > 0) Quiet("${count(emptied, "photo")} deleted for good")
                    if (deleted) Quiet("Deleted ${count(batch.size, "photo")}") else Quiet("${count(batch.size, "photo")} to ${places.take(3).joinToString(", ")}${if (places.size > 3) " and others" else ""}")
                    val undone = batch.count { it.state == MoveState.UNDONE }; val failed = batch.count { it.state == MoveState.FAILED }
                    if (undone > 0) Quiet("${count(undone, "photo")} put back")
                    if (failed > 0) Quiet("${count(failed, "photo")} could not be moved")
                    Row {
                        if (done.isNotEmpty()) TextButton({ undoing = done }, enabled = scan == null) { Text(if (deleted) "Undo delete" else "Undo ${if (done.size == 1) "move" else "all ${done.size}"}") }
                        TextButton({ opened = if (opened == first.batch) null else first.batch }) { Text(if (opened == first.batch) "Hide list" else "Show list") }
                    }
                    if (opened == first.batch) for (m in batch.take(200)) Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(File(m.to).name)
                            Quiet("From ${shortPath(File(m.from).parent.orEmpty())}" + if (deleted) "" else " to ${shortPath(File(m.to).parent.orEmpty())}")
                            m.note?.let { Quiet(it) }
                        }
                        if (m.note != Mover.EMPTIED) when (m.state) {
                            MoveState.DONE -> TextButton({ undoing = listOf(m) }, enabled = scan == null) { Text("Undo") }
                            MoveState.UNDONE -> Quiet("Put back")
                            else -> Quiet("Not moved")
                        }
                    }
                }
            }
        }
    }
    emptying?.let { records ->
        Confirm("Delete ${count(records.size, "photo")} for good?", "This frees the space they use. There is no undo and no way to get them back.", "Delete for good", { emptying = null }) { app.actions.emptyBin(records) }
    }
    undoing?.let { records ->
        Confirm("Put back ${count(records.size, "photo")}?", "Each photo returns to the folder it came from.", "Put back", { undoing = null }) {
            scope.launch {
                val r = app.actions.undo(records)
                snackbar.showSnackbar("Put back ${count(r.moved, "photo")}." + (r.problems.firstOrNull()?.let { " $it" } ?: ""))
            }
        }
    }
}

@Composable
fun SettingsScreen(app: PhotoSortApp, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val info by load(app) { a -> Triple(a.db.setting("timing"), a.sorter.selfTest(), a.db.setting("graphics")?.let { Engines.graphicsNote(a.db) }) }
    fun save(block: () -> Unit) { scope.launch(Dispatchers.IO) { block(); app.actions.refreshSoon() } }
    Page("Settings", back) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Limit("Explicit check limit", "Photos scoring this or more go to the private queue. Lower catches more, with more false alarms. A photo that stops being private is checked for faces on the next scan.", app.settings.explicitLimit, 0.05f..0.95f) { v -> save { app.settings.explicitLimit = v } }
            }
            item {
                Limit("Strong match", "How confident a suggestion must be. Higher gives fewer, safer suggestions.", app.settings.strongMatch, 0.4f..0.95f) { v -> save { app.settings.strongMatch = v } }
            }
            item {
                Limit("Group similarity", "How alike photos must be to form a new group. Higher gives smaller, tighter groups.", app.settings.groupSimilarity, 0.5f..0.9f) { v -> save { app.settings.groupSimilarity = v } }
            }
            item {
                Panel {
                    Text("How well it knows your folders", style = MaterialTheme.typography.titleMedium)
                    val t = info?.second
                    if (t == null) Quiet("Known after a scan with at least two folders to learn from.") else {
                        Text("Right folder first for ${t.right} of ${t.tested} photos you already sorted (${t.right * 100 / t.tested}%).")
                        if (t.strong > 0) Quiet("When it was confident enough to suggest, it was right ${t.strongRight} of ${t.strong} times (${t.strongRight * 100 / t.strong}%).")
                    }
                }
            }
            item {
                Panel {
                    Text("Time per photo", style = MaterialTheme.typography.titleMedium)
                    val times = info?.first
                    val stages by load(app) { a -> a.db.setting("stages") ?: "" }
                    if (times == null) Quiet("Known after a scan.") else {
                        // Screenshots are blocked, so the text can be copied instead.
                        val all = listOfNotNull(times, stages?.takeIf { it.isNotEmpty() }?.let { "Stages of the last scan\n$it" }, info?.third?.let { "Graphics chip\n$it" }).joinToString("\n\n")
                        Quiet(all)
                        val context = LocalContext.current
                        TextButton({
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PhotoSort timings", all))
                        }) { Text("Copy") }
                    }
                }
            }
            item {
                Panel {
                    Text("Test the graphics chip", style = MaterialTheme.typography.titleMedium)
                    val doing by app.chipTest.collectAsState()
                    val scanning by app.scan.collectAsState()
                    val found by load(app) { a -> a.db.setting(ChipTest.RESULT) ?: "" }
                    Quiet("Tries every way of using the chip on ${ChipTest.PHOTOS} of your scanned photos and times each one. It takes a few minutes. The result holds only numbers and your phone's model: no photos, names or folders. Nothing is sent anywhere.")
                    val context = LocalContext.current
                    val now = doing
                    when {
                        now != null -> Quiet("Testing: $now")
                        scanning != null -> Quiet("Stop the scan first.")
                        else -> TextButton({ app.testChip() }) { Text("Start test") }
                    }
                    found?.takeIf { it.isNotEmpty() && now == null }?.let { all ->
                        Quiet(all)
                        TextButton({
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PhotoSort chip test", all))
                        }) { Text("Copy test result") }
                    }
                }
            }
            item {
                Panel {
                    Text("Last problem", style = MaterialTheme.typography.titleMedium)
                    val problem by load(app) { a -> a.problems.read() ?: "" }
                    val text = problem
                    if (text.isNullOrEmpty()) Quiet("None noted.") else {
                        Quiet("$text\n\nThis holds no photos, names or folders.")
                        val context = LocalContext.current
                        TextButton({
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PhotoSort problem", text))
                        }) { Text("Copy problem") }
                    }
                }
            }
            item {
                Panel {
                    Text("About", style = MaterialTheme.typography.titleMedium)
                    Quiet("PhotoSort ${BuildConfig.VERSION_NAME}${if ('-' in BuildConfig.VERSION_NAME) "" else " (${app.build})"}, GPL-3.0. Everything runs on this phone, and the app has no internet permission.")
                    ModelFiles.ALL.forEach { Quiet("${it.title}: ${it.licence}") }
                    Quiet("Face grouping is based on ReFra by IacobIacob01, Apache-2.0.")
                    Quiet("LiteRT and OpenCV: Apache-2.0. Place names: GeoNames, CC BY 4.0.")
                }
            }
        }
    }
}

@Composable
private fun Limit(title: String, text: String, value: Float, range: ClosedFloatingPointRange<Float>, onSave: (Float) -> Unit) = Panel {
    var now by remember(value) { mutableFloatStateOf(value) }
    Text("$title: ${"%.2f".format(now)}", style = MaterialTheme.typography.titleMedium)
    Quiet(text)
    Slider(now, { now = Math.round(it * 100) / 100f }, valueRange = range, onValueChangeFinished = { onSave(now) })
}
