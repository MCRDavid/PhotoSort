package uk.daviduk.photosort.engine

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import java.io.File
import java.io.IOException
import uk.daviduk.photosort.core.FastExplicit
import uk.daviduk.photosort.core.ModelFile
import uk.daviduk.photosort.core.ModelFiles
import uk.daviduk.photosort.core.UpdateTarget
import uk.daviduk.photosort.core.VerifiedCopy

/**
 * The model files inside PhotoSort. A file is only ever put here by [VerifiedCopy], so a
 * file that is present has already matched its size and SHA-256.
 */
class ModelStore(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "models")

    fun file(model: ModelFile) = File(dir, model.name)
    fun has(model: ModelFile) = file(model).length() == model.bytes
    fun missing(): List<ModelFile> = ModelFiles.ALL.filterNot(::has)
    val ready get() = missing().isEmpty()

    /** The explicit check in the form the graphics chip accepts, or as it came if that cannot be made. */
    fun explicitForGraphics(): File {
        val fast = File(dir, FastExplicit.NAME)
        // 91 MB, and only ever a copy this app made.
        FastExplicit.OLD_NAMES.forEach { File(dir, it).delete() }
        // Only ever put there after its SHA-256 matched.
        if (fast.length() == ModelFiles.EXPLICIT.bytes) return fast
        return try {
            FastExplicit.build(file(ModelFiles.EXPLICIT), context.assets.open("explicit_graph.bin"), fast)
            fast
        } catch (e: IOException) {
            file(ModelFiles.EXPLICIT)
        }
    }

    /** Takes a model file from [source], checking it on the way in. */
    fun import(model: ModelFile, source: java.io.InputStream, onProgress: (Long) -> Unit = {}) =
        source.use { VerifiedCopy.copy(it, file(model), model.bytes, model.sha256, onProgress) }
}

/** What the Updater app says about itself. */
data class UpdaterStatus(val readyModels: Set<String>, val updateReady: Boolean)

/**
 * The only link to PhotoSort Updater. PhotoSort sends fixed questions and nothing about
 * photos. Files from it are not trusted: [ModelStore.import] checks them again.
 */
class UpdaterLink(private val context: Context) {
    private val packageName = UpdateTarget.UPDATER.packageName
    private val uri = Uri.parse("content://$packageName.files")

    /** Installed, and signed with the same key as this app. */
    val installed: Boolean
        get() = context.packageManager.checkSignatures(context.packageName, packageName) == PackageManager.SIGNATURE_MATCH

    val installedButDifferentKey: Boolean
        get() = context.packageManager.checkSignatures(context.packageName, packageName) == PackageManager.SIGNATURE_NO_MATCH

    fun openIntent() = context.packageManager.getLaunchIntentForPackage(packageName)?.takeIf { installed }

    /** Also lets the Updater do its own update check, if the user turned that on there. */
    fun status(): UpdaterStatus? {
        if (!installed) return null
        val b: Bundle = try {
            context.contentResolver.call(uri, "status", null, null)
        } catch (e: Exception) {
            null
        } ?: return null
        return UpdaterStatus(b.getStringArray("models")?.toSet().orEmpty(), b.getBoolean("update"))
    }

    fun fetch(store: ModelStore, model: ModelFile, onProgress: (Long) -> Unit) {
        val input = context.contentResolver.openInputStream(Uri.withAppendedPath(uri, model.name))
            ?: throw IOException("PhotoSort Updater did not provide ${model.title}")
        store.import(model, input, onProgress)
        // The Updater can now free its own copy.
        try { context.contentResolver.call(uri, "imported", model.name, null) } catch (_: Exception) {}
    }
}
