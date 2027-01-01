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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
    var selected by remember { mutableStateOf<Set<Long>?>(null) }
    var naming by remember { mutableStateOf(false) }
    val picked = data?.first.orEmpty().filter { it.first.id in selected.orEmpty() }
    Page("Groups", back, bottom = {
        if (selected != null) SelectBar("Merge ${picked.size} groups", picked.size >= 2, { selected = null }) { naming = true }
    }) { pad ->
        val (groups, loose) = data ?: return@Page
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column {
                    Quiet(if (selected != null) "Tap the groups that belong together." else "Photos that look alike but do not strongly match a folder you have. Open a group to name it and give it a folder.")
                    if (selected == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ open("pick:0") }) { Text("Make my own group") }
                        if (groups.size > 1) TextButton({ selected = emptySet() }) { Text("Merge groups") }
                    }
                }
            }
            if (groups.isEmpty()) item { Quiet("No proposed groups.") }
            items(groups, key = { it.first.id }) { (g, photos) ->
                val on = selected?.contains(g.id)
                Panel(highlight = on == true, onClick = {
                    when (on) { null -> open("group:${g.id}"); true -> selected = selected!! - g.id; false -> selected = selected!! + g.id }
                }) {
                    Text(g.name, style = MaterialTheme.typography.titleMedium)
                    Quiet(count(photos.size, "photo") + when { on == true -> ", selected"; g.edited -> ", kept as you left it"; else -> "" })
                    Strip(photos)
                }
            }
            if (loose.isNotEmpty() && selected == null) item {
                Panel(onClick = { open("group:0") }) {
                    Text("No match", style = MaterialTheme.typography.titleMedium)
                    Quiet("${count(loose.size, "photo")} not like any folder or group. Open to choose folders by hand.")
                    Strip(loose)
                }
            }
        }
    }
    if (naming) {
        val ids = picked.sortedByDescending { it.second.size }.map { it.first.id }
        val photos = remember(selected) { picked.flatMap { it.second } }
        NameDialog("Name the merged group", picked.maxByOrNull { it.second.size }?.first?.name.orEmpty(), "Group name", "Merge", ::nameNeeded, { naming = false }, nameIdeas(app, photos)) {
            app.actions.mergeGroups(ids, it); selected = null
        }
    }
}

fun nameNeeded(name: String) = if (name.isBlank()) "Enter a name" else null

/** The bar under a list while choosing several things. */
@Composable
fun SelectBar(action: String, enabled: Boolean, onCancel: () -> Unit, more: @Composable () -> Unit = {}, onAction: () -> Unit) = Surface(tonalElevation = 3.dp) {
    Row(Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(), Arrangement.spacedBy(8.dp)) {
        TextButton(onCancel) { Text("Cancel") }
        more()
        Button(onAction, Modifier.weight(1f), enabled = enabled) { Text(action) }
    }
}

/** Chooses photos for a new group (id 0), or to add to a group, with the most alike first. */
@Composable
fun PickScreen(app: PhotoSortApp, groupId: Long, back: () -> Unit) {
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var naming by remember { mutableStateOf(false) }
    // Read once, so photos do not jump about while choosing.
    val data by produceState<Pair<Group?, List<Photo>>?>(null, groupId) {
        value = withContext(Dispatchers.IO) {
            val group = app.db.groups().firstOrNull { it.id == groupId }
            val queues = if (group?.isPrivate == true) arrayOf(Queue.PRIVATE) else arrayOf(Queue.SUGGESTED, Queue.GROUPED, Queue.UNMATCHED)
            val photos = app.db.photosInQueue(*queues).filter { it.review == Review.OPEN && (groupId == 0L || it.groupId != groupId) }
            group to if (group == null) photos.sortedByDescending { it.takenAt ?: it.modified } else app.sorter.byLikeness(photos, app.db.photosInGroup(groupId))
        }
    }
    val photos = data?.second.orEmpty()
    val chosen = remember(selected) { photos.filter { it.id in selected } }
    Page(data?.first?.let { "Add to ${it.name}" } ?: "Make my own group", back, bottom = {
        val n = count(selected.size, "photo")
        SelectBar(if (groupId == 0L) "Group $n" else "Add $n", selected.isNotEmpty(), back) {
            if (groupId == 0L) naming = true else { app.actions.addToGroup(groupId, chosen); back() }
        }
    }) { pad ->
        if (data == null) return@Page
        if (photos.isEmpty()) { Empty("No other photos are waiting to be sorted."); return@Page }
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Quiet(if (groupId == 0L) "Tap the photos you want together, newest first. Hold one to see it full screen." else "Tap the photos to add. The most alike are first. Hold one to see it full screen.")
            }
            items(photos, key = { it.id }) { p ->
                val on = p.id in selected
                PhotoThumb(p, p.isPrivate, Modifier.aspectRatio(1f).selectedBorder(on), among = photos) { selected = if (on) selected - p.id else selected + p.id }
            }
        }
    }
    if (naming) {
        val ideas = nameIdeas(app, chosen)
        NameDialog("Name your group", "", "Group name", "Make group", ::nameNeeded, { naming = false }, ideas) { app.actions.makeGroup(it, chosen, false); back() }
    }
}

