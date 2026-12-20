package uk.tvguide

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("tvguide", Context.MODE_PRIVATE)

    var regionNid: Int
        get() = sp.getInt("region", Regions.DEFAULT)
        set(v) = sp.edit().putInt("region", v).apply()

    var hidePlusOne: Boolean
        get() = sp.getBoolean("hide_plus_one", false)
        set(v) = sp.edit().putBoolean("hide_plus_one", v).apply()

    var onlyPlayable: Boolean
        get() = sp.getBoolean("only_playable", true)
        set(v) = sp.edit().putBoolean("only_playable", v).apply()

    /** Provider id to try first for every channel, or null for automatic. */
    var alwaysProvider: String?
        get() = sp.getString("always_provider", null)
        set(v) = sp.edit().putString("always_provider", v).apply()

    /** Set by Settings so the guide downloads fresh listings when it next opens. */
    var forceRefresh: Boolean
        get() = sp.getBoolean("force_refresh", false)
        set(v) = sp.edit().putBoolean("force_refresh", v).apply()

    /** The NOW memberships the user has (group ids from the catalog). */
    var nowGroups: Set<String>
        get() = sp.getStringSet("now_groups", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("now_groups", v).apply()

    var askedForTvListings: Boolean
        get() = sp.getBoolean("asked_tv_listings", false)
        set(v) = sp.edit().putBoolean("asked_tv_listings", v).apply()

    /** Favourite channel keys, in the order they're shown. */
    var favourites: List<String>
        get() = sp.getString("favourites", "")!!.split(",").filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("favourites", v.joinToString(",")).apply()

    fun addFavourite(key: String) { if (key !in favourites) favourites = favourites + key }

    fun removeFavourite(key: String) { favourites = favourites - key }

    fun moveFavouriteUp(key: String) {
        val list = favourites.toMutableList()
        val i = list.indexOf(key)
        if (i > 0) { list.removeAt(i); list.add(i - 1, key); favourites = list }
    }

    /** Whether to keep an "On now" row on the TV's home screen. */
    var homeRow: Boolean
        get() = sp.getBoolean("home_row", true)
        set(v) = sp.edit().putBoolean("home_row", v).apply()

    var homeRowChannelId: Long
        get() = sp.getLong("home_row_id", -1L)
        set(v) = sp.edit().putLong("home_row_id", v).apply()

    val hiddenChannels: Set<String>
        get() = sp.getStringSet("hidden", emptySet())!!.toSet()

    fun hideChannel(key: String) = sp.edit().putStringSet("hidden", hiddenChannels + key).apply()

    fun unhideAll() = sp.edit().remove("hidden").apply()

    /** The app (provider id or app label) the user picked for one channel. */
    fun appFor(channelKey: String): String? = sp.getString("app_$channelKey", null)

    fun setAppFor(channelKey: String, app: String?) =
        sp.edit().apply { if (app == null) remove("app_$channelKey") else putString("app_$channelKey", app) }.apply()
}

/** Freeview's regional guides, identified by network id (nid). */
object Regions {
    const val DEFAULT = 64257

    val all: List<Pair<Int, String>> = listOf(
        64257 to "London",
        64269 to "South East",
        64265 to "South (A)",
        64297 to "South (B)",
        64328 to "South West",
        64334 to "Channel Islands",
        64320 to "West",
        64300 to "East (A)",
        64304 to "East (B)",
        64336 to "West Midlands",
        64342 to "East Midlands",
        64352 to "Yorkshire & Lincolnshire",
        64357 to "Yorkshire",
        64368 to "North East & Cumbria",
        64376 to "North West",
        64392 to "Scotland",
        64416 to "Wales",
        64424 to "Northern Ireland",
    )

    fun name(nid: Int) = all.firstOrNull { it.first == nid }?.second ?: "Region $nid"

    /** iPlayer's id for the regional BBC One in each Freeview region. */
    private val bbcOne = mapOf(
        64257 to "bbc_one_london", 64269 to "bbc_one_south_east", 64265 to "bbc_one_oxford",
        64297 to "bbc_one_south", 64328 to "bbc_one_south_west", 64334 to "bbc_one_channel_islands",
        64320 to "bbc_one_west", 64300 to "bbc_one_east", 64304 to "bbc_one_cambridge",
        64336 to "bbc_one_west_midlands", 64342 to "bbc_one_east_midlands", 64352 to "bbc_one_east_yorkshire",
        64357 to "bbc_one_yorks", 64368 to "bbc_one_north_east", 64376 to "bbc_one_north_west",
        64392 to "bbc_one_scotland", 64416 to "bbc_one_wales", 64424 to "bbc_one_northern_ireland",
    )

    fun bbcOne(nid: Int) = bbcOne[nid] ?: "bbc_one_london"

    /** Fills in the region-dependent parts of a catalog link. */
    fun fillLink(uri: String, nid: Int) = uri.replace("{bbcOne}", bbcOne(nid))
}
