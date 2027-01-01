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

/** A project on GitHub whose test builds and releases the Updater reads. Each numbers its pull requests from 1. */
enum class Repo(val path: String, /** What its apps call their build details. */ val buildKey: String) {
    PHOTOSORT("MCRDavid/PhotoSort", "photosort"),
    DOWNLOADSORT("MCRDavid/DownloadSort", "downloadsort"),
    ;

    val downloads get() = "https://github.com/$path/releases/download/"
}

/** An app that the Updater can update, where it comes from and what its APK is called in a release. */
enum class UpdateTarget(val packageName: String, val apkPrefix: String, val title: String, val repo: Repo) {
    PHOTOSORT("uk.daviduk.photosort", "photosort-app-", "PhotoSort", Repo.PHOTOSORT),
    DOWNLOADSORT("uk.daviduk.downloadsort", "downloadsort-app-", "DownloadSort", Repo.DOWNLOADSORT),
    UPDATER("uk.daviduk.photosort.updater", "photosort-updater-", "PhotoSort Updater", Repo.PHOTOSORT),
}

data class ReleaseAsset(val name: String, val url: String, val bytes: Long, val sha256: String)

data class Release(
    val tag: String,
    val prerelease: Boolean,
    /** For test builds, the full commit they were built from. */
    val commit: String,
    val assets: List<ReleaseAsset>,
    /** When it was published, such as "2026-12-31T12:57:59Z". */
    val published: String = "",
) {
    fun apk(target: UpdateTarget) = assets.firstOrNull { it.name.startsWith(target.apkPrefix) }
}

object ReleaseParser {
    /** Reads GitHub's "list releases" answer for [repo]. APKs from elsewhere or without a published SHA-256 are ignored. */
    fun parse(json: String, repo: Repo): List<Release> {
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
                if (!name.endsWith(".apk") || !url.startsWith(repo.downloads) || !SHA.matches(sha)) null
                else ReleaseAsset(name, url, a.optLong("size"), sha.lowercase())
            }
            Release(r.optString("tag_name"), r.optBoolean("prerelease"), r.optString("target_commitish"), assets, r.optString("published_at"))
        }
    }

    /** Reads GitHub's list of open pull requests: what each one is called, by its test build's tag. */
    fun titles(json: String): Map<String, String> {
        val array = JSONArray(json)
        return (0 until array.length()).associate { i ->
            val p = array.getJSONObject(i)
            "pr-${p.getInt("number")}" to p.optString("title").filterNot { it.isISOControl() }.take(100)
        }
    }

    private val SHA = Regex("[0-9a-fA-F]{64}")
}

/** The installed copy of an app. */
data class InstalledBuild(val versionName: String, val commit: String, val isRelease: Boolean, val source: String)

/** How one build on GitHub compares with the installed app. */
enum class Standing { INSTALLED, NEWER_PUSH, OTHER }

object UpdateDecision {
    const val MAIN_TAG = "latest-debug"

    /** Every build of [target] the user can switch to: releases first, then main, then pull requests, newest first. */
    fun choices(releases: List<Release>, target: UpdateTarget): List<Release> {
        fun rank(r: Release) = when { r.tag == MAIN_TAG -> 1; r.tag.startsWith("pr-") -> 2; else -> 0 }
        return releases
            .filter { it.apk(target) != null && (it.tag == MAIN_TAG || PR.matches(it.tag) || !it.prerelease && it.tag.startsWith("v")) }
            .sortedWith { a, b ->
                if (rank(a) != rank(b)) rank(a) - rank(b)
                else if (rank(a) == 2) b.tag.drop(3).toInt().compareTo(a.tag.drop(3).toInt())
                else compareVersions(b.tag, a.tag)
            }
    }

    fun standing(release: Release, build: InstalledBuild?): Standing {
        val tag = when {
            build == null -> null
            build.isRelease -> "v${build.versionName}"
            build.source == "main" -> MAIN_TAG
            else -> build.source
        }
        return when {
            tag != release.tag -> Standing.OTHER
            build!!.isRelease || release.commit.equals(build.commit, ignoreCase = true) -> Standing.INSTALLED
            else -> Standing.NEWER_PUSH
        }
    }

    private val PR = Regex("pr-[0-9]{1,8}")

    /**
     * What to go by for an app that is not installed yet: the same kind of build as the Updater.
     * Its pull request number means nothing in another project, so main is used there.
     */
    fun startingPoint(updater: InstalledBuild, target: UpdateTarget): InstalledBuild = updater.copy(
        versionName = "0", commit = "",
        source = if (updater.isRelease || target.repo == UpdateTarget.UPDATER.repo) updater.source else "main",
    )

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
