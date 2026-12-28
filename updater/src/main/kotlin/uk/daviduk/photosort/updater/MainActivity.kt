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
import androidx.compose.ui.unit.dp
import rikka.shizuku.Shizuku
import uk.daviduk.photosort.core.ModelFiles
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
        val missing = remember(state, resumed) { Updates.installed(UpdateTarget.PHOTOSORT) == null }
        val canPrompt = remember(resumed) { PromptInstaller.allowed(this) }
        val megabytes = wanted.sumOf { it.bytes } / 1_000_000

        Scaffold(topBar = { TopAppBar({ Text("PhotoSort Updater") }) }) { pad ->
            LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("Downloads models and updates for PhotoSort. This app can go online but cannot see your photos or files.") }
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
                if (missing && state.updates.none { it.target == UpdateTarget.PHOTOSORT }) item {
                    Block {
                        Text("PhotoSort is not installed", style = MaterialTheme.typography.titleMedium)
                        Text("This app can download and install it for you.")
                        Button({ Updates.check() }, enabled = state.busy == null) { Text("Find PhotoSort") }
                    }
                }
                items(state.updates, key = { it.target.name }) { u ->
                    val fresh = Updates.installed(u.target) == null
                    Block {
                        Text(if (fresh) "Install ${u.target.title}" else "Update for ${u.target.title}", style = MaterialTheme.typography.titleMedium)
                        Text("Build ${u.tag}, ${(u.asset.bytes / 1_000_000).coerceAtLeast(1)} MB")
                        when {
                            Updates.shizukuReady() || canPrompt ->
                                Button({ chosen = u; confirm = "update" }, enabled = state.busy == null) { Text(if (fresh) "Install" else "Update") }
                            else -> {
                                Text("Android needs your permission once before this app can install others. Turn on \"Allow from this source\", then come back.")
                                Button({
                                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                                }) { Text("Open the setting") }
                                if (Updates.shizukuNeedsPermission()) TextButton({ try { Shizuku.requestPermission(1) } catch (_: Throwable) {} }) { Text("Use Shizuku instead") }
                                TextButton({ startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.asset.url))) }) { Text("Download in browser") }
                            }
                        }
                    }
                }
                item {
                    Block {
                        Text("Models", style = MaterialTheme.typography.titleMedium)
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
                item {
                    Block {
                        Text("Updates", style = MaterialTheme.typography.titleMedium)
                        UpdateTarget.entries.forEach { t -> Text("${t.title}: ${Updates.installed(t)?.versionName ?: "not installed"}") }
                        OutlinedButton({ Updates.check() }, enabled = state.busy == null) { Text("Check now") }
                    }
                }
                item {
                    Block {
                        Text("Check for updates by itself", style = MaterialTheme.typography.titleMedium)
                        Text("Checks when you open either app. GitHub sees your IP address, as any website does. Nothing is installed until you agree.")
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
            "update" -> chosen?.let { u ->
                Ask(if (missing && u.target == UpdateTarget.PHOTOSORT) "Install ${u.target.title}?" else "Update ${u.target.title}?", "${u.asset.bytes / 1_000_000} MB from GitHub. It is checked first, then ${if (Updates.shizukuReady()) "installed through Shizuku" else "Android asks you to confirm"}.$mobile", "Download and install", { confirm = null }) { Updates.install(u) }
            }
        }
    }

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
