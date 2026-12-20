package uk.tvguide

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {
    private lateinit var guideList: RecyclerView
    private lateinit var timeRuler: FrameLayout
    private lateinit var nowLine: View
    private lateinit var status: TextView
    private lateinit var clock: TextView
    private lateinit var dayLabel: TextView
    private lateinit var settingsButton: Button
    private lateinit var infoChannel: TextView
    private lateinit var infoTitle: TextView
    private lateinit var infoTime: TextView
    private lateinit var infoApp: TextView

    private val scope = MainScope()
    private val ticker = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var catalog: Catalog
    private lateinit var repo: GuideRepository
    private lateinit var sky: SkyListings
    private var launcher: ChannelLauncher? = null
    private val adapter = GuideAdapter(this)
    private var loadJob: Job? = null

    private var channels: List<GuideChannel> = emptyList()
    private var winStart = 0L
    private var focusTime = 0L
    private var focusRow = 0
    private var focusKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        guideList = findViewById(R.id.guideList)
        timeRuler = findViewById(R.id.timeRuler)
        nowLine = findViewById(R.id.nowLine)
        status = findViewById(R.id.status)
        clock = findViewById(R.id.clock)
        dayLabel = findViewById(R.id.dayLabel)
        settingsButton = findViewById(R.id.settingsButton)
        infoChannel = findViewById(R.id.infoChannel)
        infoTitle = findViewById(R.id.infoTitle)
        infoTime = findViewById(R.id.infoTime)
        infoApp = findViewById(R.id.infoApp)

        prefs = Prefs(this)
        repo = GuideRepository(this)
        sky = SkyListings(this)
        catalog = Catalog.parse(assets.open("catalog.json").bufferedReader().use { it.readText() })

        guideList.layoutManager = LinearLayoutManager(this)
        guideList.adapter = adapter
        guideList.itemAnimator = null
        guideList.setItemViewCacheSize(4)

        settingsButton.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        settingsButton.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_DOWN && channels.isNotEmpty()) {
                val first = (guideList.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                focusCell(max(first, 0), focusTime)
                true
            } else false
        }

        focusTime = System.currentTimeMillis()
        winStart = Times.floorHalfHour(focusTime)

        if (!prefs.askedForTvListings &&
            checkSelfPermission(TifChannels.PERMISSION) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.askedForTvListings = true
            requestPermissions(arrayOf(TifChannels.PERMISSION), REQ_TV_LISTINGS)
        }
    }

    override fun onResume() {
        super.onResume()
        tick()
        reload(force = prefs.forceRefresh)
        Updates.checkAndOffer(this, scope, quiet = true)
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_TV_LISTINGS) reload()
    }

    private fun reload(force: Boolean = false) {
        prefs.forceRefresh = false
        if (channels.isEmpty()) showStatus("Loading TV listings…")
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val subscriptions = catalog.nowGroups.filter { it.id in prefs.nowGroups }
                val listed = repo.load(prefs.regionNid, force) + sky.load(subscriptions, force)
                val built = withContext(Dispatchers.Default) {
                    val apps = AppFinder(this@MainActivity, catalog)
                    val tif = TifChannels(this@MainActivity).load()
                    val l = ChannelLauncher(this@MainActivity, catalog, apps, tif, prefs)
                    launcher = l
                    GuideBuilder.build(
                        listed, catalog, prefs.hidePlusOne, prefs.hiddenChannels, prefs.onlyPlayable, l::optionsFor,
                    )
                }
                setChannels(built)
            } catch (e: GuideRepository.NoListings) {
                if (channels.isEmpty()) {
                    showStatus("Couldn't download the TV listings from Freeview.\nCheck the internet connection, then open the guide again.\n\n(${e.cause?.message})")
                }
            }
        }
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }

    private fun setChannels(list: List<GuideChannel>) {
        val hadFocus = guideList.hasFocus()
        channels = list
        adapter.channels = list
        if (list.isEmpty()) {
            adapter.notifyDataSetChanged()
            showStatus(
                if (prefs.onlyPlayable) "None of the channels can be played by the apps on this TV.\nOpen Settings → Check my apps and links."
                else "No channels found for ${Regions.name(prefs.regionNid)}."
            )
            settingsButton.requestFocus()
            return
        }
        status.visibility = View.GONE
        val now = System.currentTimeMillis()
        val minStart = Times.floorHalfHour(now)
        if (winStart < minStart) winStart = minStart
        if (focusTime < now) focusTime = now
        focusRow = list.indexOfFirst { it.key == focusKey }.takeIf { it >= 0 } ?: min(focusRow, list.size - 1)
        guideList.doOnLayout {
            render()
            if (hadFocus || !settingsButton.hasFocus()) focusCell(focusRow, focusTime)
        }
    }

    /** Redraws the grid for the current time window. */
    private fun render() {
        val colWidth = resources.getDimensionPixelSize(R.dimen.channel_col)
        val width = guideList.width - colWidth
        if (width <= 0) return
        adapter.winStart = winStart
        adapter.winEnd = winStart + WINDOW
        adapter.pxPerMs = width.toDouble() / WINDOW
        adapter.now = System.currentTimeMillis()
        adapter.notifyDataSetChanged()

        timeRuler.removeAllViews()
        var t = winStart
        while (t < winStart + WINDOW) {
            timeRuler.addView(TextView(this).apply {
                text = Times.hm(t)
                setTextColor(getColor(R.color.text_dim))
                textSize = 14f
                translationX = ((t - winStart) * adapter.pxPerMs).toFloat()
            })
            t += Times.HALF_HOUR
        }
        dayLabel.text = Times.dayLabel(winStart)
        updateNowLine()
    }

    private fun updateNowLine() {
        val now = System.currentTimeMillis()
        if (adapter.pxPerMs <= 0 || now < winStart || now >= winStart + WINDOW) {
            nowLine.visibility = View.GONE
            return
        }
        nowLine.visibility = View.VISIBLE
        nowLine.translationX = resources.getDimensionPixelSize(R.dimen.channel_col) +
            ((now - winStart) * adapter.pxPerMs).toFloat()
    }

    private fun tick() {
        clock.text = Times.hm(System.currentTimeMillis())
        updateNowLine()
        ticker.removeCallbacksAndMessages(null)
        ticker.postDelayed({ tick() }, 20_000)
    }

    /** Focuses the cell in [row] showing what's on at [time]. */
    private fun focusCell(row: Int, time: Long) {
        if (row !in channels.indices) return
        val holder = guideList.findViewHolderForAdapterPosition(row) as? GuideAdapter.RowHolder
        val cell = holder?.cellAt(time)
        if (cell != null) {
            cell.requestFocus()
        } else {
            adapter.pendingFocus = row to time
            guideList.scrollToPosition(row)
            adapter.notifyItemChanged(row)
        }
    }

    fun onCellFocused(row: Int, p: Programme?) {
        focusRow = row
        val ch = channels.getOrNull(row) ?: return
        focusKey = ch.key
        val now = System.currentTimeMillis()
        infoChannel.text = ch.name
        infoTitle.text = p?.title ?: "No listings"
        infoTime.text = if (p == null) "" else buildString {
            append(Times.range(p.start, p.end)).append("  ·  ").append(Times.relative(p, now))
            p.subtitle?.let { append("  ·  ").append(it) }
        }
        val first = ch.options.firstOrNull()
        infoApp.text = if (first == null) "None of the apps on this TV can play this channel"
        else "OK: watch live in ${first.label}   ·   Hold OK for more options"
    }

    fun onCellClick(row: Int) {
        val ch = channels.getOrNull(row) ?: return
        val l = launcher ?: return
        if (ch.options.isEmpty()) {
            Toast.makeText(this, "None of the apps on this TV can play ${ch.name}", Toast.LENGTH_LONG).show()
            return
        }
        val used = l.launch(ch.options)
        if (used == null) Toast.makeText(this, "Couldn't open ${ch.name}", Toast.LENGTH_LONG).show()
        else Toast.makeText(this, "Opening ${ch.name} in ${used.appLabel}", Toast.LENGTH_SHORT).show()
    }

    fun showOptions(row: Int) {
        val ch = channels.getOrNull(row) ?: return
        val l = launcher ?: return
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (o in ch.options) {
            items += "Watch in ${o.label}, and always use it for this channel" to {
                prefs.setAppFor(ch.key, o.providerId ?: o.appLabel)
                l.launch(listOf(o) + (ch.options - o))
                Unit
            }
        }
        if (prefs.appFor(ch.key) != null) {
            items += "Forget my app choice for this channel" to { prefs.setAppFor(ch.key, null); reload() }
        }
        items += "Hide this channel" to { prefs.hideChannel(ch.key); reload() }
        AlertDialog.Builder(this)
            .setTitle(ch.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** True for keys the guide handles itself, so their key-up is swallowed too. */
    fun isGuideKey(code: Int) = code in GUIDE_KEYS

    fun onCellKey(row: Int, p: Programme?, code: Int): Boolean {
        val ch = channels.getOrNull(row) ?: return false
        val winEnd = winStart + WINDOW
        val minStart = Times.floorHalfHour(System.currentTimeMillis())
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // A long programme running off the right edge: scroll on through it first.
                if (p != null && p.end > winEnd) {
                    winStart += Times.HALF_HOUR
                    focusTime = max(p.start, winStart)
                    render()
                    focusCell(row, focusTime)
                    return true
                }
                val from = p?.end ?: winEnd
                val next = ch.programmes.firstOrNull { it.start >= from } ?: return true
                focusTime = next.start
                var moved = false
                while (next.start >= winStart + WINDOW - SLIVER) {
                    winStart += Times.HALF_HOUR
                    moved = true
                }
                if (moved) render()
                focusCell(row, focusTime)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (p != null && p.start < winStart && winStart > minStart) {
                    winStart -= Times.HALF_HOUR
                    focusTime = max(p.start, winStart)
                    render()
                    focusCell(row, focusTime)
                    return true
                }
                val before = p?.start ?: winStart
                val prev = ch.programmes.lastOrNull { it.end <= before } ?: return true
                if (prev.end <= minStart) return true
                var moved = false
                while (prev.end <= winStart + SLIVER && winStart > minStart) {
                    winStart -= Times.HALF_HOUR
                    moved = true
                }
                focusTime = max(prev.start, winStart)
                if (moved) render()
                focusCell(row, focusTime)
            }
            KeyEvent.KEYCODE_DPAD_UP -> if (row == 0) settingsButton.requestFocus() else focusCell(row - 1, focusTime)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (row < channels.size - 1) focusCell(row + 1, focusTime)
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> focusCell(max(0, row - PAGE), focusTime)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> focusCell(min(channels.size - 1, row + PAGE), focusTime)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> shiftWindow(row, 2 * Times.HOUR)
            KeyEvent.KEYCODE_MEDIA_REWIND -> shiftWindow(row, -2 * Times.HOUR)
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> showOptions(row)
            else -> return false
        }
        return true
    }

    private fun shiftWindow(row: Int, by: Long) {
        val minStart = Times.floorHalfHour(System.currentTimeMillis())
        winStart = max(minStart, winStart + by)
        focusTime = max(System.currentTimeMillis(), winStart)
        render()
        focusCell(row, focusTime)
    }

    private companion object {
        const val REQ_TV_LISTINGS = 1
        const val WINDOW = 2 * Times.HOUR
        /** Don't leave the next programme as a thin sliver at the edge. */
        const val SLIVER = 10 * Times.MINUTE
        const val PAGE = 8
        val GUIDE_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
        )
    }
}
