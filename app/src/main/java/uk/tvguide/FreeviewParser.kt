package uk.tvguide

import org.json.JSONObject
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Parses the JSON served by https://www.freeview.co.uk/api/tv-guide (the feed behind
 * freeview.co.uk's own TV guide). One response holds every channel in a region for one day.
 */
object FreeviewParser {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ")

    fun parse(json: String): List<ListedChannel> {
        val programs = JSONObject(json).optJSONObject("data")?.optJSONArray("programs") ?: return emptyList()
        val out = ArrayList<ListedChannel>(programs.length())
        for (i in 0 until programs.length()) {
            val ch = programs.optJSONObject(i) ?: continue
            val serviceId = ch.optString("service_id")
            if (serviceId.isEmpty()) continue
            val events = ch.optJSONArray("events")
            val progs = ArrayList<Programme>()
            if (events != null) {
                for (j in 0 until events.length()) {
                    val ev = events.optJSONObject(j) ?: continue
                    val start = parseTime(ev.optString("start_time")) ?: continue
                    val length = parseDuration(ev.optString("duration")) ?: continue
                    progs += Programme(
                        title = ev.optString("main_title").ifEmpty { "Unknown" },
                        subtitle = ev.optString("secondary_title").ifEmpty { null },
                        start = start,
                        end = start + length,
                        watchUrl = ev.optJSONObject("on_demand")?.optJSONObject("player_links")
                            ?.optJSONObject("tv")?.optString("program_url")?.ifEmpty { null },
                        imageUrl = ev.optString("image_url").ifEmpty { null }?.let { "$it?w=800" },
                        watchFrom = ev.optJSONObject("on_demand")?.optString("start_of_availability")?.let { parseTime(it) },
                        watchUntil = ev.optJSONObject("on_demand")?.optString("end_of_availability")?.let { parseTime(it) },
                    )
                }
            }
            out += ListedChannel(serviceId, ch.optString("title").trim(), progs)
        }
        return out
    }

    /** Joins several days of listings, keeping the channel order of the first day that has it. */
    fun merge(days: List<List<ListedChannel>>): List<ListedChannel> {
        val order = LinkedHashMap<String, ListedChannel>()
        for (day in days) for (ch in day) {
            val prev = order[ch.serviceId]
            order[ch.serviceId] = if (prev == null) ch else prev.copy(
                programmes = (prev.programmes + ch.programmes)
                    .distinctBy { it.start }
                    .sortedBy { it.start },
            )
        }
        return order.values.toList()
    }

    private fun parseTime(s: String): Long? = try {
        OffsetDateTime.parse(s, TIME).toInstant().toEpochMilli()
    } catch (e: Exception) {
        null
    }

    private fun parseDuration(s: String): Long? = try {
        Duration.parse(s).toMillis()
    } catch (e: Exception) {
        null
    }
}
