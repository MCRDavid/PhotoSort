package uk.daviduk.photosort.ui

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.data.Face
import uk.daviduk.photosort.data.Person
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Review

@Composable
private fun FaceThumb(photo: Photo, face: Face, description: String, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, face.id, photo.path) { value = Thumbs.face(photo, face) }
    BitmapBox(bitmap, description, modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)))
}

@Composable
fun PeopleScreen(app: PhotoSortApp, open: (String) -> Unit, back: () -> Unit) {
    val people by load(app) { a ->
        a.db.people().filter { it.faces > 0 }.mapNotNull { p ->
            val face = p.coverFace?.let(a.db::face) ?: return@mapNotNull null
            Triple(p, face, a.db.photo(face.photoId) ?: return@mapNotNull null)
        }
    }
    var selected by remember { mutableStateOf<Set<Long>?>(null) }
    var merging by remember { mutableStateOf(false) }
    val picked = people.orEmpty().map { it.first }.filter { it.id in selected.orEmpty() }
    Page("People", back, bottom = {
        if (selected != null) SelectBar("Merge ${picked.size} people", picked.size >= 2, { selected = null }) { merging = true }
    }) { pad ->
        val list = people ?: return@Page
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Quiet(when {
                        list.isEmpty() -> "No faces yet. They appear after a scan when the same person is in at least two photos."
                        selected != null -> "Tap everyone who is the same person."
                        else -> "Similar faces are grouped here. Name the people you want used for sorting. Private photos are never included."
                    })
                    if (list.size > 1 && selected == null) TextButton({ selected = emptySet() }) { Text("Merge people") }
                }
            }
            items(list, key = { it.first.id }) { (person, face, photo) ->
                val on = selected?.contains(person.id)
                Column(Modifier.clickable {
                    when (on) { null -> open("person:${person.id}"); true -> selected = selected!! - person.id; false -> selected = selected!! + person.id }
                }) {
                    FaceThumb(photo, face, person.name ?: "Unnamed person", if (on == true) Modifier.border(4.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier)
                    Text(person.name ?: "Add a name", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Quiet(count(person.faces, "photo"))
                }
            }
        }
    }
    if (merging) MergePeopleConfirm(picked, { merging = false }) { app.actions.mergePeople(picked.map { it.id }); selected = null }
}

