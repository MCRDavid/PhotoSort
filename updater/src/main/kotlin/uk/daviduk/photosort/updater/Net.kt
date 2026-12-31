package uk.daviduk.photosort.updater

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import uk.daviduk.photosort.core.AllowedHosts
import uk.daviduk.photosort.core.Release
import uk.daviduk.photosort.core.ReleaseParser
import uk.daviduk.photosort.core.VerifiedCopy

/**
 * The only network code in the project. Anonymous HTTPS requests to a fixed list of sites:
 * no account, token or identifier is sent. Blocking: use a background thread.
 */
object Net {
    private const val RELEASES = "https://api.github.com/repos/MCRDavid/PhotoSort/releases?per_page=30"
    private const val MAX_LIST_BYTES = 5_000_000

    private const val PULLS = "https://api.github.com/repos/MCRDavid/PhotoSort/pulls?state=open&per_page=50"

    fun releases(): List<Release> = ReleaseParser.parse(read(RELEASES))

    /** What each open pull request is called, by tag. */
    fun titles(): Map<String, String> = ReleaseParser.titles(read(PULLS))

    private fun read(url: String): String = open(url, "application/vnd.github+json") { conn ->
        val out = java.io.ByteArrayOutputStream()
        conn.inputStream.use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_LIST_BYTES) throw IOException("GitHub's answer was unexpectedly large")
            }
        }
        out.toString("UTF-8")
    }

    /** Downloads to [target]. The file is kept only if its size and SHA-256 are exactly right. */
    fun download(url: String, target: File, bytes: Long, sha256: String, onProgress: (Long) -> Unit) =
        open(url, "*/*") { conn -> VerifiedCopy.copy(conn.inputStream, target, bytes, sha256, onProgress) }

    /** Follows redirects by hand, so every address is checked against the list first. */
    private fun <T> open(start: String, accept: String, use: (HttpURLConnection) -> T): T {
        var url = start
        repeat(6) {
            if (!AllowedHosts.check(url)) throw IOException("Blocked an address that is not on the list")
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("User-Agent", "PhotoSort-Updater")
                conn.setRequestProperty("Accept", accept)
                when (val code = conn.responseCode) {
                    200 -> return use(conn)
                    301, 302, 303, 307, 308 -> {
                        val next = conn.getHeaderField("Location") ?: throw IOException("A redirect went nowhere")
                        url = URL(URL(url), next).toString()
                    }
                    403, 429 -> throw IOException("The site is limiting requests. Try again in an hour.")
                    else -> throw IOException("The site answered $code")
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    fun online(context: Context) = has(context, NetworkCapabilities.NET_CAPABILITY_INTERNET)
    fun unmetered(context: Context) = has(context, NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

    private fun has(context: Context, capability: Int): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork ?: return false)?.hasCapability(capability) == true
    }
}
