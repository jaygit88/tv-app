package uk.tvguide

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.Toast
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var catalog: Catalog
    private lateinit var column: LinearLayout
    private val scope = MainScope()

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        catalog = Catalog.parse(assets.open("catalog.json").bufferedReader().use { it.readText() })
        column = TvScreens.scrollingColumn(this)
        build(0)
    }

    private fun build(focusIndex: Int) {
        column.removeAllViews()
        TvScreens.heading(column, "Settings")
        val buttons = listOf(
            TvScreens.button(column, "Region: ${Regions.name(prefs.regionNid)}") { chooseRegion() },
            TvScreens.button(column, "Hide +1 channels: ${onOff(prefs.hidePlusOne)}") {
                prefs.hidePlusOne = !prefs.hidePlusOne; build(1)
            },
            TvScreens.button(column, "Only show channels my apps can play: ${onOff(prefs.onlyPlayable)}") {
                prefs.onlyPlayable = !prefs.onlyPlayable; build(2)
            },
            TvScreens.button(column, "Subscriptions (NOW, HBO Max): ${nowSummary()}") { chooseNowGroups() },
            TvScreens.button(column, "Open channels in: ${providerName(prefs.alwaysProvider)}") { chooseProvider() },
            TvScreens.button(column, "Home screen \"On now\" row: ${onOff(prefs.homeRow)}") {
                prefs.homeRow = !prefs.homeRow
                if (!prefs.homeRow) HomeRow.remove(this)
                else Toast.makeText(this, "The row will appear after the guide next loads", Toast.LENGTH_SHORT).show()
                build(5)
            },
            TvScreens.button(column, "Show hidden channels again (${prefs.hiddenChannels.size} hidden)") {
                prefs.unhideAll(); build(6)
            },
            TvScreens.button(column, "Download fresh listings now") {
                prefs.forceRefresh = true
                Toast.makeText(this, "Listings will refresh when the guide opens", Toast.LENGTH_SHORT).show()
                finish()
            },
            TvScreens.button(column, "Check my apps and test channel links") {
                startActivity(Intent(this, DiagnosticsActivity::class.java))
            },
            TvScreens.button(column, "Check for updates (you have ${BuildConfig.VERSION_NAME})") {
                Updates.checkAndOffer(this, scope, quiet = false)
            },
        )
        TvScreens.note(
            column,
            "Listings come from freeview.co.uk. Hold OK on a channel in the guide to choose its app, make it a favourite or hide it. Scroll left past now to catch up on earlier programmes.",
        )
        buttons.getOrNull(focusIndex)?.requestFocus()
    }

    private fun onOff(b: Boolean) = if (b) "On" else "Off"

    private fun providerName(id: String?) =
        if (id == null) "Best available for each channel" else catalog.provider(id)?.label ?: id

    private fun nowSummary(): String {
        val chosen = catalog.nowGroups.filter { it.id in prefs.nowGroups }.map { it.label }
        return if (chosen.isEmpty()) "none" else chosen.joinToString(", ")
    }

    private fun chooseNowGroups() {
        val groups = catalog.nowGroups
        val checked = groups.map { it.id in prefs.nowGroups }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle("Which of these do you have?")
            .setMultiChoiceItems(groups.map { it.label }.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Done") { _, _ ->
                prefs.nowGroups = groups.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet()
                build(3)
            }
            .show()
    }

    private fun chooseRegion() {
        val regions = Regions.all
        val current = regions.indexOfFirst { it.first == prefs.regionNid }
        AlertDialog.Builder(this)
            .setTitle("Your Freeview region")
            .setSingleChoiceItems(regions.map { it.second }.toTypedArray(), current) { d, which ->
                prefs.regionNid = regions[which].first
                d.dismiss()
                build(0)
            }
            .show()
    }

    private fun chooseProvider() {
        val ids = listOf<String?>(null) + catalog.providers.map { it.id }
        val current = ids.indexOf(prefs.alwaysProvider)
        AlertDialog.Builder(this)
            .setTitle("Try this app first for every channel it carries")
            .setSingleChoiceItems(ids.map { providerName(it) }.toTypedArray(), current) { d, which ->
                prefs.alwaysProvider = ids[which]
                d.dismiss()
                build(4)
            }
            .show()
    }
}
