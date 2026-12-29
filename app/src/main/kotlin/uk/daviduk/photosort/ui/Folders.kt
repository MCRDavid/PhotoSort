package uk.daviduk.photosort.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.data.Folder
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.scan.Folders
import uk.daviduk.photosort.scan.FoundFolder

@Composable
fun FoldersScreen(app: PhotoSortApp, back: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scan by app.scan.collectAsState()
    var search by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<FoundFolder?>(null) }
    var confirm by remember { mutableStateOf<Pair<FoundFolder, Folder>?>(null) }
    // Walking the storage is slow, so it is done once. Roles are read on every change.
    val found by androidx.compose.runtime.produceState<List<FoundFolder>?>(null, confirm == null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Folders.find() }
    }
    val roles by load(app) { a -> a.db.folders().associate { it.path to it.role } }

    Page("Folders", back, snackbar) { pad ->
        val list = found; val known = roles
        if (list == null || known == null) { Empty("Looking for folders with photos"); return@Page }
        val shown = list.filter { (hidden || !it.hidden || known[it.path].let { r -> r != null && r != Role.NONE }) && it.path.contains(search, true) }
            .sortedBy { known[it.path] == null || known[it.path] == Role.NONE }
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Quiet("Sort from: photos here get suggestions. Learn from: already sorted, used as examples. Private: like Learn from, but only for private photos, with no face matching.")
                    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Find a folder") }, singleLine = true)
                    FilterChip(hidden, { hidden = !hidden }, { Text("Show hidden folders") })
                }
            }
            if (shown.isEmpty()) item { Quiet("No folders with photos found.") }
            items(shown, key = { it.path }) { f ->
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.path.substringAfterLast('/'), style = MaterialTheme.typography.titleMedium)
                            Quiet("${count(f.photos, "photo")} in ${shortPath(f.path)}")
                        }
                        RoleChip(known[f.path] ?: Role.NONE) { app.actions.setRole(f.path, it) }
                    }
                    TextButton({ moving = f }, enabled = scan == null) { Text("Move all photos to another folder") }
                }
            }
        }
    }
    moving?.let { f ->
        FolderPicker(app, "Move ${count(f.photos, "photo")} to", false, except = f.path, onDismiss = { moving = null }) { confirm = f to it }
    }
    confirm?.let { (from, to) ->
        Confirm(
            "Move this folder's photos?",
            "${count(from.photos, "photo")} will move from ${shortPath(from.path)} to ${shortPath(to.path)}. Videos and other files stay where they are, and the old folder is kept. You can undo this.",
            "Move photos", { confirm = null },
        ) { scope.launch { snackbar.showSnackbar(describe(app.actions.moveFolder(from.path, to))) } }
    }
}

@Composable
private fun RoleChip(role: Role, onPick: (Role) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    FilterChip(role != Role.NONE, { open = true }, { Text(role.title) })
    DropdownMenu(open, { open = false }) {
        Role.entries.forEach { r -> DropdownMenuItem({ Text(r.title) }, { open = false; onPick(r) }) }
    }
}
