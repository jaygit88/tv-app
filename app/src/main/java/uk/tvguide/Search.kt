package uk.tvguide

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A programme or film one of the on-demand apps has. */
data class OnDemandHit(
    /** The catalog provider id: iplayer, itvx or channel4. */
    val providerId: String,
    val title: String,
    /** "Series", "Film", "Episode"… */
    val kind: String,
    val synopsis: String?,
    val imageUrl: String?,
    /** A link the app opens, or null when it has to be looked up first ([bbcBrandId]). */
    val link: String?,
    val bbcBrandId: String? = null,
    val paid: Boolean = false,
)

/** What the search found for one on-demand service. */
data class ServiceResults(val providerId: String, val hits: List<OnDemandHit>, val failed: Boolean)

/** A programme found in the TV listings. */
data class ListingHit(val channel: GuideChannel, val programme: Programme)

object ListingSearch {
    /** Programmes on now or later whose title matches [query], soonest first. */
    fun upcoming(channels: List<GuideChannel>, query: String, now: Long, limit: Int = 40): List<ListingHit> =
        matches(channels, query).filter { it.programme.end > now }
            .sortedBy { it.programme.start }
            .distinctBy { it.channel.key to it.programme.start }
            .take(limit)

    /** Earlier programmes that can still be watched on demand, most recent first. */
    fun catchUp(channels: List<GuideChannel>, query: String, now: Long, limit: Int = 20): List<ListingHit> =
        matches(channels, query).filter { it.programme.end <= now && it.programme.onDemandAt(now) }
            .sortedByDescending { it.programme.start }
            .distinctBy { it.programme.watchUrl }
            .take(limit)

    private fun matches(channels: List<GuideChannel>, query: String): List<ListingHit> {
        val q = normalise(query)
        if (q.isEmpty()) return emptyList()
        return channels.flatMap { ch ->
            ch.programmes.filter { normalise(it.title).contains(q) }.map { ListingHit(ch, it) }
        }
    }

    fun normalise(s: String) = s.lowercase().replace("&", "and").replace(Regex("[^a-z0-9 ]"), "")
        .replace(Regex("\\s+"), " ").trim()
}

/** Reads the search results of the BBC iPlayer, ITVX and Channel 4 websites. */
object OnDemandParsers {
    private const val BBC_LINK =
        "https://www.live.bbctvapps.co.uk/tap/iplayer/ait/launch/iplayer.aitx?deeplink=tv/playback/urn:bbc:iplayer:episode:"

    fun bbcEpisodeLink(id: String) = BBC_LINK + id

    fun bbc(body: String): List<OnDemandHit> {
        if (body.isBlank()) return emptyList()
        val root = JSONObject(body)
        val inner = root.optJSONObject("new_search") ?: root.optJSONObject("search") ?: root
        val results = inner.optJSONArray("results") ?: inner.optJSONArray("elements") ?: return emptyList()
        return objects(results).mapNotNull { r ->
            val id = r.optString("id").ifEmpty { return@mapNotNull null }
            val type = r.optString("type")
            val title = r.optString("title").ifEmpty { return@mapNotNull null }
            val synopses = r.optJSONObject("synopses")
            val synopsis = synopses?.let { s -> listOf("small", "medium", "editorial").map { s.optString(it) }.firstOrNull { it.isNotEmpty() } }
            val image = r.optJSONObject("images")?.optString("standard")?.takeIf { it.isNotEmpty() }
                ?.replace("{recipe}", "640x360")
            val episode = type == "episode"
            OnDemandHit(
                providerId = "iplayer",
                title = title,
                kind = when (type) { "episode" -> "Episode"; "series" -> "Series"; else -> "Programme" },
                synopsis = listOfNotNull(r.optString("subtitle").takeIf { episode && it.isNotEmpty() }, synopsis)
                    .joinToString(" · ").ifEmpty { null },
                imageUrl = image,
                link = if (episode) bbcEpisodeLink(id) else null,
                bbcBrandId = if (episode) null else id,
            )
        }
    }

    /** The first episode id in an iPlayer programme's episode list. */
    fun bbcFirstEpisode(body: String): String? {
        val root = JSONObject(body)
        val inner = root.optJSONObject("programme_episodes") ?: root
        val els = inner.optJSONArray("elements") ?: return null
        return objects(els).firstOrNull { it.optString("type", "episode") == "episode" }?.optString("id")
            ?.takeIf { it.isNotEmpty() }
    }

    fun itv(body: String): List<OnDemandHit> {
        if (body.isBlank()) return emptyList()
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        return objects(results).mapNotNull { r ->
            val type = r.optString("entityType")
            val d = r.optJSONObject("data") ?: return@mapNotNull null
            val paid = d.optString("tier").contains("PAID")
            val id = d.optJSONObject("legacyId")?.optString("apiEncoded").orEmpty()
            when (type) {
                "programme" -> {
                    val title = d.optString("programmeTitle").ifEmpty { return@mapNotNull null }
                    val n = d.optInt("totalAvailableEpisodes", 0)
                    OnDemandHit(
                        "itvx", title, if (n > 1) "Series · $n episodes" else "Programme",
                        d.optString("synopsis").ifEmpty { null },
                        itvImage(d.optJSONObject("latestAvailableEpisode")?.optString("imageHref")),
                        itvLink(title, id), paid = paid,
                    )
                }
                "special", "film" -> {
                    val parent = d.optJSONObject("specialProgramme")
                    val title = d.optString(if (type == "film") "filmTitle" else "specialTitle").ifEmpty { return@mapNotNull null }
                    val link = if (parent != null) {
                        itvLink(
                            parent.optString("programmeTitle").ifEmpty { title },
                            parent.optJSONObject("legacyId")?.optString("apiEncoded").orEmpty(),
                            d.optJSONObject("legacyId")?.optString("officialFormat"),
                        )
                    } else itvLink(title, trimId(id))
                    OnDemandHit(
                        "itvx", title, if (type == "film") "Film" else "Special",
                        d.optString("synopsis").ifEmpty { null }, itvImage(d.optString("imageHref")), link, paid = paid,
                    )
                }
                else -> null
            }
        }
    }

