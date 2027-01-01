package uk.daviduk.photosort

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import uk.daviduk.photosort.core.CrashReport

/**
 * Why PhotoSort last stopped by itself, for Settings. Only kinds of error and names from the
 * program's own code are kept: an error's message can hold a photo's path, so it is left out.
 */
class Problems(private val context: Context, private val build: String) {
    private val file = File(context.filesDir, "last-problem.txt")

    /** Notes a crash before Android closes the app. */
    fun watch() {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            note("crashed", e)
            next?.uncaughtException(thread, e)
        }
    }

    fun note(what: String, e: Throwable) {
        try { file.writeText("${time(System.currentTimeMillis())}, PhotoSort $build $what\n${describe(e)}") } catch (_: Throwable) {}
    }

    /** What is known, newest first, or null when all is well. Android remembers a few by itself. */
    fun read(): String? {
        val own = if (file.exists()) file.readText() else null
        val android = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8)
            .mapNotNull { e -> kind(e.reason)?.let { "${time(e.timestamp)}, $it" + (if (e.pss > 0) ", using ${e.pss / 1024} MB" else "") + when (e.reason) {
                ApplicationExitInfo.REASON_ANR -> stuckAt(e)
                ApplicationExitInfo.REASON_CRASH_NATIVE -> crashedAt(e)
                else -> ""
            } } }
            .take(3)
        return (listOfNotNull(own) + if (android.isEmpty()) emptyList() else listOf("Android's own notes\n" + android.joinToString("\n")))
            .joinToString("\n\n").ifEmpty { null }
    }

    private fun kind(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "stopped responding"
        ApplicationExitInfo.REASON_CRASH -> "crashed"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed in a model or chip library"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "closed because the phone ran out of memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed for using too much"
        ApplicationExitInfo.REASON_SIGNALED -> "closed by the phone"
        else -> null
    }

    /** Which part of which library, from the report Android kept. */
    private fun crashedAt(e: ApplicationExitInfo): String = try {
        e.traceInputStream?.use { CrashReport.summary(it.readNBytes(MAX_REPORT)) }?.let { "\n" + it.prependIndent("  ") }
            ?: "\n  Android kept no report"
    } catch (_: Exception) { "" }

    /** What the screen's own thread was waiting for. */
    private fun stuckAt(e: ApplicationExitInfo): String = try {
        val lines = e.traceInputStream?.bufferedReader()?.useLines { all ->
            all.dropWhile { !it.startsWith("\"main\"") }.drop(1).takeWhile { it.isNotBlank() }.map { it.trim() }.filter { it.startsWith("at ") }.take(12).toList()
        }
        lines.orEmpty().joinToString("") { "\n  $it" }
    } catch (_: Exception) { "" }

    private fun time(at: Long) = DateTimeFormatter.ofPattern("d MMM HH:mm").format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

    companion object {
        private const val MAX_REPORT = 20_000_000

        fun describe(e: Throwable): String = generateSequence(e) { it.cause }.take(3).joinToString("\ncaused by ") { t ->
            t.javaClass.name + t.stackTrace.take(12).joinToString("") { "\n  at $it" }
        }
    }
}
