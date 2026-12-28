package uk.daviduk.photosort.ui

import android.graphics.Bitmap
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonScreen(app: PhotoSortApp, id: Long, back: () -> Unit) {
    var dialog by remember { mutableStateOf<String?>(null) }
    var wrong by remember { mutableStateOf<Face?>(null) }
    val data by load(app, id) { a ->
        val people = a.db.people()
        val others = a.sorter.peopleByLikeness(id).mapNotNull { (other, _) ->
            val p = people.firstOrNull { it.id == other } ?: return@mapNotNull null
            val face = p.coverFace?.let(a.db::face) ?: return@mapNotNull null
            Triple(p, face, a.db.photo(face.photoId) ?: return@mapNotNull null)
        }
        Triple(people.firstOrNull { it.id == id }, a.db.facesOf(id).mapNotNull { f -> a.db.photo(f.photoId)?.let { f to it } }, others)
    }
    val person = data?.first
    var mergeWith by remember { mutableStateOf<Person?>(null) }
    // Only photos still waiting to be sorted can go in a group.
    val sortable = data?.second.orEmpty().map { it.second }.distinctBy { it.id }
        .filter { it.review == Review.OPEN && it.queue in setOf(Queue.SUGGESTED, Queue.GROUPED, Queue.UNMATCHED) }
    Page(person?.name ?: "Unnamed person", back) { pad ->
        val faces = data?.second ?: return@Page
        if (person == null) { Empty("This person is no longer here."); return@Page }
        LazyVerticalGrid(
            GridCells.Adaptive(96.dp), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ dialog = "name" }) { Text(if (person.name == null) "Add a name" else "Change name") }
                        if (data?.third.orEmpty().isNotEmpty()) TextButton({ dialog = "merge" }) { Text("Same person as") }
                        if (sortable.isNotEmpty()) TextButton({ dialog = "group" }) { Text("Group ${count(sortable.size, "photo")} to sort") }
                    }
                    Quiet("Tap a face that is someone else.")
                }
            }
            items(faces, key = { it.first.id }) { (face, photo) ->
                FaceThumb(photo, face, "Face in ${photo.name}", Modifier.clickable { wrong = face })
            }
        }
    }
    wrong?.let { f ->
        Confirm("Not ${person?.name ?: "this person"}?", "This face will be taken out and not added back to them.", "Take out", { wrong = null }) { app.actions.notThisPerson(f.id) }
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
                    Quiet("Most alike first.")
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(data?.third.orEmpty(), key = { it.first.id }) { (p, face, photo) ->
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
