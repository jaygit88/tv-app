package uk.tvguide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ParsingTest {
    private fun sample() = javaClass.classLoader!!.getResource("freeview_sample.json").readText()
    private fun catalog() = Catalog.parse(File("src/main/assets/catalog.json").readText())

    @Test
    fun parsesFreeviewGuide() {
        val channels = FreeviewParser.parse(sample())
        assertEquals("BBC ONE Lon", channels.first().name)
        val first = channels.first().programmes.first()
        assertEquals("The Weakest Link", first.title)
        assertEquals("Series 4: Episode 7", first.subtitle)
        assertEquals(1736985600000L, first.start) // 2025-01-16T00:00Z
        assertEquals(45 * 60_000L, first.end - first.start)
        assertTrue(first.imageUrl!!.startsWith("https://img.freeviewplay.tv/"))
        assertTrue(first.watchUrl!!.contains("deeplink=tv/playback/urn:bbc:iplayer:episode:m0026ywm"))
        assertTrue(first.onDemandAt(first.watchFrom!!) && !first.onDemandAt(first.watchUntil!!))
    }

    @Test
    fun mergeKeepsOrderAndDeduplicates() {
        val day = FreeviewParser.parse(sample())
        val merged = FreeviewParser.merge(listOf(day, day))
        assertEquals(day.map { it.serviceId }, merged.map { it.serviceId })
        assertEquals(day.first().programmes.size, merged.first().programmes.size)
    }

    @Test
    fun catalogMapsChannelsToApps() {
        val c = catalog()
        assertEquals(
            listOf("iplayer", "freely"),
            c.targetsFor("BBC ONE Lon HD").map { it.providerId },
        )
        assertEquals("https://www.channel4.com/now/E4", c.targetsFor("E4").first().uri)
        // +1 channels aren't streamed by ITVX, so only the fallback applies.
        assertEquals(listOf("freely"), c.targetsFor("ITV1+1").map { it.providerId })
        assertEquals("my5", c.targetsFor("Channel 5").first().providerId)
        assertTrue(c.isHidden("BBC Radio 1"))
        assertFalse(c.isHidden("BBC NEWS"))
    }

    @Test
    fun matchKeysLineUpAcrossSources() {
        assertEquals("bbcone", Catalog.matchKey("BBC ONE Lon"))
        assertEquals("bbcone", Catalog.matchKey("BBC One London HD"))
        assertEquals("itv1", Catalog.matchKey("ITV1 HD"))
        assertEquals("itv1plus1", Catalog.matchKey("ITV1+1"))
        assertEquals("channel4", Catalog.matchKey("Channel 4"))
    }

    @Test
    fun guideDropsRadioHdDuplicatesAndEmptyChannels() {
        val listed = FreeviewParser.parse(sample())
        val opt = LaunchOption(LaunchOption.Kind.APP, "x", "x", null, android.content.Intent())
        val guide = GuideBuilder.build(listed, catalog(), hidePlusOne = true, hiddenKeys = setOf("e4"),
            onlyPlayable = true) { listOf(opt) }
        val names = guide.map { it.name }
        assertEquals(listOf("BBC ONE Lon", "BBC TWO", "ITV1", "Channel 4", "Channel 5", "ITV2"), names)

        val withFavs = GuideBuilder.build(listed, catalog(), hidePlusOne = true, hiddenKeys = emptySet(),
            onlyPlayable = true, favourites = listOf("itv2", "channel4")) { listOf(opt) }
        assertEquals(listOf("ITV2", "Channel 4", "BBC ONE Lon"), withFavs.take(3).map { it.name })
        assertTrue(withFavs[0].favourite && !withFavs[2].favourite)
    }
}

class SkyTest {
    @Test
    fun parsesSkySchedule() {
        val json = javaClass.classLoader!!.getResource("sky_sample.json").readText()
        val bySid = SkyParser.parseSchedule(json)
        val first = bySid.getValue("4086").first()
        assertEquals("World War II With Tom Hanks", first.title)
        assertEquals(1780869300_000L, first.start)
        assertEquals(3300_000L, first.end - first.start)
        assertTrue(first.description!!.startsWith("The War at Sea"))
        assertTrue(first.imageUrl!!.startsWith("https://images.metadata.sky.com/pd-image/2eccd44c"))
    }

    @Test
    fun catalogHasSubscriptionGroups() {
        val c = Catalog.parse(File("src/main/assets/catalog.json").readText())
        val tnt = c.nowGroups.first { it.id == "tnt" }
        assertEquals("hbomax", tnt.provider)
        assertEquals("now", c.nowGroups.first { it.id == "cinema" }.provider)
        assertTrue(tnt.channels.first().match!!.containsMatchIn("TNTSports1 HD"))
        assertTrue(c.nowGroups.flatMap { it.channels }.all { it.sid != null || it.match != null })
        assertTrue(c.provider("hbomax") != null && c.provider("now") != null)
    }
}

class ManifestLinksTest {
    @Test
    fun readsActivitiesAndFiltersFromCompiledManifest() {
        val bytes = javaClass.classLoader!!.getResource("sample_manifest.bin").readBytes()
        // Our own manifest has no link filters, but parsing must get through it cleanly.
        assertEquals(emptyList<LinkFilter>(), ManifestLinks.parse(bytes))
    }

    @Test
    fun describesFilters() {
        val f = LinkFilter("A", listOf("android.intent.action.VIEW"), listOf("https"), listOf("www.bbc.co.uk"), listOf("/iplayer*"))
        assertEquals("https://www.bbc.co.uk/iplayer*", f.describe())
    }
}

