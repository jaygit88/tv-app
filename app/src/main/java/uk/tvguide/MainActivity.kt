package uk.tvguide

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.dispose
import coil.load
import android.widget.Toast
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    private lateinit var searchButton: Button
    private lateinit var infoChannel: TextView
    private lateinit var infoTitle: TextView
    private lateinit var infoTime: TextView
    private lateinit var infoDesc: TextView
    private lateinit var liveTag: TextView
    private lateinit var okHint: TextView
    private lateinit var heroImage: ImageView
    private lateinit var optionsScrim: FrameLayout
    private lateinit var optionsPanel: LinearLayout

    private val scope = MainScope()
    private val ticker = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var loader: GuideLoader
    private var launcher: ChannelLauncher? = null
    private val adapter = GuideAdapter(this)
    private var loadJob: Job? = null

    private var channels: List<GuideChannel> = emptyList()
    private var winStart = 0L
    private var focusTime = 0L
    /** The window start the guide set itself (not scrolled by you), so it can keep up with the clock. */
    private var autoStart = 0L
    private var pausedAt = 0L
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
        searchButton = findViewById(R.id.searchButton)
        infoChannel = findViewById(R.id.infoChannel)
        infoTitle = findViewById(R.id.infoTitle)
        infoTime = findViewById(R.id.infoTime)
        infoDesc = findViewById(R.id.infoDesc)
        liveTag = findViewById(R.id.liveTag)
        okHint = findViewById(R.id.okHint)
        heroImage = findViewById(R.id.heroImage)
        optionsScrim = findViewById(R.id.optionsScrim)
        optionsPanel = findViewById(R.id.optionsPanel)
        optionsScrim.setOnClickListener { hideOptions() }

        prefs = Prefs(this)
        loader = GuideLoader(this)
        HomeRow.cleanUp(this)

        guideList.layoutManager = LinearLayoutManager(this)
        guideList.adapter = adapter
        guideList.itemAnimator = null
        guideList.setItemViewCacheSize(4)

        settingsButton.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        searchButton.setOnClickListener { openSearch() }
        val downToGuide = View.OnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_DOWN && channels.isNotEmpty()) {
                val first = (guideList.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                focusCell(max(first, 0), focusTime)
                true
            } else false
        }
        settingsButton.setOnKeyListener(downToGuide)
        searchButton.setOnKeyListener(downToGuide)

        jumpToNow()

        if (!prefs.askedForTvListings &&
            checkSelfPermission(TifChannels.PERMISSION) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.askedForTvListings = true
            requestPermissions(arrayOf(TifChannels.PERMISSION), REQ_TV_LISTINGS)
        }
    }

    private fun openSearch() {
        hideOptions()
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, SearchActivity::class.java), REQ_SEARCH)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            openSearch()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** "Show in guide" from search: jump to that programme. */
    @Deprecated("Activity result API isn't used in this plain-Activity app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_SEARCH || resultCode != RESULT_OK || data == null) return
        val key = data.getStringExtra(SearchActivity.RESULT_CHANNEL) ?: return
        val time = data.getLongExtra(SearchActivity.RESULT_TIME, 0L)
        focusKey = key
        focusTime = time
        winStart = Times.floorHalfHour(time)
        channels.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.let { focusRow = it }
        if (channels.isNotEmpty()) {
            render()
            focusCell(focusRow, focusTime)
        }
    }

    /** Puts the guide back on what's on now. */
    private fun jumpToNow() {
        val now = System.currentTimeMillis()
        focusTime = now
        winStart = Times.floorHalfHour(now)
        autoStart = winStart
    }

    override fun onResume() {
        super.onResume()
        // Back after a while: start from what's on now, not where the guide was left.
        if (pausedAt != 0L && System.currentTimeMillis() - pausedAt > IDLE_RESET) {
            jumpToNow()
            if (channels.isNotEmpty()) {
                render()
                focusCell(focusRow, focusTime)
            }
        }
        pausedAt = 0L
        tick()
        reload(force = prefs.forceRefresh)
        Updates.checkAndOffer(this, scope, quiet = true)
    }

    override fun onPause() {
        super.onPause()
        pausedAt = System.currentTimeMillis()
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
                val (built, l) = loader.load(force)
                launcher = l
                GuideCache.channels = built
                GuideCache.launcher = l
                setChannels(built)
            } catch (e: GuideRepository.NoListings) {
                if (channels.isEmpty()) {
                    showStatus("Couldn't download the TV listings from Freeview.\nCheck the internet connection, then open the guide again.\n\n(${e.cause?.message})")
                }
            }
        }
    }

    /** How far back the guide goes: as far as the listings reach, up to a day. */
    private fun earliestStart(now: Long = System.currentTimeMillis()): Long {
        val first = channels.minOfOrNull { ch -> ch.programmes.firstOrNull()?.start ?: Long.MAX_VALUE } ?: now
        return Times.floorHalfHour(max(min(first, now), now - Times.HOUR * 24))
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
        val minStart = earliestStart(now)
        if (winStart < minStart) winStart = minStart
        if (focusTime < minStart) focusTime = now
        focusRow = list.indexOfFirst { it.key == focusKey }.takeIf { it >= 0 } ?: min(focusRow, list.size - 1)
        guideList.doOnLayout {
            render()
            if (hadFocus || !(settingsButton.hasFocus() || searchButton.hasFocus())) focusCell(focusRow, focusTime)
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
        val dot = (7 * resources.displayMetrics.density).toInt()
        timeRuler.addView(View(this).apply {
            id = R.id.nowDot
            setBackgroundResource(R.drawable.now_dot)
            layoutParams = FrameLayout.LayoutParams(dot, dot).apply { gravity = android.view.Gravity.BOTTOM }
        })
        updateNowLine()
    }

    private fun updateNowLine() {
        val now = System.currentTimeMillis()
        val dot = timeRuler.findViewById<View>(R.id.nowDot)
        if (adapter.pxPerMs <= 0 || now < winStart || now >= winStart + WINDOW) {
            nowLine.visibility = View.GONE
            dot?.visibility = View.GONE
            return
        }
        val x = ((now - winStart) * adapter.pxPerMs).toFloat()
        nowLine.visibility = View.VISIBLE
        nowLine.translationX = resources.getDimensionPixelSize(R.dimen.channel_col) + x
        dot?.visibility = View.VISIBLE
        dot?.translationX = x - 3 * resources.displayMetrics.density
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        clock.text = Times.hm(now)
        // Every few minutes, redraw so the "on now" tiles and progress bars keep up. If you
        // haven't scrolled the guide, it also moves along with the clock.
        if (channels.isNotEmpty() && optionsScrim.visibility != View.VISIBLE && now - adapter.now > REDRAW) {
            val following = winStart == autoStart
            if (following && Times.floorHalfHour(now) != winStart) {
                val wasNow = focusTime <= now
                winStart = Times.floorHalfHour(now)
                autoStart = winStart
                if (wasNow) focusTime = now
            }
            val hadFocus = guideList.hasFocus()
            render()
            if (hadFocus) focusCell(focusRow, focusTime)
        }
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
        val first = ch.options.firstOrNull()
        val sb = android.text.SpannableStringBuilder(if (ch.favourite) "★ ${ch.name}" else ch.name)
        sb.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.accent)), 0, sb.length, 0)
        sb.append("   ·   ").append(if (first == null) "No app on this TV plays it" else "Plays in ${first.appLabel}")
        infoChannel.text = sb
        infoTitle.text = p?.title ?: "No listings"
        val catchUp = p != null && p.end <= now && p.onDemandAt(now)
        liveTag.text = if (catchUp) "CATCH UP" else "LIVE"
        liveTag.backgroundTintList = android.content.res.ColorStateList.valueOf(
            getColor(if (catchUp) R.color.accent else R.color.now_line)
        )
        liveTag.visibility = if (p != null && (p.isOn(now) || catchUp)) View.VISIBLE else View.GONE
        infoTime.text = if (p == null) "" else listOfNotNull(Times.range(p.start, p.end), Times.status(p, now), p.subtitle)
            .joinToString("   ·   ")
        infoDesc.text = p?.description.orEmpty()
        infoDesc.visibility = if (p?.description.isNullOrEmpty()) View.GONE else View.VISIBLE
        okHint.text = if (p != null && p.end <= now) {
            if (catchUp) "Watch on demand" else "Not on catch-up"
        } else when (first?.kind) {
            LaunchOption.Kind.LINK, LaunchOption.Kind.LIST -> "Watch live"
            LaunchOption.Kind.APP -> "Open ${first.appLabel}"
            null -> "No app"
        }
        val url = p?.imageUrl
        if (url == null) {
            heroImage.dispose()
            heroImage.setImageDrawable(null)
        } else if (heroImage.tag != url) {
            heroImage.load(url) { crossfade(250) }
        }
        heroImage.tag = url
    }

    fun onCellClick(row: Int, p: Programme?) {
        val ch = channels.getOrNull(row) ?: return
        val l = launcher ?: return
        val now = System.currentTimeMillis()
        if (p != null && p.end <= now) {
            watchCatchUp(ch, p, l, now)
            return
        }
        if (ch.options.isEmpty()) {
            Toast.makeText(this, "None of the apps on this TV can play ${ch.name}", Toast.LENGTH_LONG).show()
            return
        }
        val used = l.launch(ch.options)
        if (used == null) Toast.makeText(this, "Couldn't open ${ch.name}", Toast.LENGTH_LONG).show()
        else Toast.makeText(this, "Opening ${ch.name} in ${used.appLabel}", Toast.LENGTH_SHORT).show()
    }

    /** Opens a programme that has already been on, in the app that has it on demand. */
    private fun watchCatchUp(ch: GuideChannel, p: Programme, l: ChannelLauncher, now: Long) {
        val found = l.catchUp(ch, p, now)
        if (found == null) {
            Toast.makeText(this, "${p.title} isn't available on catch-up", Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivity(found.first)
            Toast.makeText(this, "Opening ${p.title} in ${found.second}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open ${p.title} in ${found.second}", Toast.LENGTH_LONG).show()
        }
    }

    /** The "hold OK" panel: which app to watch in, remember the choice, or hide the channel. */
    fun showOptions(row: Int) {
        val ch = channels.getOrNull(row) ?: return
        val l = launcher ?: return
        val now = System.currentTimeMillis()
        val p = ch.programmeAt(focusTime) ?: ch.programmeAt(now)
        val d = resources.displayMetrics.density
        val inflater = LayoutInflater.from(this)
        optionsPanel.removeAllViews()

        fun text(t: CharSequence, size: Float, color: Int, medium: Boolean = false, top: Int = 0) =
            TextView(this).apply {
                text = t
                textSize = size
                setTextColor(getColor(color))
                if (medium) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = (top * d).toInt() }
                optionsPanel.addView(this)
            }

        text(if (ch.favourite) "★ ${ch.name}" else ch.name, 10f, R.color.accent, medium = true)
        text(p?.title ?: "No listings", 20f, R.color.text, medium = true, top = 4)
        if (p != null) text("${Times.range(p.start, p.end)}   ·   ${Times.status(p, now)}", 10f, R.color.text_dim, top = 3)
        text("WATCH IN", 8.5f, R.color.text_dim, medium = true, top = 22).letterSpacing = 0.1f

        val focusables = ArrayList<View>()
        ch.options.forEachIndexed { i, o ->
            val item = inflater.inflate(R.layout.option_item, optionsPanel, false)
            item.findViewById<ImageView>(R.id.optionIcon)
                .setImageResource(if (o.kind == LaunchOption.Kind.APP) R.drawable.ic_screen else R.drawable.ic_play)
            item.findViewById<TextView>(R.id.optionTitle).text = o.appLabel
            item.findViewById<TextView>(R.id.optionSubtitle).text = when (o.kind) {
                LaunchOption.Kind.LINK -> "Opens ${ch.name} live"
                LaunchOption.Kind.LIST -> "From the TV's channel list"
                LaunchOption.Kind.APP -> "Opens the app's home screen"
            } + if (i == 0) "   ·   used now" else ""
            item.setOnClickListener {
                hideOptions()
                l.launch(listOf(o) + (ch.options - o))
            }
            optionsPanel.addView(item)
            focusables += item
        }
        if (ch.options.isEmpty()) text("None of the apps on this TV can play this channel.", 11f, R.color.text_secondary, top = 8)

        optionsPanel.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.divider))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * d).toInt())
                .apply { topMargin = (14 * d).toInt(); bottomMargin = (6 * d).toInt() }
        })

        fun action(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11f
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            stateListAnimator = null
            setTextColor(getColorStateList(R.color.button_text))
            setBackgroundResource(R.drawable.action_bg)
            setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (34 * d).toInt())
                .apply { topMargin = (2 * d).toInt() }
            setOnClickListener { onClick() }
            optionsPanel.addView(this)
            focusables += this
        }

        if (p != null && p.isOn(now) && l.catchUp(ch, p, now) != null) {
            action("Watch from the start") { hideOptions(); watchCatchUp(ch, p, l, now) }
        }
        val favs = prefs.favourites
        if (ch.key in favs) {
            if (favs.indexOf(ch.key) > 0) {
                action("Move up in favourites") { prefs.moveFavouriteUp(ch.key); hideOptions(); reload() }
            }
            action("Remove from favourites") { prefs.removeFavourite(ch.key); hideOptions(); reload() }
        } else {
            action("Add to favourites") { prefs.addFavourite(ch.key); hideOptions(); reload() }
        }

        val chosen = prefs.appFor(ch.key)
        val first = ch.options.firstOrNull()
        if (chosen != null) {
            action("Forget my app choice for ${ch.name}") { prefs.setAppFor(ch.key, null); hideOptions(); reload() }
        } else if (first != null && ch.options.size > 1) {
            action("Always use ${first.appLabel} for ${ch.name}") {
                prefs.setAppFor(ch.key, first.providerId ?: first.appLabel); hideOptions(); reload()
            }
        }
        action("Hide this channel") { prefs.hideChannel(ch.key); hideOptions(); reload() }

        optionsPanel.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        text("BACK  Close", 9f, R.color.text_dim)

        guideList.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        settingsButton.isFocusable = false
        searchButton.isFocusable = false
        optionsScrim.visibility = View.VISIBLE
        optionsPanel.translationX = 320 * d
        optionsPanel.animate().translationX(0f).setDuration(180).start()
        focusables.firstOrNull()?.requestFocus()
    }

    private fun hideOptions() {
        if (optionsScrim.visibility != View.VISIBLE) return
        optionsScrim.visibility = View.GONE
        guideList.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        settingsButton.isFocusable = true
        searchButton.isFocusable = true
        focusCell(focusRow, focusTime)
    }

    @Deprecated("Back closes the options panel first")
    override fun onBackPressed() {
        if (optionsScrim.visibility == View.VISIBLE) hideOptions() else super.onBackPressed()
    }

    /** True for keys the guide handles itself, so their key-up is swallowed too. */
    fun isGuideKey(code: Int) = code in GUIDE_KEYS

    fun onCellKey(row: Int, p: Programme?, code: Int): Boolean {
        val ch = channels.getOrNull(row) ?: return false
        val winEnd = winStart + WINDOW
        val minStart = earliestStart()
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
            KeyEvent.KEYCODE_DPAD_UP -> if (row == 0) searchButton.requestFocus() else focusCell(row - 1, focusTime)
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
        val now = System.currentTimeMillis()
        winStart = max(earliestStart(now), winStart + by)
        // Land on what's on now when it's in view, otherwise the start of the window.
        focusTime = if (now in winStart until winStart + WINDOW) now else winStart
        render()
        focusCell(row, focusTime)
    }

    companion object {
        private const val REQ_TV_LISTINGS = 1
        private const val REQ_SEARCH = 2
        private const val WINDOW = 2 * Times.HOUR
        /** Don't leave the next programme as a thin sliver at the edge. */
        private const val SLIVER = 10 * Times.MINUTE
        private const val PAGE = 8
        /** Away from the guide this long, it reopens on what's on now. */
        private const val IDLE_RESET = 5 * Times.MINUTE
        private const val REDRAW = 3 * Times.MINUTE
        private val GUIDE_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
        )
    }
}
