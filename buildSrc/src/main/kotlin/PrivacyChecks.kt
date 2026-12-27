import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** Fails the build when the final merged manifest asks for a banned permission. */
abstract class CheckManifestTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val banned: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val text = manifest.get().asFile.readText()
        val asked = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toSortedSet()
        val found = asked.filter { it in banned.get() }
        if (found.isNotEmpty()) {
            throw GradleException("The merged manifest asks for $found, which this app must never have. See docs/DESIGN.md.")
        }
        report.get().asFile.writeText(asked.joinToString("\n", postfix = "\n"))
    }
}

/** Fails the build when a banned library is in the app, directly or through another library. */
abstract class CheckLibrariesTask : DefaultTask() {
    @get:Input
    abstract val libraries: ListProperty<String>

    @get:Input
    abstract val banned: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val found = libraries.get().filter { lib -> banned.get().any { lib.startsWith(it) } }
        if (found.isNotEmpty()) throw GradleException("Banned libraries in this app: $found. See docs/DESIGN.md.")
        report.get().asFile.writeText(libraries.get().sorted().joinToString("\n", postfix = "\n"))
    }
}
