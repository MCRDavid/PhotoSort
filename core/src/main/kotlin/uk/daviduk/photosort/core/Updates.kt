package uk.daviduk.photosort.core

import org.json.JSONArray

/*
 * Update decisions, adapted from SwOp's updater (same author, GPL-3.0). Free of Android
 * calls so they can be tested on any computer.
 */

/** Sites the Updater may contact. Checked for the first address and for every redirect. */
object AllowedHosts {
    private val EXACT = setOf("api.github.com", "github.com", "huggingface.co")
    private val SUFFIXES = listOf(".githubusercontent.com", ".hf.co")

    fun check(url: String): Boolean {
        val u = try { java.net.URI(url) } catch (e: Exception) { return false }
        val host = u.host?.lowercase() ?: return false
        return u.scheme.equals("https", ignoreCase = true) && u.userInfo == null &&
            (u.port == -1 || u.port == 443) && (host in EXACT || SUFFIXES.any { host.endsWith(it) })
    }
}

/** An app that the Updater can update, and what its APK is called in a release. */
enum class UpdateTarget(val packageName: String, val apkPrefix: String, val title: String) {
    PHOTOSORT("uk.daviduk.photosort", "photosort-app-", "PhotoSort"),
    UPDATER("uk.daviduk.photosort.updater", "photosort-updater-", "PhotoSort Updater"),
}

data class ReleaseAsset(val name: String, val url: String, val bytes: Long, val sha256: String)

data class Release(
    val tag: String,
    val prerelease: Boolean,
    /** For test builds, the full commit they were built from. */
    val commit: String,
    val assets: List<ReleaseAsset>,
) {
    fun apk(target: UpdateTarget) = assets.firstOrNull { it.name.startsWith(target.apkPrefix) }
}

object ReleaseParser {
    const val DOWNLOAD_PREFIX = "https://github.com/MCRDavid/PhotoSort/releases/download/"

    /** Reads GitHub's "list releases" answer. APKs without a published SHA-256 are ignored. */
    fun parse(json: String): List<Release> {
        val array = JSONArray(json)
        return (0 until array.length()).mapNotNull { i ->
            val r = array.getJSONObject(i)
            if (r.optBoolean("draft")) return@mapNotNull null
            val list = r.optJSONArray("assets") ?: JSONArray()
            val assets = (0 until list.length()).mapNotNull { j ->
                val a = list.getJSONObject(j)
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                val sha = a.optString("digest").removePrefix("sha256:")
                if (!name.endsWith(".apk") || !url.startsWith(DOWNLOAD_PREFIX) || !SHA.matches(sha)) null
                else ReleaseAsset(name, url, a.optLong("size"), sha.lowercase())
            }
            Release(r.optString("tag_name"), r.optBoolean("prerelease"), r.optString("target_commitish"), assets)
        }
    }

    private val SHA = Regex("[0-9a-fA-F]{64}")
}

/** The installed copy of an app. */
data class InstalledBuild(val versionName: String, val commit: String, val isRelease: Boolean, val source: String)

object UpdateDecision {
    const val MAIN_TAG = "latest-debug"

    /** The newer release for [target], or null when up to date or none exists. */
    fun decide(releases: List<Release>, target: UpdateTarget, build: InstalledBuild): Release? {
        if (build.isRelease) {
            return releases
                .filter { !it.prerelease && it.tag.startsWith("v") && it.apk(target) != null }
                .maxWithOrNull { a, b -> compareVersions(a.tag, b.tag) }
                ?.takeIf { compareVersions(it.tag, build.versionName) > 0 }
        }
        // A pull request's test build follows that pull request while it is open, then main.
        val release = releases.firstOrNull { it.tag == build.source && it.tag.startsWith("pr-") }
            ?: releases.firstOrNull { it.tag == MAIN_TAG }
        return release?.takeIf {
            it.apk(target) != null && (build.commit.isEmpty() || !it.commit.equals(build.commit, ignoreCase = true))
        }
    }

    fun compareVersions(a: String, b: String): Int {
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    private fun parts(v: String) = v.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
}
