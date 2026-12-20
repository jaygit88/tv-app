package uk.tvguide

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val IPLAYER_GUESSES = listOf(
    "tv/playback/bbc_one_london",
    "tv/playback/bbc_one_hd",
    "tv/live/bbc_one_london",
    "tv/live/bbc_one_hd",
    "tv/channels/bbc_one_london",
    "tv/playback/live/bbc_one_london",
    "tv/live",
)

/**
 * Shows which apps were found, whether each one accepts our live-channel links, and what
 * other apps publish to the TV's channel database, with buttons to try each link.
 */
class DiagnosticsActivity : Activity() {
    private val scope = MainScope()
    private lateinit var column: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        column = TvScreens.scrollingColumn(this)
        TvScreens.heading(column, "Checking apps…")
        scope.launch { show() }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private suspend fun show() {
        val catalog = Catalog.parse(assets.open("catalog.json").bufferedReader().use { it.readText() })
        val tifReader = TifChannels(this)
        val (apps, tif) = withContext(Dispatchers.Default) {
            AppFinder(this@DiagnosticsActivity, catalog) to tifReader.load()
        }
        column.removeAllViews()

        TvScreens.heading(column, "Apps")
        for (p in catalog.providers) {
            val pkg = apps.providerPackages[p.id]
            TvScreens.note(column, "${p.label}: " + (pkg?.let { "found ($it)" } ?: "not found"))
        }

        TvScreens.heading(column, "Links each app accepts")
        TvScreens.note(
            column,
            "Read from each app's own list of the links it will open. Take a photo of this " +
                "section to work out how to open channels directly.",
        )
        for (p in catalog.providers) {
            val pkg = apps.providerPackages[p.id] ?: continue
            val filters = withContext(Dispatchers.IO) {
                try {
                    ManifestLinks.forPackage(this@DiagnosticsActivity, pkg)
                } catch (e: Exception) {
                    null
                }
            }
            val text = when {
                filters == null -> "couldn't read"
                filters.isEmpty() -> "none (only opens from its icon)"
                else -> filters.take(30).joinToString("\n") {
                    "• ${it.describe()}  [${it.activity.substringAfterLast('.')}]"
                }
            }
            TvScreens.note(column, "${p.label} ($pkg):\n$text")
        }

        apps.providerPackages["iplayer"]?.let { iplayerExperiments(it, apps) }

        TvScreens.heading(column, "Live channel links")
        TvScreens.note(
            column,
            "\"Accepted\" means the app says it can open the link. Press a button to try it: if the app " +
                "opens on its home screen instead of the channel, the link needs changing in catalog.json.",
        )
        for ((pattern, targets) in catalog.rules) {
            for (t in targets) {
                val uri = t.uri ?: continue
                val provider = catalog.provider(t.providerId)?.label ?: t.providerId
                val pkg = apps.providerPackages[t.providerId]
                val state = when {
                    pkg == null -> "app not found"
                    apps.linkIntent(pkg, uri) != null -> "accepted"
                    else -> "not accepted: will just open the app"
                }
                TvScreens.button(column, "${pattern.pattern.trim('^', '$')} → $provider  ($state)") {
                    tryLink(apps, pkg, uri)
                }
            }
        }

        TvScreens.heading(column, "TV channel database")
        if (!tifReader.hasPermission) {
            TvScreens.note(column, "Permission to read it was not granted. Allow \"TV listings\" for TV Guide in Android settings → Apps.")
        } else if (tif.isEmpty()) {
            TvScreens.note(column, "No other app has published channels here.")
        } else {
            for (e in tif.sortedBy { it.packageName }) {
                TvScreens.button(column, "${e.name}  (${apps.labelOf(e.packageName)})") {
                    try {
                        startActivity(e.intent)
                    } catch (ex: Exception) {
                        Toast.makeText(this, "Couldn't open: ${ex.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        TvScreens.heading(column, "All installed apps")
        TvScreens.note(column, apps.installedApps.joinToString("\n") { "${it.label}  —  ${it.packageName}" })
        (0 until column.childCount).map { column.getChildAt(it) }
            .firstOrNull { it is android.widget.Button }?.requestFocus()
    }

    /** Numbered guesses at iPlayer's live-channel link, to find the one that works. */
    private suspend fun iplayerExperiments(pkg: String, apps: AppFinder) {
        TvScreens.heading(column, "iPlayer link tests")
        TvScreens.note(
            column,
            "Try each button. Note which numbers open BBC One playing live (not iPlayer's home screen).",
        )
        val episode = withContext(Dispatchers.IO) {
            try {
                GuideRepository(this@DiagnosticsActivity).load(Prefs(this@DiagnosticsActivity).regionNid)
                    .firstOrNull { it.name.startsWith("BBC ONE") }?.programmes
                    ?.firstOrNull { it.watchUrl != null }
            } catch (e: Exception) {
                null
            }
        }
        if (episode != null) {
            TvScreens.button(column, "0. A BBC One programme on demand: ${episode.title}") {
                tryLink(apps, pkg, episode.watchUrl!!)
            }
        }
        val base = "https://www.live.bbctvapps.co.uk/tap/iplayer/ait/launch/iplayer.aitx?deeplink="
        IPLAYER_GUESSES.forEachIndexed { i, path ->
            TvScreens.button(column, "${i + 1}. $path") { tryLink(apps, pkg, base + path) }
        }
    }

    private fun tryLink(apps: AppFinder, pkg: String?, uri: String) {
        if (pkg == null) {
            Toast.makeText(this, "That app isn't installed", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
            .setPackage(pkg)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "The app refused the link; it would just be opened instead", Toast.LENGTH_LONG).show()
            apps.launchIntent(pkg)?.let { startActivity(it) }
        }
    }
}