@Composable
private fun MergePeopleConfirm(people: List<Person>, onDismiss: () -> Unit, onMerge: () -> Unit) {
    val names = people.sortedByDescending { it.faces }.mapNotNull { it.name }.distinct()
    Confirm(
        "Same person?",
        "Their faces will be kept together from now on." + when (names.size) {
            0 -> ""
            1 -> " They will be called ${names[0]}."
            else -> " They will be called ${names[0]}. The name ${names.drop(1).joinToString(" and ")} will be dropped."
        } + " There is no undo for this, but you can take out single faces later.",
        "Merge", onDismiss, onMerge,
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PersonScreen(app: PhotoSortApp, id: Long, back: () -> Unit) {
    var dialog by remember { mutableStateOf<String?>(null) }
    /** The faces chosen as someone else, or null when not choosing. */
    var selected by remember { mutableStateOf<Set<Long>?>(null) }
    // Taken out here at once. The list from the database follows a moment later.
    var gone by remember { mutableStateOf(setOf<Long>()) }
    var viewing by remember { mutableStateOf<Pair<Face, Photo>?>(null) }
    var deleting by remember { mutableStateOf<List<Photo>?>(null) }
    var asking by remember { mutableStateOf<Set<Long>?>(null) }
    val scan by app.scan.collectAsState()
    val data by load(app, id) { a ->
        val people = a.db.people()
        val photos = a.db.photosWith(id)
        Triple(people.firstOrNull { it.id == id }, a.db.facesOf(id).mapNotNull { f -> photos[f.photoId]?.let { f to it } }, people.size > 1)
    }
    // Comparing everyone takes a while with thousands of faces, so only when asked for.
    val others by load(app, id, dialog == "merge") { a ->
        if (dialog != "merge") return@load null
        val people = a.db.people()
        a.sorter.peopleByLikeness(id).mapNotNull { (other, _) ->
            val p = people.firstOrNull { it.id == other } ?: return@mapNotNull null
            val face = p.coverFace?.let(a.db::face) ?: return@mapNotNull null
            Triple(p, face, a.db.photo(face.photoId) ?: return@mapNotNull null)
        }
    }
    val person = data?.first
    var mergeWith by remember { mutableStateOf<Person?>(null) }
    // Only photos still waiting to be sorted can go in a group.
    val sortable = data?.second.orEmpty().map { it.second }.distinctBy { it.id }
        .filter { it.review == Review.OPEN && it.queue in setOf(Queue.SUGGESTED, Queue.GROUPED, Queue.UNMATCHED) }
    val shown = remember(data, gone) { data?.second?.filter { it.first.id !in gone } }
    Page(person?.name ?: "Unnamed person", if (selected == null) back else ({ selected = null }), bottom = {
        selected?.let { some ->
            SelectBar("Take out ${count(some.size, "face")}", some.isNotEmpty(), { selected = null }, {
                TextButton({ deleting = shown.orEmpty().filter { it.first.id in some }.map { it.second }.distinctBy { it.id } }, enabled = some.isNotEmpty() && scan == null) { Text("Delete") }
            }) { asking = some }
        }
    }) { pad ->
        val faces = shown ?: return@Page
        if (person == null) { Empty("This person is no longer here."); return@Page }
        LazyVerticalGrid(
            GridCells.Adaptive(96.dp), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    if (selected == null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ dialog = "name" }) { Text(if (person.name == null) "Add a name" else "Change name") }
                        if (data?.third == true) TextButton({ dialog = "merge" }) { Text("Same person as") }
                        if (sortable.isNotEmpty()) TextButton({ dialog = "group" }) { Text("Group ${count(sortable.size, "photo")} to sort") }
                    }
                    Quiet(
                        if (selected == null) "Tap a face to see the whole photo. Hold one, or choose several, to take out faces that are someone else."
                        else "Tap every face that is not ${person.name ?: "this person"}." + if (scan != null) " Stop the scan to delete photos." else "",
                    )
                    if (selected == null && faces.isNotEmpty()) TextButton({ selected = emptySet() }) { Text("Choose several") }
                }
            }
            items(faces, key = { it.first.id }) { (face, photo) ->
                val on = selected?.contains(face.id)
                FaceThumb(
                    photo, face, "Face in ${photo.name}",
                    (if (on == true) Modifier.border(4.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier)
                        .combinedClickable(onLongClickLabel = "Choose", onLongClick = { selected = selected.orEmpty() + face.id }) {
                            when (on) { null -> viewing = face to photo; true -> selected = selected!! - face.id; false -> selected = selected!! + face.id }
                        },
                )
            }
        }
    }
    viewing?.let { (face, _) ->
        // Kept as it was when opened, so "Not them" is always about the face on screen.
        val list = remember(face.id) { shown.orEmpty() }
        if (list.isNotEmpty()) Viewer(
            list.map { it.second }, list.indexOfFirst { it.first.id == face.id }, false,
            more = { n -> TextButton({ viewing = null; asking = setOf(list[n].first.id) }) { Text("Not them") } },
        ) { viewing = null }
    }
    deleting?.let { list -> DeleteConfirm(list, { deleting = null }) { selected = null } }
    asking?.let { ids ->
        Confirm(
            "Not ${person?.name ?: "this person"}?",
            (if (ids.size == 1) "This face will be taken out" else "These ${ids.size} faces will be taken out") + " and not added back to them.",
            "Take out", { asking = null },
        ) { gone = gone + ids; selected = null; app.actions.notThisPerson(ids) }
    }
    mergeWith?.let { other ->
        MergePeopleConfirm(listOfNotNull(person, other), { mergeWith = null }) { app.actions.mergePeople(listOf(id, other.id)); back() }
    }
    when (dialog) {
        "group" -> NameDialog("Name this group", person?.name.orEmpty(), "Group name", "Make group", ::nameNeeded, { dialog = null }, nameIdeas(app, sortable)) { app.actions.makeGroup(it, sortable, false) }
        "name" -> NameDialog("Who is this?", person?.name.orEmpty(), "Name", "Save", { null }, { dialog = null }) { app.actions.namePerson(id, it) }
        "merge" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Same person as") },
            text = {
                Column {
                    Quiet(if (others == null) "Comparing faces" else "Most alike first.")
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(others.orEmpty(), key = { it.first.id }) { (p, face, photo) ->
                            Row(Modifier.fillMaxWidth().clickable { dialog = null; mergeWith = p }.padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                                FaceThumb(photo, face, p.name ?: "Unnamed person", Modifier.size(64.dp))
                                Column { Text(p.name ?: "Unnamed"); Quiet(count(p.faces, "photo")) }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text("Cancel") } },
        )
    }
}