@Composable
private fun Modifier.selectedBorder(on: Boolean) = if (on) border(4.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else this

@Composable
private fun Strip(photos: List<Photo>) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    photos.take(4).forEach { PhotoThumb(it, it.isPrivate, Modifier.weight(1f).aspectRatio(1f), viewable = false) }
    repeat(4 - photos.size.coerceAtMost(4)) { Box(Modifier.weight(1f)) }
}

/** One group, or with id 0 the photos that match nothing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupScreen(app: PhotoSortApp, id: Long, open: (String) -> Unit, back: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var viewing by remember { mutableStateOf<Photo?>(null) }
    var deleting by remember { mutableStateOf<List<Photo>?>(null) }
    val scan by app.scan.collectAsState()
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
                    Quiet(if (selected.isEmpty()) "${count(photos.size, "photo")}. Tap photos to select them, or hold one to see it full screen." else "${selected.size} selected")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (selected.isEmpty()) {
                            if (group != null) {
                                Button({ dialog = "folder" }) { Text("Choose a folder") }
                                TextButton({ dialog = "rename" }) { Text("Rename") }
                                TextButton({ open("pick:${group.id}") }) { Text("Add photos") }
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
                            TextButton({ dialog = "new" }) { Text("Make a new group") }
                            if (data?.third.orEmpty().isNotEmpty()) TextButton({ dialog = "send" }) { Text("Move to a group") }
                            if (group != null) TextButton({ work { app.actions.takeOutOfGroup(chosen) } }) { Text("Take out") }
                            TextButton({ work { app.actions.skip(chosen) } }) { Text("Skip") }
                            if (selected.size == 1) TextButton({ viewing = chosen.firstOrNull() }) { Text("View") }
                            TextButton({ deleting = chosen }, enabled = scan == null) { Text(if (scan == null) "Delete" else "Delete (stop the scan first)") }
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
                    Modifier.aspectRatio(1f).selectedBorder(on), among = photos,
                ) { selected = if (on) selected - p.id else selected + p.id }
            }
        }
    }
    viewing?.let { p -> Viewer(photos.ifEmpty { listOf(p) }, photos.indexOfFirst { it.id == p.id }, p.isPrivate) { viewing = null } }
    deleting?.let { list -> DeleteConfirm(list, { deleting = null }) { selected = emptySet() } }
    val close = { dialog = null }
    when (dialog) {
        "folder" -> FolderPicker(app, "Choose a folder", isPrivate, chosen.ifEmpty { photos }, suggestedName = group?.name.orEmpty().takeUnless { it.startsWith("New group") || it.startsWith("Private group") }.orEmpty(), onDismiss = close) { f ->
            val list = chosen.ifEmpty { photos }
            work { app.actions.change(list, f) }
            scope.launch { snackbar.showSnackbar("${count(list.size, "photo")} approved for ${f.name}. Move them from ${if (isPrivate) "the private queue" else "Suggestions"}.") }
        }
        "rename" -> NameDialog("Rename group", group?.name.orEmpty(), "Group name", "Save", ::nameNeeded, close, nameIdeas(app, photos)) { n -> work { app.actions.renameGroup(id, n) } }
        "merge" -> MergeDialog("Merge into", data?.third.orEmpty(), close) { into -> work { app.actions.mergeGroups(listOf(into.id, id), into.name) }; back() }
        "send" -> MergeDialog("Move to", data?.third.orEmpty(), close) { into -> val list = chosen; work { app.actions.addToGroup(into.id, list) } }
        "new" -> {
            val list = remember { chosen }
            NameDialog("Name the new group", "", "Group name", "Make group", ::nameNeeded, close, nameIdeas(app, list)) { n -> work { app.actions.makeGroup(n, list, isPrivate) } }
        }
    }
}

@Composable
private fun MergeDialog(title: String, groups: List<Group>, onDismiss: () -> Unit, onPick: (Group) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { LazyColumn { items(groups, key = { it.id }) { g -> TextButton({ onDismiss(); onPick(g) }) { Text(g.name) } } } },
    confirmButton = {},
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
)
