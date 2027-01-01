package uk.daviduk.photosort.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.data.Folder
import uk.daviduk.photosort.data.Group
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Review
import uk.daviduk.photosort.move.MoveResult

fun describe(r: MoveResult): String = buildString {
    append(if (r.moved == 0) "Nothing was moved." else "Moved ${count(r.moved, "photo")}.")
    if (r.problems.isNotEmpty()) append(" ${count(r.problems.size, "photo")} stayed put. ${r.problems.first()}")
}

private class Section(val key: String, val title: String, val group: Group?, val hasTarget: Boolean, val photos: List<Photo>)
private class ReviewData(val sections: List<Section>, val folders: Map<Long, Folder>, val approved: List<Photo>)

/** Suggestions, or the private queue. Approving marks a photo; moving is a separate, confirmed step. */
@Composable
fun ReviewScreen(app: PhotoSortApp, isPrivate: Boolean, open: (String) -> Unit, back: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var show by rememberSaveable { mutableStateOf(Review.OPEN) }
    var picking by remember { mutableStateOf<List<Photo>?>(null) }
    var confirming by remember { mutableStateOf(false) }
    val scan by app.scan.collectAsState()
    val data by load(app, show) { a ->
        val folders = a.db.folders().associateBy { it.id }
        val groups = a.db.groups().associateBy { it.id }
        val all = a.db.photosInQueue(*(if (isPrivate) arrayOf(Queue.PRIVATE) else arrayOf(Queue.SUGGESTED)))
        val shown = all.filter { it.review == show }
        val byTarget = shown.filter { it.target != null }.groupBy { it.target!! }
            .map { (id, p) -> Section("f$id", folders[id]?.name ?: "Folder", null, true, p) }.sortedByDescending { it.photos.size }
        val rest = shown.filter { it.target == null }
        val byGroup = rest.filter { it.groupId != null }.groupBy { it.groupId!! }
            .map { (id, p) -> Section("g$id", groups[id]?.name ?: "Group", groups[id], false, p) }
        val none = rest.filter { it.groupId == null }
        ReviewData(
            byTarget + byGroup + if (none.isEmpty()) emptyList() else listOf(Section("none", "No match", null, false, none)),
            folders, a.db.approved().filter { it.isPrivate == isPrivate },
        )
    }

    fun change(photos: List<Photo>, f: Folder) = scope.launch(Dispatchers.IO) { app.actions.change(photos, f) }

    Page(
        if (isPrivate) "Private queue" else "Suggestions", back, snackbar,
        bottom = {
            val n = data?.approved?.size ?: 0
            if (n > 0) Surface(tonalElevation = 3.dp) {
                Button({ confirming = true }, Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(), enabled = scan == null) {
                    Text(if (scan == null) "Move ${count(n, "approved photo")}" else "Stop the scan to move photos")
                }
            }
        },
    ) { pad ->
        val d = data ?: return@Page
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Review.OPEN to "To review", Review.APPROVED to "Approved", Review.SKIPPED to "Skipped").forEach { (r, t) ->
                        FilterChip(show == r, { show = r }, { Text(t) })
                    }
                }
            }
            if (isPrivate) item { Quiet("Compared with your private folders only. No face matching or names are used here.") }
            if (d.sections.isEmpty()) item {
                Quiet(when (show) {
                    Review.OPEN -> "Nothing to review. Run a scan, or check the other lists."
                    Review.APPROVED -> "Nothing approved yet."
                    Review.SKIPPED -> "Nothing skipped."
                })
            }
            for (s in d.sections) {
                item(key = s.key) { SectionHeader(s, show, app, open) { picking = it } }
                items(s.photos, key = { it.id }) { p -> PhotoRow(app, p, s.photos, d.folders, isPrivate) { picking = listOf(p) } }
            }
            item { HorizontalDivider(Modifier.padding(bottom = 24.dp)) }
        }
    }

    picking?.let { photos ->
        FolderPicker(app, if (photos.size == 1) "Choose a folder" else "Choose a folder for ${count(photos.size, "photo")}", isPrivate, photos, onDismiss = { picking = null }) { change(photos, it) }
    }
    if (confirming) data?.let { d ->
        val lines = d.approved.groupBy { it.target }.entries.joinToString("\n") { (id, p) ->
            "${p.size} to ${d.folders[id]?.let { shortPath(it.path) }}" + if (d.folders[id]?.let { File(it.path).exists() } == false) " (new folder)" else ""
        }
        Confirm("Move ${count(d.approved.size, "photo")}?", "$lines\n\nDates and photo details stay the same. You can undo this.", "Move photos", { confirming = false }) {
            scope.launch {
                val result = app.actions.moveApproved(d.approved)
                if (snackbar.showSnackbar(describe(result), if (result.moved > 0) "Undo" else null, withDismissAction = true) == SnackbarResult.ActionPerformed) {
                    val undone = app.actions.undo(withContext(Dispatchers.IO) { app.db.moves(result.batch) })
                    snackbar.showSnackbar("Put back ${count(undone.moved, "photo")}." + (undone.problems.firstOrNull()?.let { " $it" } ?: ""))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SectionHeader(s: Section, show: Review, app: PhotoSortApp, open: (String) -> Unit, pick: (List<Photo>) -> Unit) =
    Column(Modifier.padding(top = 8.dp)) {
        Text(s.title, style = MaterialTheme.typography.titleLarge)
        Quiet(count(s.photos.size, "photo"))
        if (show == Review.OPEN) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.hasTarget) FilledTonalButton({ app.actions.approve(s.photos) }) { Text("Approve all") }
            TextButton({ pick(s.photos) }) { Text(if (s.hasTarget) "Change all" else "Choose a folder for all") }
            if (s.group != null) TextButton({ open("group:${s.group.id}") }) { Text("Edit group") }
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoRow(app: PhotoSortApp, p: Photo, among: List<Photo>, folders: Map<Long, Folder>, isPrivate: Boolean, change: () -> Unit) = Panel {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PhotoThumb(p, isPrivate, Modifier.size(96.dp), among = among)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val target = p.target?.let(folders::get)
            if (target != null) Text(target.name, style = MaterialTheme.typography.titleMedium)
            when {
                p.chosen != null -> Quiet("You chose this folder")
                p.suggested != null -> {
                    Text("${(p.confidence * 100).toInt()}% confident", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Quiet(p.reason)
                }
                isPrivate -> Quiet("No private folder is a strong match")
            }
            if (isPrivate && p.privacy == null && p.explicit != null) Quiet("Explicit score ${(p.explicit * 100).toInt()}%")
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val one = listOf(p)
        if (p.review == Review.OPEN) {
            if (p.target != null) Button({ app.actions.approve(one) }) { Text("Approve") }
            TextButton(change) { Text("Change") }
            TextButton({ app.actions.skip(one) }) { Text("Skip") }
        } else TextButton({ app.actions.reopen(one) }) { Text(if (p.review == Review.APPROVED) "Take back approval" else "Review again") }
        TextButton({ app.actions.setPrivate(one, !isPrivate) }) { Text(if (isPrivate) "Not private" else "Make private") }
    }
}
