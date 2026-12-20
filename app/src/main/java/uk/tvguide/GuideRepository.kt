package uk.tvguide

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset

/** Downloads Freeview listings for today and tomorrow, and keeps them on disk. */
class GuideRepository(context: Context) {
    private val http = CachedHttp(File(context.cacheDir, "freeview"))

    /** Thrown when nothing could be downloaded and nothing was cached. */
    class NoListings(cause: Throwable) : IOException("Couldn't download the TV listings", cause)

    suspend fun load(nid: Int, forceRefresh: Boolean = false): List<ListedChannel> = withContext(Dispatchers.IO) {
        http.prune(3 * DAY_MS)
        val today = LocalDate.now(ZoneOffset.UTC)
        var lastError: Throwable? = null
        val parsed = listOf(today, today.plusDays(1)).mapNotNull { day ->
            try {
                val start = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
                val body = http.get(
                    "https://www.freeview.co.uk/api/tv-guide?nid=$nid&start=$start",
                    maxAgeMs = MAX_AGE_MS,
                    forceRefresh = forceRefresh,
                ) { if (FreeviewParser.parse(it).isEmpty()) throw IOException("No channels in response") }
                FreeviewParser.parse(body)
            } catch (e: Exception) {
                lastError = e
                null
            }
        }
        if (parsed.isEmpty()) throw NoListings(lastError ?: IOException("empty"))
        FreeviewParser.merge(parsed)
    }

    private companion object {
        const val MAX_AGE_MS = 6 * 60 * 60 * 1000L
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
