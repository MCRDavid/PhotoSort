package uk.daviduk.photosort.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import uk.daviduk.photosort.PhotoSortApp
import uk.daviduk.photosort.core.MovePlanner
import uk.daviduk.photosort.data.Face
import uk.daviduk.photosort.data.Folder
import uk.daviduk.photosort.data.Photo
import uk.daviduk.photosort.data.Queue
import uk.daviduk.photosort.data.Role
import uk.daviduk.photosort.engine.PhotoReader
import uk.daviduk.photosort.scan.Folders

/** Loads from the database now and again after every change. Null while loading. */
@Composable
fun <T> load(app: PhotoSortApp, vararg keys: Any?, read: (PhotoSortApp) -> T): State<T?> {
    val change by app.changes.collectAsState()
    return produceState<T?>(null, change, *keys) { value = withContext(Dispatchers.IO) { read(app) } }
}

fun count(n: Int, one: String, many: String = one + "s") = if (n == 1) "1 $one" else "%,d $many".format(n)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    bottom: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    if (onBack != null) BackHandler(onBack = onBack)
    val app = LocalContext.current.applicationContext as PhotoSortApp
    LaunchedEffect(snackbar) {
        app.notices.collect { n ->
            if (snackbar.showSnackbar(n.text, if (n.undo != null) "Undo" else null, withDismissAction = true) == SnackbarResult.ActionPerformed) n.undo?.let(app.actions::undoDelete)
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (onBack != null) TextButton(onBack) { Text("Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = bottom,
        content = content,
    )
}

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, highlight: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colours = CardDefaults.cardColors(
        containerColor = if (highlight) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
    )
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
    if (onClick != null) Card(onClick, modifier.fillMaxWidth(), colors = colours, content = body)
    else Card(modifier.fillMaxWidth(), colors = colours, content = body)
}

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Empty(text: String) = Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Quiet(text) }

@OptIn(ExperimentalCoroutinesApi::class)
object Thumbs {
    private val dispatcher = Dispatchers.IO.limitedParallelism(3)
    private val cache = object : LruCache<String, Bitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    fun clear() = cache.evictAll()

    /** [blur] keeps only a few pixels, so the real picture is never on screen or in the cache. */
    suspend fun load(photo: Photo, side: Int, blur: Boolean): Bitmap? = cached("${photo.path}|${photo.modified}|$side|$blur") {
        val full = PhotoReader.decode(File(photo.path), side)
        if (!blur) full else {
            val tiny = Bitmap.createScaledBitmap(full, 7, 7, true)
            full.recycle()
            Bitmap.createScaledBitmap(tiny, 120, 120, true)
        }
    }

    suspend fun face(photo: Photo, face: Face): Bitmap? = cached("face|${face.id}|${photo.path}") {
        val full = PhotoReader.decode(File(photo.path), 1024)
        val w = (face.right - face.left) * full.width; val h = (face.bottom - face.top) * full.height
        val side = (maxOf(w, h) * 1.4f).toInt().coerceIn(1, minOf(full.width, full.height))
        val x = ((face.left + face.right) / 2 * full.width - side / 2f).toInt().coerceIn(0, full.width - side)
        val y = ((face.top + face.bottom) / 2 * full.height - side / 2f).toInt().coerceIn(0, full.height - side)
        Bitmap.createScaledBitmap(Bitmap.createBitmap(full, x, y, side, side), 192, 192, true)
    }

    private suspend fun cached(key: String, make: () -> Bitmap): Bitmap? = cache.get(key) ?: withContext(dispatcher) {
        try { make().also { cache.put(key, it) } } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
    }
}

@Composable
fun BitmapBox(bitmap: Bitmap?, description: String, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = scale)
    }
}

/**
 * A photo thumbnail. Private photos are always blurred. Tap for the viewer, or hold when a tap does
 * something else. The viewer swipes through [among], the photos shown together with this one.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoThumb(photo: Photo, isPrivate: Boolean, modifier: Modifier = Modifier, viewable: Boolean = true, among: List<Photo> = listOf(photo), onClick: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(null, photo.path, photo.modified, isPrivate) { value = Thumbs.load(photo, 320, isPrivate) }
    BitmapBox(
        bitmap, if (isPrivate) "Private photo, blurred" else photo.name,
        modifier.clip(RoundedCornerShape(10.dp)).then(
            if (onClick != null || viewable) Modifier.combinedClickable(
                role = SemanticsRole.Button, onLongClickLabel = "Full screen", onLongClick = { open = true },
            ) { onClick?.invoke() ?: run { open = true } } else Modifier,
        ),
    )
    if (open) Viewer(among, among.indexOfFirst { it.id == photo.id }, isPrivate) { open = false }
}

/** Asks before moving photos to the bin. */
@Composable
fun DeleteConfirm(photos: List<Photo>, onDismiss: () -> Unit, onDone: () -> Unit = {}) {
    val app = LocalContext.current.applicationContext as PhotoSortApp
    Confirm(
        "Delete ${count(photos.size, "photo")}?",
        "${if (photos.size == 1) "It goes" else "They go"} to PhotoSort's bin and can be put back from Moves and undo, until you empty the bin.",
        "Delete", onDismiss,
    ) { app.actions.delete(photos); onDone() }
}

/**
 * Full screen photo, starting at number [start] of [photos]. Swipe left or right for the others.
 * Each private one stays blurred until the user asks to see that one. [more] adds buttons for the
 * photo with the number it is given.
 */
