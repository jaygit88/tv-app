package uk.tvguide

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import coil.load
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Search for a programme or film: when it's on TV, whether it's on catch-up, and which of
 * iPlayer, ITVX and Channel 4 has it on demand. Choosing a result opens it in that app.
 */
class SearchActivity : Activity() {
    private lateinit var box: EditText
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private val scope = MainScope()
    private val typing = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var lastQuery = ""
    private lateinit var onDemand: OnDemandSearch
    private lateinit var catalog: Catalog

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        box = findViewById(R.id.searchBox)
        status = findViewById(R.id.searchStatus)
        results = findViewById(R.id.searchResults)
        onDemand = OnDemandSearch(this)
        catalog = GuideLoader(this).catalog

        box.setOnEditorActionListener { _, action, ev ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE ||
                ev?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                search(box.text.toString(), force = true)
                hideKeyboard()
                results.getChildAt(0)?.let { first -> first.post { focusFirstResult() } }
                true
            } else false
        }
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                typing.removeCallbacksAndMessages(null)
                typing.postDelayed({ search(s.toString()) }, 700)
            }
        })
        intent.getStringExtra(EXTRA_QUERY)?.let { box.setText(it) }
        status.text = "Type with the remote or your phone, or use the keyboard's microphone."

        if (GuideCache.channels.isEmpty()) {
            // Opened without the guide having loaded: fetch the listings ourselves.
            scope.launch {
                try {
                    val (ch, l) = GuideLoader(this@SearchActivity).load()
                    GuideCache.channels = ch
                    GuideCache.launcher = l
                    if (lastQuery.isNotEmpty()) search(lastQuery, force = true)
                } catch (_: Exception) {
                }
            }
        }
        box.requestFocus()
    }

    override fun onDestroy() {
        super.onDestroy()
        typing.removeCallbacksAndMessages(null)
        scope.cancel()
    }

    private fun hideKeyboard() =
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)

    private fun focusFirstResult() {
        for (i in 0 until results.childCount) {
            val v = results.getChildAt(i)
            if (v.isFocusable) { v.requestFocus(); return }
        }
    }

    private fun search(raw: String, force: Boolean = false) {
        val query = raw.trim()
        if (query.length < 2) return
        if (query == lastQuery && !force) return
        lastQuery = query
        job?.cancel()
        results.removeAllViews()
        val now = System.currentTimeMillis()
        val channels = GuideCache.channels

        val upcoming = ListingSearch.upcoming(channels, query, now)
        val catchUp = ListingSearch.catchUp(channels, query, now)
        if (upcoming.isNotEmpty()) {
            heading("On TV")
            upcoming.forEach { listingRow(it, now) }
        }
        if (catchUp.isNotEmpty()) {
            heading("On catch-up from today's TV")
            catchUp.forEach { listingRow(it, now) }
        }
        status.text = "Searching iPlayer, ITVX and Channel 4…"

        job = scope.launch {
            val found = onDemand.search(query)
            if (query != lastQuery) return@launch
            val installed = GuideCache.launcher?.apps?.providerPackages.orEmpty()
            for (s in found.sortedByDescending { it.providerId in installed }) {
                val label = catalog.provider(s.providerId)?.label ?: s.providerId
                if (s.hits.isEmpty()) continue
                heading("On demand in $label" + if (s.providerId !in installed) "  ·  app not installed" else "")
                s.hits.take(12).forEach { onDemandRow(it, label) }
            }
            val failed = found.filter { it.failed }.map { catalog.provider(it.providerId)?.label ?: it.providerId }
            val total = upcoming.size + catchUp.size + found.sumOf { it.hits.size }
            status.text = listOfNotNull(
                if (total == 0) "Nothing found for \"$query\"." else null,
                if (failed.isNotEmpty()) "Couldn't search ${failed.joinToString(" or ")} just now." else null,
            ).joinToString("  ").ifEmpty { "Results for \"$query\"" }
        }
    }

    private fun heading(text: String) {
        val d = resources.displayMetrics.density
        results.addView(TextView(this).apply {
            this.text = text.uppercase()
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(getColor(R.color.text_dim))
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(0, (18 * d).toInt(), 0, (2 * d).toInt())
        })
    }

    private fun row(title: String, meta: CharSequence, desc: String?, image: String?, action: String, onClick: () -> Unit) {
        val item = LayoutInflater.from(this).inflate(R.layout.search_item, results, false)
        item.findViewById<TextView>(R.id.searchTitle).text = title
        item.findViewById<TextView>(R.id.searchMeta).text = meta
        item.findViewById<TextView>(R.id.searchDesc).apply {
            text = desc.orEmpty()
            visibility = if (desc.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        item.findViewById<TextView>(R.id.searchAction).text = action
        val thumb = item.findViewById<ImageView>(R.id.searchThumb)
        if (image != null) thumb.load(image) { crossfade(150) } else thumb.setImageResource(R.drawable.ic_tv)
        thumb.clipToOutline = true
        item.setOnClickListener { onClick() }
        item.setOnFocusChangeListener { v, has -> if (has) v.parent.requestChildFocus(v, v) }
        results.addView(item)
    }

    private fun listingRow(hit: ListingHit, now: Long) {
        val (ch, p) = hit
        val finished = p.end <= now
        val meta = "${ch.name}   ·   ${Times.dayLabel(p.start)} ${Times.range(p.start, p.end)}   ·   " +
            if (finished) "Finished" else Times.relative(p, now)
        val action = when {
            finished -> "Watch on demand"
            p.isOn(now) -> if (ch.options.isEmpty()) "No app" else "Watch live"
            else -> "Show in guide"
        }
        row(p.title, meta, p.description ?: p.subtitle, p.imageUrl, action) {
            val l = GuideCache.launcher
            when {
                l == null -> Unit
                finished -> l.catchUp(ch, p, System.currentTimeMillis())?.let { open(it.first, p.title, it.second) }
                    ?: toast("${p.title} isn't available on catch-up")
                p.isOn(now) && ch.options.isNotEmpty() ->
                    if (l.launch(ch.options) == null) toast("Couldn't open ${ch.name}")
                p.isOn(now) -> toast("None of the apps on this TV can play ${ch.name}")
                else -> {
                    setResult(RESULT_OK, Intent().putExtra(RESULT_CHANNEL, ch.key).putExtra(RESULT_TIME, p.start))
                    finish()
                }
            }
        }
    }

    private fun onDemandRow(hit: OnDemandHit, appLabel: String) {
        val meta = listOfNotNull(appLabel, hit.kind, if (hit.paid) "ITVX Premium" else null).joinToString("   ·   ")
        row(hit.title, meta, hit.synopsis, hit.imageUrl, "Open in $appLabel") { openOnDemand(hit, appLabel) }
    }

    private fun openOnDemand(hit: OnDemandHit, appLabel: String) {
        val apps = GuideCache.launcher?.apps
        val pkg = apps?.providerPackages?.get(hit.providerId)
        if (apps == null || pkg == null) {
            toast("$appLabel isn't installed on this TV")
            return
        }
        scope.launch {
            val link = hit.link ?: hit.bbcBrandId?.let { onDemand.bbcEpisodeLink(it) }
            val intent = link?.let { apps.linkIntent(pkg, it) }
            if (intent != null) {
                open(intent, hit.title, appLabel)
            } else {
                // The app won't take a link to it: open the app so it can be found there.
                apps.launchIntent(pkg)?.let {
                    startActivity(it)
                    toast("Opened $appLabel — search there for ${hit.title}")
                } ?: toast("Couldn't open $appLabel")
            }
        }
    }

    private fun open(intent: Intent, title: String, appLabel: String) {
        try {
            startActivity(intent)
            toast("Opening $title in $appLabel")
        } catch (e: Exception) {
            toast("Couldn't open $title in $appLabel")
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_QUERY = "uk.tvguide.extra.QUERY"
        const val RESULT_CHANNEL = "channel"
        const val RESULT_TIME = "time"
    }
}