class RegionsTest {
    @Test
    fun fillsRegionalBbcOne() {
        val c = Catalog.parse(File("src/main/assets/catalog.json").readText())
        val uri = c.targetsFor("BBC ONE Lon").first().uri!!
        assertEquals(
            "https://www.live.bbctvapps.co.uk/tap/iplayer/ait/launch/iplayer.aitx?deeplink=tv/playback/bbc_one_london",
            Regions.fillLink(uri, Regions.DEFAULT),
        )
        assertTrue(Regions.fillLink(uri, 64392).endsWith("bbc_one_scotland"))
    }
}

class SearchTest {
    @Test
    fun bbcSearch() {
        val body = """{"new_search":{"results":[
          {"id":"b006m86d","type":"brand","title":"EastEnders","synopses":{"small":"Life in Walford."},
           "images":{"standard":"https://ichef.bbci.co.uk/images/ic/{recipe}/p0abc.jpg"}},
          {"id":"m0026ywm","type":"episode","title":"Doctor Who","subtitle":"Series 1: Rose","synopses":{"small":"A shop girl."}}
        ]}}"""
        val hits = OnDemandParsers.bbc(body)
        assertEquals(2, hits.size)
        assertEquals(null, hits[0].link)
        assertEquals("b006m86d", hits[0].bbcBrandId)
        assertEquals("https://ichef.bbci.co.uk/images/ic/640x360/p0abc.jpg", hits[0].imageUrl)
        assertTrue(hits[1].link!!.endsWith("deeplink=tv/playback/urn:bbc:iplayer:episode:m0026ywm"))
        assertEquals("Series 1: Rose · A shop girl.", hits[1].synopsis)
        assertEquals(
            "m001",
            OnDemandParsers.bbcFirstEpisode("""{"programme_episodes":{"elements":[{"id":"m001","type":"episode"}]}}"""),
        )
    }

    @Test
    fun itvSearch() {
        val body = """{"results":[
          {"entityType":"programme","data":{"programmeTitle":"Love Island","totalAvailableEpisodes":40,"tier":["FREE"],
            "synopsis":"Singles in a villa.","legacyId":{"apiEncoded":"2_7438"},
            "latestAvailableEpisode":{"imageHref":"https://img.itv.com/{width}x{height}/{image_format}?q={quality}&blur={blur}&x={unknown}"}}},
          {"entityType":"film","data":{"filmTitle":"Paddington: The Movie","tier":["PAID"],"legacyId":{"apiEncoded":"10_1234_0001"}}},
          {"entityType":"simulcast","data":{"title":"ITV1"}}
        ]}"""
        val hits = OnDemandParsers.itv(body)
        assertEquals(2, hits.size)
        assertEquals("https://www.itv.com/watch/love-island/2a7438", hits[0].link)
        assertEquals("Series · 40 episodes", hits[0].kind)
        assertEquals("https://img.itv.com/640x360/jpg?q=80&blur=0&x=", hits[0].imageUrl)
        assertEquals("https://www.itv.com/watch/paddington-the-movie/10a1234", hits[1].link)
        assertTrue(hits[1].paid)
        assertTrue(OnDemandParsers.itv("").isEmpty())
    }

    @Test
    fun channel4Search() {
        val body = """{"results":[{"brand":{"title":"Taskmaster","websafeTitle":"taskmaster","description":"Comedians.",
            "thumbnailUrl":"https://img.c4.com/x.jpg?w=100","label":"Comedy"}}]}"""
        val hits = OnDemandParsers.channel4(body)
        assertEquals("https://www.channel4.com/programmes/taskmaster", hits.single().link)
        assertEquals("https://img.c4.com/x.jpg", hits.single().imageUrl)
        assertTrue(OnDemandParsers.channel4("""{"results":{"summary":"No items found"}}""").isEmpty())
    }

    @Test
    fun listingSearch() {
        val now = 1_000_000_000L
        fun p(t: String, s: Long, e: Long, url: String? = null) = Programme(t, null, now + s, now + e, watchUrl = url)
        val ch = GuideChannel("bbcone", "BBC One", listOf(
            p("Doctor Who", -7_200_000, -3_600_000, "https://x/1"),
            p("Doctor Who", -3_600_000, -1_800_000),
            p("The News", -1_800_000, 1_800_000),
            p("Doctor Who: Unleashed", 1_800_000, 3_600_000),
        ), emptyList())
        assertEquals(listOf(now + 1_800_000), ListingSearch.upcoming(listOf(ch), "doctor who", now).map { it.programme.start })
        assertEquals(1, ListingSearch.catchUp(listOf(ch), "Doctor  WHO", now).size)
        assertTrue(ListingSearch.upcoming(listOf(ch), " ", now).isEmpty())
    }
}

class LiveLinkTest {
    @Test
    fun nowAndChannel5Links() {
        val catalog = Catalog.parse(File("src/main/assets/catalog.json").readText())
        assertEquals("https://www.nowtv.com/deeplink?deeplinkData={\"serviceKey\":\"{sid}\",\"type\":\"LINEAR_CHANNEL\",\"action\":\"PLAY\"}", catalog.provider("now")?.liveLink)
        assertEquals("https://www.channel5.com/channels/5usa", catalog.targetsFor("5USA").first().uri)
        assertEquals("https://www.channel5.com/channels/5", catalog.targetsFor("Channel 5 HD").first().uri)
    }
}
