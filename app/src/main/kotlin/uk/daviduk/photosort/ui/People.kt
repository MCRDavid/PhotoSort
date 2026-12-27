package uk.daviduk.photosort.ui

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.data.Face
import uk.daviduk.photosort.data.Photo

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
    Page("People", back) { pad ->
        val list = people ?: return@Page
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Quiet(if (list.isEmpty()) "No faces yet. They appear after a scan when the same person is in at least two photos." else "Name the people you want used for sorting. Unnamed faces are ignored. Private photos are never included.")
            }
            items(list, key = { it.first.id }) { (person, face, photo) ->
                Column(Modifier.clickable { open("person:${person.id}") }) {
                    FaceThumb(photo, face, person.name ?: "Unnamed person", Modifier)
                    Text(person.name ?: "Add a name", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Quiet(count(person.faces, "photo"))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonScreen(app: PhotoSortApp, id: Long, back: () -> Unit) {
    var dialog by remember { mutableStateOf<String?>(null) }
    var wrong by remember { mutableStateOf<Face?>(null) }
    val data by load(app, id) { a ->
        val people = a.db.people()
        Triple(people.firstOrNull { it.id == id }, a.db.facesOf(id).mapNotNull { f -> a.db.photo(f.photoId)?.let { f to it } }, people.filter { it.id != id && it.name != null })
    }
    val person = data?.first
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
    when (dialog) {
        "name" -> NameDialog("Who is this?", person?.name.orEmpty(), "Name", "Save", { null }, { dialog = null }) { app.actions.namePerson(id, it) }
        "merge" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Same person as") },
            text = {
                LazyColumn {
                    items(data?.third.orEmpty(), key = { it.id }) { p ->
                        TextButton({ dialog = null; app.actions.mergePeople(id, p.id); back() }) { Text(p.name!!) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text("Cancel") } },
        )
    }
}
