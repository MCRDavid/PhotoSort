package uk.daviduk.photosort.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.data.Group
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Review

@Composable
fun GroupsScreen(app: PhotoSortApp, open: (String) -> Unit, back: () -> Unit) {
    val data by load(app) { a ->
        a.db.groups().filter { !it.isPrivate }.map { g -> g to a.db.photosInGroup(g.id).filter { it.review == Review.OPEN } }
            .filter { it.second.isNotEmpty() }.sortedByDescending { it.second.size } to
            a.db.photosInQueue(Queue.UNMATCHED).filter { it.review == Review.OPEN }
    }
    Page("New groups", back) { pad ->
        val (groups, loose) = data ?: return@Page
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Quiet("Photos that look alike but do not strongly match a folder you have. Open a group to name it and give it a folder.") }
            if (groups.isEmpty()) item { Quiet("No proposed groups.") }
            items(groups, key = { it.first.id }) { (g, photos) ->
                Panel(onClick = { open("group:${g.id}") }) {
                    Text(g.name, style = MaterialTheme.typography.titleMedium)
                    Quiet(count(photos.size, "photo"))
                    Strip(photos)
                }
            }
            if (loose.isNotEmpty()) item {
                Panel(onClick = { open("group:0") }) {
                    Text("No match", style = MaterialTheme.typography.titleMedium)
                    Quiet("${count(loose.size, "photo")} not like any folder or group. Open to choose folders by hand.")
                    Strip(loose)
                }
            }
        }
    }
}

@Composable
private fun Strip(photos: List<Photo>) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    photos.take(4).forEach { PhotoThumb(it, it.isPrivate, Modifier.weight(1f).aspectRatio(1f), viewable = false) }
    repeat(4 - photos.size.coerceAtMost(4)) { Box(Modifier.weight(1f)) }
}

/** One group, or with id 0 the photos that match nothing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupScreen(app: PhotoSortApp, id: Long, back: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var viewing by remember { mutableStateOf<Photo?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val data by load(app, id) { a ->
        val group = a.db.groups().firstOrNull { it.id == id }
        val photos = if (id == 0L) a.db.photosInQueue(Queue.UNMATCHED) else a.db.photosInGroup(id)
        Triple(group, photos.filter { it.review == Review.OPEN }, a.db.groups().filter { it.id != id && it.isPrivate == group?.isPrivate })
    }
    val group = data?.first
    val photos = data?.second.orEmpty()
    val isPrivate = group?.isPrivate == true
    val chosen = photos.filter { it.id in selected }
    fun work(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { block() }; selected = emptySet() }

    Page(group?.name ?: if (id == 0L) "No match" else "Group", back, snackbar) { pad ->
        if (data == null) return@Page
        if (photos.isEmpty()) { Empty("Nothing left here."); return@Page }
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Quiet(if (selected.isEmpty()) "${count(photos.size, "photo")}. Tap photos to select them." else "${selected.size} selected")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (selected.isEmpty()) {
                            if (group != null) {
                                Button({ dialog = "folder" }) { Text("Choose a folder") }
                                TextButton({ dialog = "rename" }) { Text("Rename") }
                                if (data?.third.orEmpty().isNotEmpty()) TextButton({ dialog = "merge" }) { Text("Merge") }
                                TextButton({
                                    scope.launch {
                                        val parts = withContext(Dispatchers.IO) { app.actions.autoSplit(group.id) }
                                        snackbar.showSnackbar(if (parts < 2) "These photos are too alike to split." else "Split into $parts groups.")
                                    }
                                }) { Text("Split") }
                                TextButton({ work { app.actions.rejectGroup(group.id) }; back() }) { Text("Reject group") }
                            }
                        } else {
                            Button({ dialog = "folder" }) { Text("Choose a folder") }
                            TextButton({ work { app.actions.splitOut(id, chosen, isPrivate) } }) { Text("Make a new group") }
                            TextButton({ work { app.actions.skip(chosen) } }) { Text("Skip") }
                            if (selected.size == 1) TextButton({ viewing = chosen.firstOrNull() }) { Text("View") }
                            TextButton({ selected = emptySet() }) { Text("Clear") }
                        }
                        if (selected.size < photos.size) TextButton({ selected = photos.map { it.id }.toSet() }) { Text("Select all") }
                    }
                }
            }
            items(photos, key = { it.id }) { p ->
                val on = p.id in selected
                PhotoThumb(
                    p, p.isPrivate,
                    Modifier.aspectRatio(1f).then(if (on) Modifier.border(4.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier),
                ) { selected = if (on) selected - p.id else selected + p.id }
            }
        }
    }
    viewing?.let { Viewer(it, it.isPrivate) { viewing = null } }
    val close = { dialog = null }
    when (dialog) {
        "folder" -> FolderPicker(app, "Choose a folder", isPrivate, suggestedName = group?.name.orEmpty().takeUnless { it.startsWith("New group") || it.startsWith("Private group") }.orEmpty(), onDismiss = close) { f ->
            val list = chosen.ifEmpty { photos }
            work { app.actions.change(list, f) }
            scope.launch { snackbar.showSnackbar("${count(list.size, "photo")} approved for ${f.name}. Move them from ${if (isPrivate) "the private queue" else "Suggestions"}.") }
        }
        "rename" -> NameDialog("Rename group", group?.name.orEmpty(), "Group name", "Save", { if (it.isBlank()) "Enter a name" else null }, close) { n -> work { app.actions.renameGroup(id, n) } }
        "merge" -> MergeDialog(data?.third.orEmpty(), close) { into -> work { app.actions.mergeGroups(id, into.id) }; back() }
    }
}

@Composable
private fun MergeDialog(groups: List<Group>, onDismiss: () -> Unit, onPick: (Group) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Merge into") },
    text = { LazyColumn { items(groups, key = { it.id }) { g -> TextButton({ onDismiss(); onPick(g) }) { Text(g.name) } } } },
    confirmButton = {},
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
)
