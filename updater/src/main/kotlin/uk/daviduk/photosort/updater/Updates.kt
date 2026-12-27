package uk.daviduk.photosort.updater

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import uk.daviduk.photosort.core.InstalledBuild
import uk.daviduk.photosort.core.ModelFile
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.core.ReleaseAsset
import uk.daviduk.photosort.core.UpdateDecision
import uk.daviduk.photosort.core.UpdateTarget
import uk.daviduk.photosort.core.VerifiedCopy

enum class CheckMode(val title: String) { NEVER("Never"), WIFI("On Wi-Fi only"), ANY("On Wi-Fi and mobile data") }

class AppUpdate(val target: UpdateTarget, val tag: String, val asset: ReleaseAsset)

data class UpdaterState(
    val busy: String? = null,
    /** 0 to 1, or null when unknown. */
    val progress: Float? = null,
    val message: String? = null,
    val updates: List<AppUpdate> = emptyList(),
    val checked: Boolean = false,
    /** Goes up when files change, so the screen looks again. */
    val version: Int = 0,
)

/** Model downloads and app updates. Nothing is installed until the user confirms. */
object Updates {
    val state = MutableStateFlow(UpdaterState())
    private lateinit var context: Context
    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var job: Job? = null
    private val prefs get() = context.getSharedPreferences("updater", Context.MODE_PRIVATE)

    fun init(app: Context) { context = app }

    var mode: CheckMode
        get() = prefs.getString("mode", null)?.let { m -> CheckMode.entries.firstOrNull { it.name == m } } ?: CheckMode.WIFI
        set(v) = prefs.edit().putString("mode", v.name).apply()

    // Models

    fun modelFile(m: ModelFile) = File(File(context.noBackupFilesDir, "models"), m.name)
    fun hasModel(m: ModelFile) = modelFile(m).length() == m.bytes
    /** PhotoSort has taken its own checked copy, so this one can go. */
    fun modelImported(m: ModelFile) {
        prefs.edit().putBoolean("done_${m.name}", true).apply()
        modelFile(m).delete()
        state.value = state.value.copy(version = state.value.version + 1)
    }
    fun wasImported(m: ModelFile) = prefs.getBoolean("done_${m.name}", false) && installed(UpdateTarget.PHOTOSORT) != null
    fun wanted() = ModelFiles.ALL.filter { !hasModel(it) && !wasImported(it) }
    /** For when PhotoSort was reinstalled and lost its copies. */
    fun forgetImports() {
        prefs.edit().apply { ModelFiles.ALL.forEach { remove("done_${it.name}") } }.apply()
        state.value = state.value.copy(version = state.value.version + 1)
    }

    /** Runs inside [DownloadService], so a long download survives leaving the app. */
    fun downloadModels(onEnd: () -> Unit) {
        if (job?.isActive == true) return onEnd()
        job = scope.launch {
            try {
                val list = wanted()
                val total = list.sumOf { it.bytes }
                var before = 0L
                for (m in list) {
                    var shown = -1L
                    Net.download(m.url, modelFile(m), m.bytes, m.sha256) { done ->
                        val percent = (before + done) * 100 / total
                        if (percent != shown) {
                            shown = percent
                            set("Downloading ${m.title}", percent / 100f)
                        }
                    }
                    before += m.bytes
                    state.value = state.value.copy(version = state.value.version + 1)
                }
                end("All models are downloaded and checked. Open PhotoSort to finish.")
            } catch (e: Exception) {
                end("The download stopped: ${e.message}. Files already finished are kept.")
            } finally {
                onEnd()
            }
        }
    }

    // App updates

    fun checkIfDue() {
        if (mode == CheckMode.NEVER || job?.isActive == true || !Net.online(context)) return
        if (mode == CheckMode.WIFI && !Net.unmetered(context)) return
        val wait = if (build(context.packageName)?.isRelease == false) 15 * 60_000L else 12 * 3600_000L
        val since = System.currentTimeMillis() - prefs.getLong("last_check", 0)
        if (state.value.checked && since in 0 until wait) return
        check()
    }

    fun check() {
        if (job?.isActive == true) return
        job = scope.launch {
            set("Checking GitHub", null)
            try {
                val releases = Net.releases()
                prefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
                val found = UpdateTarget.entries.mapNotNull { t ->
                    val build = build(t.packageName) ?: return@mapNotNull null
                    UpdateDecision.decide(releases, t, build)?.let { AppUpdate(t, it.tag, it.apk(t)!!) }
                }
                state.value = state.value.copy(updates = found, checked = true)
                end(if (found.isEmpty()) "Both apps are up to date." else null)
            } catch (e: Exception) {
                end("Could not check for updates: ${e.message}")
            }
        }
    }

    /** Call only after the user confirmed. Needs Shizuku; see [shizukuReady]. */
    fun install(update: AppUpdate) {
        if (job?.isActive == true) return
        job = scope.launch {
            val file = File(context.cacheDir, "update.apk")
            try {
                Net.download(update.asset.url, file, update.asset.bytes, update.asset.sha256) {
                    set("Downloading ${update.target.title}", it.toFloat() / update.asset.bytes)
                }
                problemWith(file, update.target)?.let { file.delete(); return@launch end(it) }
                set("Installing ${update.target.title}", null)
                ShizukuInstaller.install(update.target.packageName, file, InstallResultReceiver.sender(context, update.target))
            } catch (e: Throwable) {
                end("The update was not installed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                file.delete()
            }
        }
    }

    fun installEnded(target: UpdateTarget?, problem: String?) {
        if (problem == null) state.value = state.value.copy(updates = state.value.updates.filter { it.target != target })
        end(if (problem == null) "${target?.title ?: "The app"} was updated." else "The update was not installed: $problem")
    }

    fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    fun shizukuNeedsPermission(): Boolean = try {
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    /** Same app, same signing key as this app, and not older. Null when all is well. */
    private fun problemWith(apk: File, target: UpdateTarget): String? {
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val new = pm.getPackageArchiveInfo(apk.path, flags) ?: return "The download is not a valid app."
        if (new.packageName != target.packageName) return "The download is a different app, so it was rejected."
        val mine = signers(pm.getPackageInfo(context.packageName, flags))
        if (mine.isEmpty() || signers(new) != mine) return "The download is signed with a different key, so it was rejected."
        val old = installed(target)
        if (old != null && new.longVersionCode < old.longVersionCode) return "The download is older than the installed app."
        return null
    }

    private fun signers(info: PackageInfo): Set<String> {
        val signing = info.signingInfo ?: return emptySet()
        val certs = if (signing.hasMultipleSigners()) signing.apkContentsSigners.orEmpty()
        else signing.signingCertificateHistory.orEmpty().takeLast(1).toTypedArray()
        return certs.map { VerifiedCopy.hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
    }

    fun installed(target: UpdateTarget): PackageInfo? = try {
        context.packageManager.getPackageInfo(target.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
    } catch (e: PackageManager.NameNotFoundException) { null }

    private fun build(packageName: String): InstalledBuild? {
        val target = UpdateTarget.entries.firstOrNull { it.packageName == packageName } ?: return null
        val info = installed(target) ?: return null
        val meta = info.applicationInfo?.metaData
        val source = meta?.getString("photosort.source") ?: "release"
        return InstalledBuild(info.versionName.orEmpty(), meta?.getString("photosort.commit").orEmpty().removePrefix("sha-"), source == "release", source)
    }

    private fun set(busy: String, progress: Float?) { state.value = state.value.copy(busy = busy, progress = progress, message = null) }
    private fun end(message: String?) { state.value = state.value.copy(busy = null, progress = null, message = message) }
}
