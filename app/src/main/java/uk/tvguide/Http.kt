package uk.tvguide

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Plain HTTP GETs with an on-disk cache, for the listings feeds. */
class CachedHttp(private val dir: File) {
    init {
        dir.mkdirs()
    }

    /**
     * Returns the body for [url], from the cache if it's younger than [maxAgeMs].
     * If the download fails, an older cached copy is used when there is one.
     * [validate] can reject a response (by throwing) so it isn't cached.
     */
    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxAgeMs: Long,
        forceRefresh: Boolean = false,
        validate: (String) -> Unit = {},
    ): String {
        val file = File(dir, sha1(url) + ".json")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < maxAgeMs
        if (fresh && !forceRefresh) return file.readText()
        return try {
            val body = download(url, headers)
            validate(body)
            file.writeText(body)
            body
        } catch (e: Exception) {
            if (file.exists()) file.readText() else throw e
        }
    }

    /** Deletes cached files older than [ageMs]. */
    fun prune(ageMs: Long) {
        val cutoff = System.currentTimeMillis() - ageMs
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    private fun download(url: String, headers: Map<String, String>): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        try {
            if (conn.responseCode == 204) return "" // "No content", e.g. a search with no results
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} from ${URL(url).host}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha1(s: String) =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    }
}
