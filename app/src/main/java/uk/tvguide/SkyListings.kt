package uk.tvguide

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Parses Sky's guide feed (awk.epgsky.com, the feed behind sky.com's TV guide). */
object SkyParser {
    /** sid -> programmes, from a /hawk/linear/schedule response. */
    fun parseSchedule(json: String): Map<String, List<Programme>> {
        val out = HashMap<String, List<Programme>>()
        val schedule = JSONObject(json).optJSONArray("schedule") ?: return out
        for (i in 0 until schedule.length()) {
            val s = schedule.optJSONObject(i) ?: continue
            val sid = s.optString("sid")
            val events = s.optJSONArray("events") ?: continue
            out[sid] = (0 until events.length()).mapNotNull { j ->
                val e = events.optJSONObject(j) ?: return@mapNotNull null
                val start = e.optLong("st", -1).takeIf { it > 0 } ?: return@mapNotNull null
                val length = e.optLong("d", -1).takeIf { it > 0 } ?: return@mapNotNull null
                Programme(
                    title = e.optString("t").ifEmpty { "Unknown" },
                    subtitle = null,
                    description = e.optString("sy").ifEmpty { null },
                    imageUrl = e.optString("programmeuuid").ifEmpty { null }
                        ?.let { "https://images.metadata.sky.com/pd-image/$it/16-9/640" },
                    start = start * 1000,
                    end = (start + length) * 1000,
                )
            }
        }
        return out
    }

    /** (sid, name) pairs from a /hawk/linear/services response. */
    fun parseServices(json: String): List<Pair<String, String>> {
        val arr = JSONObject(json).optJSONArray("services") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val s = arr.optJSONObject(i) ?: return@mapNotNull null
            val sid = s.optString("sid").ifEmpty { return@mapNotNull null }
            val name = s.optString("t").ifEmpty { return@mapNotNull null }
            sid to name
        }
    }
}

/** Downloads listings for NOW's channels from Sky's guide feed. */
class SkyListings(context: Context) {
    private val http = CachedHttp(File(context.cacheDir, "sky"))
    private val headers = mapOf("X-SkyOTT-Territory" to "GB")

    suspend fun load(groups: List<NowGroup>, forceRefresh: Boolean): List<ListedChannel> =
        withContext(Dispatchers.IO) {
            if (groups.isEmpty()) return@withContext emptyList()
            val providerOf = groups.flatMap { g -> g.channels.map { it to g.provider } }.toMap()
            val channels = providerOf.keys.toList()
            http.prune(3 * DAY_MS)
            // Channels without a known id, or whose id returns nothing, are looked up by name.
            val sids = channels.associateWith { it.sid }.toMutableMap()
            var schedules = fetchSchedules(sids.values.filterNotNull(), forceRefresh)
            val missing = channels.filter { schedules[sids[it]].isNullOrEmpty() && it.match != null }
            if (missing.isNotEmpty()) {
                val services = try {
                    loadServices()
                } catch (e: Exception) {
                    Log.w("TvGuide", "Couldn't load Sky's channel list", e)
                    emptyList()
                }
                val found = missing.mapNotNull { ch ->
                    services.firstOrNull { (_, name) -> ch.match!!.containsMatchIn(name) }?.let { ch to it.first }
                }
                found.forEach { (ch, sid) -> sids[ch] = sid }
                if (found.isNotEmpty()) schedules = schedules + fetchSchedules(found.map { it.second }, forceRefresh)
            }
            channels.mapNotNull { ch ->
                val progs = schedules[sids[ch]].orEmpty()
                if (progs.isEmpty()) null else ListedChannel("sky:${sids[ch]}", ch.name, progs, providerOf[ch])
            }
        }

    private fun fetchSchedules(sids: List<String>, forceRefresh: Boolean): Map<String, List<Programme>> {
        if (sids.isEmpty()) return emptyMap()
        val london = ZoneId.of("Europe/London")
        val today = LocalDate.now(london)
        val out = HashMap<String, MutableList<Programme>>()
        for (day in listOf(today, today.plusDays(1))) {
            for (batch in sids.distinct().chunked(20)) {
                val url = "$BASE/schedule/${DAY.format(day)}/${batch.joinToString(",")}"
                try {
                    val body = http.get(url, headers, MAX_AGE_MS, forceRefresh) { SkyParser.parseSchedule(it) }
                    SkyParser.parseSchedule(body).forEach { (sid, p) -> out.getOrPut(sid) { ArrayList() } += p }
                } catch (e: Exception) {
                    Log.w("TvGuide", "Couldn't load Sky listings for $day", e)
                }
            }
        }
        return out.mapValues { (_, p) -> p.distinctBy { it.start }.sortedBy { it.start } }
    }

    private fun loadServices(): List<Pair<String, String>> {
        val regions = JSONObject(http.get("$BASE/regions", headers, WEEK_MS)).optJSONArray("regions")
        val region = regions?.optJSONObject(0) ?: return emptyList()
        val url = "$BASE/services/${region.optString("bouquetId")}/${region.optString("subBouquetId")}"
        return SkyParser.parseServices(http.get(url, headers, WEEK_MS))
    }

    private companion object {
        const val BASE = "https://awk.epgsky.com/hawk/linear"
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
        const val MAX_AGE_MS = 6 * 60 * 60 * 1000L
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val WEEK_MS = 7 * DAY_MS
    }
}
