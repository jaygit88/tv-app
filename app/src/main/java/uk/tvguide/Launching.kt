package uk.tvguide

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.tv.TvContract
import android.net.Uri
import android.util.Log

/** One way to start watching a channel. */
data class LaunchOption(
    val kind: Kind = Kind.APP,
    /** Shown to the user, e.g. "BBC iPlayer (live link)". */
    val label: String,
    /** Short name of the app, e.g. "BBC iPlayer". */
    val appLabel: String,
    val providerId: String?,
    val intent: Intent,
) {
    /** LINK: opens the channel itself; LIST: via the TV's channel list; APP: just opens the app. */
    enum class Kind { LINK, LIST, APP }
}

/** Finds which of the catalog's apps are installed, and under which package name. */
class AppFinder(private val context: Context, catalog: Catalog) {
    private val pm = context.packageManager

    data class InstalledApp(val packageName: String, val label: String)

    /** Every app with a TV (or phone) launcher icon. */
    val installedApps: List<InstalledApp> by lazy {
        val seen = LinkedHashMap<String, InstalledApp>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val query = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (ri in pm.queryIntentActivities(query, 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == context.packageName || seen.containsKey(pkg)) continue
                seen[pkg] = InstalledApp(pkg, ri.loadLabel(pm).toString())
            }
        }
        seen.values.sortedBy { it.label.lowercase() }
    }

    /** provider id -> installed package, for the providers we could find. */
    val providerPackages: Map<String, String> = catalog.providers.mapNotNull { p ->
        val pkg = p.packages.firstOrNull { launchIntent(it) != null }
            ?: p.labelPattern?.let { re -> installedApps.firstOrNull { re.containsMatchIn(it.label) }?.packageName }
        pkg?.let { p.id to it }
    }.toMap()

    fun launchIntent(pkg: String): Intent? =
        (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun labelOf(pkg: String): String = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    /** A VIEW intent for [uri] that [pkg] itself will handle, or null if it won't. */
    fun linkIntent(pkg: String, uri: String): Intent? {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (pm.queryIntentActivities(intent, 0).isNotEmpty()) intent else null
    }
}

/**
 * Channels other apps have published to the TV's shared channel database (the TV Input
 * Framework). Readable once the user grants READ_TV_LISTINGS; many apps publish nothing.
 */
class TifChannels(private val context: Context) {
    companion object {
        /** Not in the public SDK constants, but a normal runtime permission users can grant. */
        const val PERMISSION = "android.permission.READ_TV_LISTINGS"
    }

    data class Entry(val id: Long, val name: String, val packageName: String, val intent: Intent)

    val hasPermission: Boolean
        get() = context.checkSelfPermission(TifChannels.PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun load(): List<Entry> {
        if (!hasPermission) return emptyList()
        val out = ArrayList<Entry>()
        val projection = arrayOf(
            TvContract.Channels._ID,
            TvContract.Channels.COLUMN_DISPLAY_NAME,
            TvContract.Channels.COLUMN_PACKAGE_NAME,
            TvContract.Channels.COLUMN_APP_LINK_INTENT_URI,
            TvContract.Channels.COLUMN_BROWSABLE,
            TvContract.Channels.COLUMN_TYPE,
        )
        try {
            context.contentResolver.query(TvContract.Channels.CONTENT_URI, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: continue
                    val pkg = c.getString(2) ?: continue
                    if (pkg == context.packageName) continue
                    // Home-screen rows (e.g. "Prime Video", "Top-selling movies") aren't TV channels.
                    if (c.getString(4) == TvContract.Channels.TYPE_PREVIEW) continue
                    val appLink = c.getString(3)
                    val intent = appLink?.takeIf { it.isNotBlank() }?.let {
                        try {
                            Intent.parseUri(it, Intent.URI_INTENT_SCHEME)
                        } catch (e: Exception) {
                            null
                        }
                    } ?: Intent(Intent.ACTION_VIEW, TvContract.buildChannelUri(id))
                    out += Entry(id, name, pkg, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        } catch (e: Exception) {
            Log.w("TvGuide", "Could not read TV channel database", e)
        }
        return out
    }
}

/** Works out, for each channel, the ordered list of ways to play it. */
class ChannelLauncher(
    private val context: Context,
    private val catalog: Catalog,
    val apps: AppFinder,
    tif: List<TifChannels.Entry>,
    private val prefs: Prefs,
) {
    private val tifByKey = tif.groupBy { Catalog.matchKey(it.name) }

    fun optionsFor(channel: ListedChannel): List<LaunchOption> {
        val key = Catalog.matchKey(channel.name)
        val options = ArrayList<LaunchOption>()

        // 1. Live links from the catalog, for installed apps that accept them.
        val targets = channel.provider?.let { pid ->
            val sid = channel.serviceId.removePrefix("sky:")
            listOf(Target(pid, catalog.provider(pid)?.liveLink?.replace("{sid}", sid)))
        } ?: catalog.targetsFor(channel.name)
        for (t in targets) {
            val pkg = apps.providerPackages[t.providerId] ?: continue
            val label = catalog.provider(t.providerId)?.label ?: apps.labelOf(pkg)
            val link = t.uri?.let { apps.linkIntent(pkg, Regions.fillLink(it, prefs.regionNid)) } ?: continue
            options += LaunchOption(LaunchOption.Kind.LINK, "$label (live link)", label, t.providerId, link)
        }
        // 2. Channels published by apps to the TV's channel database.
        for (e in tifByKey[key].orEmpty()) {
            val label = apps.labelOf(e.packageName)
            options += LaunchOption(LaunchOption.Kind.LIST, "$label (TV channel list)", label, null, e.intent)
        }
        // 3. Just open the app, for apps that carry the channel but have no working link.
        for (t in targets) {
            val pkg = apps.providerPackages[t.providerId] ?: continue
            val label = catalog.provider(t.providerId)?.label ?: apps.labelOf(pkg)
            val intent = apps.launchIntent(pkg) ?: continue
            options += LaunchOption(LaunchOption.Kind.APP, "$label (opens app)", label, t.providerId, intent)
        }
        val unique = options.distinctBy { it.label }

        // The user's choice for this channel, then their "always use" app, go first.
        val preferred = prefs.appFor(key) ?: prefs.alwaysProvider
        return if (preferred == null) unique else unique.sortedBy { if (it.providerId == preferred || it.appLabel == preferred) 0 else 1 }
    }

    /** An intent that plays [p] on demand in one of the channel's apps, with that app's name. */
    fun catchUp(ch: GuideChannel, p: Programme, now: Long): Pair<Intent, String>? {
        if (!p.onDemandAt(now)) return null
        for (o in ch.options) {
            val pkg = o.providerId?.let { apps.providerPackages[it] } ?: continue
            apps.linkIntent(pkg, p.watchUrl!!)?.let { return it to o.appLabel }
        }
        return null
    }

    /** Tries each option in turn until one starts. Returns the one that worked. */
    fun launch(options: List<LaunchOption>): LaunchOption? {
        for (o in options) {
            try {
                context.startActivity(o.intent)
                return o
            } catch (e: Exception) {
                Log.w("TvGuide", "Could not start ${o.label}", e)
            }
        }
        return null
    }
}