    private fun trimId(id: String) = if (id.count { it == '_' } > 1) id.substringBeforeLast('_') else id

    /** As the ITVX website builds them: /watch/<title slug>/<programme id>[/<episode id>]. */
    fun itvLink(title: String, programmeId: String, episodeId: String? = null): String? {
        if (programmeId.isEmpty()) return null
        val slug = title.lowercase().replace("&", "and").replace(" - ", "-")
            .filterNot { it in "#/?:'" }.replace(' ', '-')
        val parts = mutableListOf("https://www.itv.com/watch", slug, programmeId.replace('_', 'a'))
        if (!episodeId.isNullOrEmpty()) parts += episodeId.replace('/', 'a')
        return parts.joinToString("/")
    }

    private val ITV_IMAGE = mapOf(
        "treatment" to "title", "aspect_ratio" to "16x9", "width" to "640", "height" to "360",
        "quality" to "80", "blur" to "0", "bg" to "false", "image_format" to "jpg", "fallback" to "default",
    )

    fun itvImage(template: String?): String? {
        if (template.isNullOrEmpty()) return null
        return Regex("\\{(\\w+)\\}").replace(template) { ITV_IMAGE[it.groupValues[1]] ?: "" }
    }

    fun channel4(body: String): List<OnDemandHit> {
        if (body.isBlank()) return emptyList()
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList() // an object means "nothing found"
        return objects(results).mapNotNull { r ->
            val b = r.optJSONObject("brand") ?: return@mapNotNull null
            val title = b.optString("title").ifEmpty { return@mapNotNull null }
            val slug = b.optString("websafeTitle")
            val link = when {
                slug.isNotEmpty() -> "https://www.channel4.com/programmes/$slug"
                b.optString("href").startsWith("https://www.channel4.com") -> b.optString("href")
                else -> null
            }
            OnDemandHit(
                "channel4", title,
                if (b.optString("programmeType") == "FM") "Film" else b.optString("label").ifEmpty { "Programme" },
                b.optString("description").ifEmpty { null },
                b.optString("thumbnailUrl").substringBefore('?').ifEmpty { null },
                link,
            )
        }
    }

    private fun objects(a: JSONArray) = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

/** Asks each service's website search at once. */
class OnDemandSearch(context: Context) {
    private val http = CachedHttp(File(context.cacheDir, "search"))

    suspend fun search(query: String): List<ServiceResults> = coroutineScope {
        val q = Uri.encode(query.trim().lowercase())
        listOf(
            async { run("iplayer") { OnDemandParsers.bbc(get("https://ibl.api.bbci.co.uk/ibl/v1/new-search?q=$q&rights=web&lang=en")) } },
            async {
                run("itvx") {
                    OnDemandParsers.itv(get(
                        "https://textsearch.prd.oasvc.itv.com/search?broadcaster=itv&channelType=simulcast" +
                            "&featureSet=clearkey,outband-webvtt,hls,aes,playready,widevine,fairplay,bbts,progressive,hd,rtmpe" +
                            "&platform=dotcom&query=$q&size=24",
                        mapOf("Origin" to "https://www.itv.com", "Referer" to "https://www.itv.com/"),
                    ))
                }
            },
            async {
                run("channel4") {
                    OnDemandParsers.channel4(get("https://all4nav.channel4.com/v1/api/search?expand=default&q=$q&limit=30&offset=0"))
                }
            },
        ).map { it.await() }
    }

    /** For an iPlayer programme (not an episode), finds an episode to play. */
    suspend fun bbcEpisodeLink(brandId: String): String? = try {
        val body = get("https://ibl.api.bbci.co.uk/ibl/v1/programmes/${Uri.encode(brandId)}/episodes?rights=web&availability=available&page=1&per_page=1")
        OnDemandParsers.bbcFirstEpisode(body)?.let { OnDemandParsers.bbcEpisodeLink(it) }
    } catch (e: Exception) {
        null
    }

    private suspend fun get(url: String, headers: Map<String, String> = emptyMap()) =
        withContext(Dispatchers.IO) { http.get(url, headers, maxAgeMs = 15 * Times.MINUTE) }

    private suspend fun run(id: String, block: suspend () -> List<OnDemandHit>) = try {
        ServiceResults(id, block(), failed = false)
    } catch (e: Exception) {
        android.util.Log.w("TvGuideSearch", "Search failed for $id", e)
        ServiceResults(id, emptyList(), failed = true)
    }
}

/** The guide's latest listings, so search doesn't have to download them again. */
object GuideCache {
    @Volatile var channels: List<GuideChannel> = emptyList()
    @Volatile var launcher: ChannelLauncher? = null
}
