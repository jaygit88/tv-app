package uk.tvguide

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Loads listings and works out how to play each channel: shared by the guide and the home-screen row. */
class GuideLoader(private val context: Context) {
    val catalog: Catalog = Catalog.parse(context.assets.open("catalog.json").bufferedReader().use { it.readText() })
    private val repo = GuideRepository(context)
    private val sky = SkyListings(context)
    private val prefs = Prefs(context)

    /** Throws [GuideRepository.NoListings] when nothing could be loaded. */
    suspend fun load(force: Boolean = false): Pair<List<GuideChannel>, ChannelLauncher> {
        val subscriptions = catalog.nowGroups.filter { it.id in prefs.nowGroups }
        val listed = repo.load(prefs.regionNid, force) + sky.load(subscriptions, force)
        return withContext(Dispatchers.Default) {
            val apps = AppFinder(context, catalog)
            val tif = TifChannels(context).load()
            val launcher = ChannelLauncher(context, catalog, apps, tif, prefs)
            GuideBuilder.build(
                listed, catalog, prefs.hidePlusOne, prefs.hiddenChannels, prefs.onlyPlayable,
                prefs.favourites, launcher::optionsFor,
            ) to launcher
        }
    }
}
