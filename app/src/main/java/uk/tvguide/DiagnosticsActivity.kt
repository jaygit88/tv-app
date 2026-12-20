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

        TvScreens.heading(column, "Live channel links")
        TvScreens.note(
            column,
            "\"Accepted\" means the app says it can open the link. Press a button to try it: if the app " +
                "opens on its home screen instead of the channel, the link needs changing in catalog.json.",
        )
        for ((pattern, targets) in catalog.rules) {
            for (t in targets) {
                val uri = t.uri?.let { Regions.fillLink(it, Prefs(this).regionNid) } ?: continue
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

        // NOW: the link the guide uses (A), and the same with the data encoded (B).
        val nowPkg = apps.providerPackages["now"]
        for ((name, sid) in listOf("Sky Sports News" to "4049", "Sky Atlantic" to "4053")) {
            val data = "{\"serviceKey\":\"$sid\",\"type\":\"LINEAR_CHANNEL\",\"action\":\"PLAY\"}"
            for ((letter, uri) in listOf(
                "A" to "https://www.nowtv.com/deeplink?deeplinkData=$data",
                "B" to "https://www.nowtv.com/deeplink?deeplinkData=" + android.net.Uri.encode(data),
            )) {
                val state = when {
                    nowPkg == null -> "app not found"
                    apps.linkIntent(nowPkg, uri) != null -> "accepted"
                    else -> "not accepted"
                }
                TvScreens.button(column, "NOW test $letter: $name  ($state)") { tryLink(apps, nowPkg, uri) }
            }
        }

        // Channel 5: possible live links, to find the one the 5 app understands.
        TvScreens.heading(column, "Channel 5 tests", 20f)
        val my5Pkg = apps.providerPackages["my5"]
        listOf(
            "my5://channels/5",
            "my5://live/5",
            "my5://channel/5",
            "https://www.my5.tv/channels/5",
            "https://www.channel5.com/live/5",
            "https://www.channel5.com/channel/5",
            "https://www.channel5.com/channels/channel-5",
            "https://www.channel5.com/watch-live/5",
        ).forEachIndexed { i, uri ->
            val state = when {
                my5Pkg == null -> "app not found"
                apps.linkIntent(my5Pkg, uri) != null -> "accepted"
                else -> "not accepted"
            }
            TvScreens.button(column, "5 test ${i + 1}: $uri  ($state)") { tryLink(apps, my5Pkg, uri) }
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
