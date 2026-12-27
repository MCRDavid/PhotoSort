package uk.daviduk.photosort.data

/** User choices, with safe defaults. */
class Settings(private val db: Db) {
    /** Medium + high at or above this is treated as explicit. */
    var explicitLimit: Float
        get() = db.setting("explicit_limit")?.toFloatOrNull() ?: 0.5f
        set(v) = db.setSetting("explicit_limit", v.coerceIn(0.05f, 0.95f).toString())

    /** Confidence needed before an existing folder is suggested. */
    var strongMatch: Float
        get() = db.setting("strong_match")?.toFloatOrNull() ?: 0.7f
        set(v) = db.setSetting("strong_match", v.coerceIn(0.4f, 0.95f).toString())

    /** Average similarity needed to group photos together. */
    var groupSimilarity: Float
        get() = db.setting("group_similarity")?.toFloatOrNull() ?: uk.daviduk.photosort.core.PhotoClusterer.DEFAULT_THRESHOLD
        set(v) = db.setSetting("group_similarity", v.coerceIn(0.6f, 0.95f).toString())

    /** Where new folders are made. */
    var newFolderParent: String?
        get() = db.setting("new_folder_parent")
        set(v) = db.setSetting("new_folder_parent", v ?: "")
}
