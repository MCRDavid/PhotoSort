package uk.daviduk.photosort.updater

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import rikka.shizuku.Shizuku
import uk.daviduk.photosort.core.InstalledBuild
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.core.Standing
import uk.daviduk.photosort.core.UpdateDecision
import uk.daviduk.photosort.core.UpdateTarget

class MainActivity : ComponentActivity() {
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colours = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFFF2BD7D), onPrimary = Color(0xFF452B00), background = Color(0xFF141210), surface = Color(0xFF141210))
            else lightColorScheme(primary = Color(0xFF7A4B12), background = Color(0xFFFBF9F6), surface = Color(0xFFFBF9F6), surfaceContainerHighest = Color(0xFFF1EBE3))
            MaterialTheme(colours) { Screen(resumes) }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes++
        Updates.noticeInstall()
        Updates.checkIfDue()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen(resumed: Int) {
        val state by Updates.state.collectAsState()
        var confirm by remember { mutableStateOf<String?>(null) }
        var chosen by remember { mutableStateOf<AppUpdate?>(null) }
        var mode by remember { mutableStateOf(Updates.mode) }
        val wanted = remember(state.version, resumed) { Updates.wanted() }
        val missing = remember(state, resumed) { Updates.APPS.filter { Updates.installed(it) == null } }
        val megabytes = wanted.sumOf { it.bytes } / 1_000_000

        Scaffold(topBar = { TopAppBar({ Text("PhotoSort Updater") }) }) { pad ->
            LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("Downloads models and updates for PhotoSort and DownloadSort. This app can go online but cannot see your photos or files.") }
                state.busy?.let { busy ->
                    item {
                        Block {
                            Text(busy)
                            state.progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth()); Text("${(p * 100).toInt()}%") }
                                ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                state.message?.let { item { Block { Text(it) } } }
                // Once checked, an app without a main version yet can still be picked from its list of versions.
                items(missing.filter { t -> state.updates.none { it.target == t } && !state.checked }, key = { "find ${it.name}" }) { t ->
                    Block {
                        Text("${t.title} is not installed", style = MaterialTheme.typography.titleMedium)
                        Text("This app can download and install it for you.")
                        Button({ Updates.check() }, enabled = state.busy == null) { Text("Find ${t.title}") }
                    }
                }
                state.saved?.let { target ->
                    item {
                        Block {
                            Text("Finish installing ${target.title}${state.savedTag?.let { ", ${buildName(it)}" }.orEmpty()}", style = MaterialTheme.typography.titleMedium)
                            Text("Tap ${DownloadsCopy.nameFor(target)} in Downloads. Android then asks whether to install it. The first time, it may ask you to allow installs from your file app.")
                            Button({ try { DownloadsCopy.open(this@MainActivity) } catch (_: Exception) {} }) { Text("Open Downloads") }
                        }
                    }
                }
                items(state.updates, key = { it.target.name }) { u ->
                    val fresh = Updates.installed(u.target) == null
                    Block {
                        Text(if (fresh) "Install ${u.target.title}" else "Update for ${u.target.title}", style = MaterialTheme.typography.titleMedium)
                        Text("${buildName(u.tag)}, ${(u.asset.bytes / 1_000_000).coerceAtLeast(1)} MB")
                        val again = state.saved == u.target
                        val label = if (again) "Download again" else if (Updates.shizukuReady()) (if (fresh) "Install" else "Update") else "Download"
                        if (again) TextButton({ chosen = u; confirm = "update" }, enabled = state.busy == null) { Text(label) }
                        else Button({ chosen = u; confirm = "update" }, enabled = state.busy == null) { Text(label) }
                        if (Updates.shizukuNeedsPermission()) TextButton({ try { Shizuku.requestPermission(1) } catch (_: Throwable) {} }) { Text("Use Shizuku to install in one tap") }
                    }
                }
                // Only PhotoSort has models so far. Left out for somebody who only has DownloadSort.
                if (UpdateTarget.PHOTOSORT !in missing || UpdateTarget.DOWNLOADSORT in missing) item {
                    Block {
                        Text("Models for PhotoSort", style = MaterialTheme.typography.titleMedium)
                        ModelFiles.ALL.forEach { m ->
                            Text("${m.title}: " + when {
                                Updates.hasModel(m) -> "ready for PhotoSort"
                                Updates.wasImported(m) -> "in PhotoSort"
                                else -> "${(m.bytes / 1_000_000).coerceAtLeast(1)} MB to download"
                            })
                        }
                        if (wanted.isNotEmpty()) Button({ confirm = "models" }, enabled = state.busy == null) { Text("Download $megabytes MB") }
                        else {
                            packageManager.getLaunchIntentForPackage(UpdateTarget.PHOTOSORT.packageName)?.let { i -> Button({ startActivity(i) }) { Text("Open PhotoSort") } }
                            if (ModelFiles.ALL.any(Updates::wasImported)) TextButton({ Updates.forgetImports() }) { Text("Download the models again") }
                        }
                    }
                }
                items(Updates.APPS, key = { "versions ${it.name}" }) { t ->
                    Block {
                        val now = remember(state, resumed) { Updates.build(t.packageName) }
                        Text("Versions of ${t.title}", style = MaterialTheme.typography.titleMedium)
                        Text("Switch whenever you like. What you did in ${t.title} stays. It then gets updates for the version you picked.")
                        val choices = state.choices.filter { it.target == t }
                        if (choices.isEmpty() && state.checked) Text("GitHub has none yet.")
                        else if (choices.isEmpty()) OutlinedButton({ Updates.check() }, enabled = state.busy == null) { Text("Show versions") }
                        choices.forEach { c ->
                            HorizontalDivider()
                            val r = c.release
                            val standing = UpdateDecision.standing(r, now)
                            Text(buildName(r.tag) + if (c.title.isEmpty()) "" else ": ${c.title}", fontWeight = FontWeight.SemiBold)
                            Text(listOfNotNull(
                                "Build ${r.commit.take(7)}".takeIf { r.prerelease }, whenBuilt(r.published),
                                when (standing) { Standing.INSTALLED -> "installed"; Standing.NEWER_PUSH -> "installed, with an update ready"; Standing.OTHER -> null },
                            ).joinToString(", "))
                            if (standing != Standing.INSTALLED) OutlinedButton({
                                chosen = AppUpdate(t, r.tag, r.apk(t)!!)
                                confirm = if (standing == Standing.OTHER && now != null) "switch" else "update"
                            }, enabled = state.busy == null) { Text(when { now == null -> "Install"; standing == Standing.OTHER -> "Switch to this"; else -> "Update" }) }
                        }
                    }
                }
                item {
                    Block {
                        Text("Updates", style = MaterialTheme.typography.titleMedium)
                        UpdateTarget.entries.forEach { t -> Text("${t.title}: ${Updates.build(t.packageName)?.let(::describe) ?: "not installed"}") }
                        OutlinedButton({ Updates.check() }, enabled = state.busy == null) { Text("Check now") }
                    }
                }
                item {
                    Block {
                        Text("Check for updates by itself", style = MaterialTheme.typography.titleMedium)
                        Text("Checks when you open this app or PhotoSort. GitHub sees your IP address, as any website does. Nothing is installed until you agree.")
                        CheckMode.entries.forEach { m ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(mode == m, { mode = m; Updates.mode = m }); Text(m.title)
                            }
                        }
                    }
                }
            }
        }
        val mobile = if (Net.unmetered(this)) "" else " You are not on Wi-Fi, so this may use your mobile data."
        when (confirm) {
            "models" -> Ask("Download $megabytes MB?", "From Hugging Face and GitHub. Each file is checked against its SHA-256 before it is kept.$mobile", "Download", { confirm = null }) {
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                }
                DownloadService.start(this)
            }
            "switch" -> chosen?.let { u ->
                Ask("Switch ${u.target.title} to ${buildName(u.tag)}?", "${u.asset.bytes / 1_000_000} MB from GitHub. It is checked first, then ${if (Updates.shizukuReady()) "installed through Shizuku" else "saved to your Downloads for you to open"}. A scan stops, and carries on from there when you start it again.$mobile", if (Updates.shizukuReady()) "Download and switch" else "Download", { confirm = null }) { Updates.install(u) }
            }
            "update" -> chosen?.let { u ->
                Ask(if (u.target in missing) "Install ${u.target.title}?" else "Update ${u.target.title}?", "${u.asset.bytes / 1_000_000} MB from GitHub. It is checked first, then ${if (Updates.shizukuReady()) "installed through Shizuku" else "saved to your Downloads for you to open"}.$mobile", if (Updates.shizukuReady()) "Download and install" else "Download", { confirm = null }) { Updates.install(u) }
            }
        }
    }

    private fun buildName(tag: String) = when {
        tag == UpdateDecision.MAIN_TAG -> "Main version"
        tag.startsWith("pr-") -> "PR ${tag.drop(3)}"
        else -> "Release $tag"
    }

    private fun describe(b: InstalledBuild) = when {
        b.isRelease -> "release ${b.versionName}"
        b.source == "main" -> "main version, build ${b.commit.take(7)}"
        b.source.startsWith("pr-") -> "PR ${b.source.drop(3)}, build ${b.commit.take(7)}"
        else -> "${b.source} build"
    }

    private fun whenBuilt(published: String) = try {
        DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.UK).format(Instant.parse(published).atZone(ZoneId.systemDefault()))
    } catch (_: Exception) { null }

    @Composable
    private fun Block(content: @Composable ColumnScope.() -> Unit) = Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }

    @Composable
    private fun Ask(title: String, text: String, action: String, close: () -> Unit, go: () -> Unit) = AlertDialog(
        onDismissRequest = close, title = { Text(title) }, text = { Text(text) },
        confirmButton = { Button({ close(); go() }) { Text(action) } }, dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