@Composable
fun Viewer(photos: List<Photo>, start: Int, isPrivate: Boolean, more: @Composable (Int) -> Unit = {}, onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext as PhotoSortApp
    val scan by app.scan.collectAsState()
    // As it was when opened, so photos do not change places while swiping.
    val list = remember { photos }
    val pager = rememberPagerState(start.coerceIn(0, list.lastIndex)) { list.size }
    var deleting by remember { mutableStateOf<Photo?>(null) }
    var shown by remember { mutableStateOf(setOf<Long>()) }
    fun canShow(p: Photo) = !(isPrivate || p.isPrivate) || p.id in shown
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 1) { n ->
                val photo = list[n]
                val show = canShow(photo)
                val bitmap by produceState<Bitmap?>(null, photo.path, show) { value = Thumbs.load(photo, if (show) 2048 else 320, !show) }
                BitmapBox(bitmap, if (show) photo.name else "Private photo, blurred", Modifier.fillMaxSize(), if (show) ContentScale.Fit else ContentScale.Crop)
            }
            // The buttons are for the photo that has come to rest, never one still sliding in.
            val n = pager.settledPage
            val photo = list[n]
            val still = !pager.isScrollInProgress
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp)) {
                Text(if (canShow(photo)) photo.name else "Private photo", maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (list.size > 1) Quiet("${n + 1} of ${list.size}. Swipe for the next one.")
                if (scan != null) Quiet("Stop the scan to delete photos.")
                Row {
                    if (!canShow(photo)) TextButton({ shown = shown + photo.id }, enabled = still) { Text("Show") }
                    if (still) more(n)
                    TextButton({ deleting = photo }, enabled = scan == null && still) { Text("Delete") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClose) { Text("Close") }
                }
            }
        }
        deleting?.let { DeleteConfirm(listOf(it), { deleting = null }, onClose) }
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { Button({ onDismiss(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
)

@Composable
fun NameDialog(
    title: String, start: String, label: String, action: String, problem: (String) -> String?,
    onDismiss: () -> Unit, ideas: List<String> = emptyList(), onDone: (String) -> Unit,
) {
    var text by remember { mutableStateOf(start) }
    val wrong = problem(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    text, { text = it }, label = { Text(label) }, singleLine = true,
                    isError = text.isNotEmpty() && wrong != null,
                    supportingText = { if (text.isNotEmpty() && wrong != null) Text(wrong) },
                )
                Ideas(ideas.filter { it != text }) { text = it }
            }
        },
        confirmButton = { Button({ onDismiss(); onDone(text) }, enabled = wrong == null) { Text(action) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Suggested names to tap. Shows nothing when there are none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Ideas(ideas: List<String>, title: String = "Ideas from these photos", onPick: (String) -> Unit) {
    if (ideas.isEmpty()) return
    Quiet(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ideas.forEach { SuggestionChip({ onPick(it) }, { Text(it) }) } }
}

/** Name suggestions for [photos], worked out off the main thread. */
@Composable
fun nameIdeas(app: PhotoSortApp, photos: List<Photo>): List<String> {
    val ideas by produceState(emptyList<String>(), photos) { value = withContext(Dispatchers.IO) { app.sorter.nameIdeas(photos) } }
    return ideas
}

/** Picks an existing folder or names a new one. [photos] are what the folder is for. */
@Composable
fun FolderPicker(
    app: PhotoSortApp, title: String, privateOnly: Boolean, photos: List<Photo> = emptyList(), suggestedName: String = "",
    except: String? = null, onDismiss: () -> Unit, onPick: (Folder) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf<String?>(null) }
    val ideas = (listOf(suggestedName) + nameIdeas(app, photos)).filter { it.isNotEmpty() }.distinct()
    var makePrivate by remember { mutableStateOf(privateOnly) }
    val folders by load(app) { a ->
        val known = a.db.folders()
        val roles = known.associateBy { it.path }
        val onPhone = Folders.find().filter { !it.hidden || roles[it.path]?.role == Role.PRIVATE }.map { roles[it.path] ?: Folder(-1, it.path, Role.NONE) }
        (known.filter { it.role == Role.LEARN || it.role == Role.PRIVATE } + onPhone).distinctBy { it.path }
            .filter { it.path != except && (!privateOnly || it.role == Role.PRIVATE) }
            .sortedWith(compareBy({ it.role == Role.NONE || it.role == Role.SORT }, { it.name.lowercase() }))
    }
    naming?.let { start ->
        val parent = app.settings.newFolderParent?.ifEmpty { null } ?: File(Folders.root, "Pictures").path
        NameDialog(
            "New folder in ${File(parent).name}", start, "Folder name", "Use this folder",
            { n -> MovePlanner.folderNameProblem(n) }, { naming = null }, ideas,
        ) { onDismiss(); onPick(app.actions.newFolder(parent, it, makePrivate)) }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Find a folder") }, singleLine = true)
                if (!privateOnly) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(makePrivate, { makePrivate = it }); Text("Make a new folder private")
                }
                Ideas(ideas, "New folder ideas") { naming = it }
                TextButton({ naming = "" }) { Text(if (makePrivate) "New private folder" else "New folder") }
                val list = folders
                if (list == null) Quiet("Loading folders") else LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(list.filter { it.path.contains(search, ignoreCase = true) }, key = { it.path }) { f ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                onDismiss()
                                onPick(if (f.id >= 0) f else Folder(app.db.folderId(f.path), f.path, Role.NONE))
                            }.padding(vertical = 10.dp),
                        ) {
                            Text(f.name + if (f.role == Role.PRIVATE) " (private)" else "")
                            Text(shortPath(f.path), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

fun shortPath(path: String) = path.removePrefix(Folders.root.path).removePrefix("/").ifEmpty { "Phone storage" }

val Photo.isPrivate get() = queue == Queue.PRIVATE
