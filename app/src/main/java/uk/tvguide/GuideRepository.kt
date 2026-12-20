package uk.tvguide

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset

/** Downloads Freeview listings for today and tomorrow, and keeps them on disk. */
class GuideRepository(context: Context) {
    private val dir = File(context.cacheDir, "guide").apply { mkdirs() }

    /** Thrown when nothing could be downloaded and nothing was cached. */
    class NoListings(cause: Throwable) : IOException("Couldn't download the TV listings", cause)

    suspend fun load(nid: Int, forceRefresh: Boolean = false): List<ListedChannel> = withContext(Dispatchers.IO) {
        val today = LocalDate.now(ZoneOffset.UTC)
        val days = listOf(today, today.plusDays(1))
        cleanUp(days.map { fileFor(nid, it) }.toSet())
        var lastError: Throwable? = null
        val parsed = days.mapNotNull { day ->
            try {
                FreeviewParser.parse(fetchDay(nid, day, forceRefresh))
            } catch (e: Exception) {
                lastError = e
                null
            }
        }
        if (parsed.isEmpty()) throw NoListings(lastError ?: IOException("empty"))
        FreeviewParser.merge(parsed)
    }

    private fun fetchDay(nid: Int, day: LocalDate, forceRefresh: Boolean): String {
        val file = fileFor(nid, day)
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
        if (fresh && !forceRefresh) return file.readText()
        return try {
            val start = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
            val body = download("https://www.freeview.co.uk/api/tv-guide?nid=$nid&start=$start")
            FreeviewParser.parse(body).ifEmpty { throw IOException("No channels in response") }
            file.writeText(body)
            body
        } catch (e: Exception) {
            if (file.exists()) file.readText() else throw e
        }
    }

    private fun download(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} from Freeview")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun fileFor(nid: Int, day: LocalDate) = File(dir, "freeview_${nid}_$day.json")

    private fun cleanUp(keep: Set<File>) {
        dir.listFiles()?.filter { it !in keep }?.forEach { it.delete() }
    }

    private companion object {
        const val MAX_AGE_MS = 6 * 60 * 60 * 1000L
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    }
}
