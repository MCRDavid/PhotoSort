package uk.daviduk.photosort.core

/** Rules for where a file may go. The file system calls themselves are in the app. */
object MovePlanner {
    private val PHOTO_TYPES = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "dng", "bmp")

    fun isPhoto(name: String): Boolean =
        !name.startsWith(".") && name.substringAfterLast('.', "").lowercase() in PHOTO_TYPES

    /** [name], or the same name with a number added when it is already [taken]. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        var i = 1
        while (true) {
            val candidate = "$stem ($i)$ext"
            if (!taken(candidate)) return candidate
            i++
        }
    }

    /** Null when [name] is usable as a new folder name, otherwise a plain reason. */
    fun folderNameProblem(name: String): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "Enter a name"
            n.length > 100 -> "That name is too long"
            n.startsWith(".") -> "A name starting with a dot would be hidden"
            n.endsWith(".") -> "A name cannot end with a dot"
            n.any { it in "/\\:*?\"<>|" || it.isISOControl() } -> "A name cannot contain / \\ : * ? \" < > |"
            else -> null
        }
    }
}
