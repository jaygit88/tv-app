package uk.tvguide

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One row per channel; each row lays its programmes out as tiles along the time window. */
class GuideAdapter(private val host: MainActivity) : RecyclerView.Adapter<GuideAdapter.RowHolder>() {
    var channels: List<GuideChannel> = emptyList()
    var winStart = 0L
    var winEnd = 0L
    var pxPerMs = 0.0
    var now = 0L

    /** Row and time to focus once that row is (re)bound. */
    var pendingFocus: Pair<Int, Long>? = null

    class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.channelName)
        val app: TextView = view.findViewById(R.id.channelApp)
        val timeline: FrameLayout = view.findViewById(R.id.timeline)
        val cells = ArrayList<Pair<Programme?, View>>()

        /** The tile showing what's on at [t], or the nearest one. */
        fun cellAt(t: Long): View? =
            cells.firstOrNull { (p, _) -> p == null || p.isOn(t) }?.second
                ?: cells.minByOrNull { (p, _) -> abs((p?.start ?: 0L) - t) }?.second
    }

    override fun getItemCount() = channels.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        RowHolder(LayoutInflater.from(parent.context).inflate(R.layout.row_channel, parent, false))

    override fun onBindViewHolder(h: RowHolder, position: Int) {
        val ch = channels[position]
        h.name.text = if (ch.favourite) "★ ${ch.name}" else ch.name
        h.app.text = ch.options.firstOrNull()?.appLabel ?: "No app"
        h.timeline.removeAllViews()
        h.cells.clear()

        val visible = ch.programmes.filter { it.end > winStart && it.start < winEnd }
        if (visible.isEmpty()) {
            addCell(h, position, null, 0, ((winEnd - winStart) * pxPerMs).toInt())
        } else {
            for (p in visible) {
                val left = ((max(p.start, winStart) - winStart) * pxPerMs).toInt()
                val right = ((min(p.end, winEnd) - winStart) * pxPerMs).toInt()
                addCell(h, position, p, left, right - left)
            }
        }

        pendingFocus?.let { (row, t) ->
            if (row == position) {
                pendingFocus = null
                h.cellAt(t)?.let { cell -> cell.post { cell.requestFocus() } }
            }
        }
    }

    private fun addCell(h: RowHolder, row: Int, p: Programme?, left: Int, width: Int) {
        val ctx = h.itemView.context
        val density = ctx.resources.displayMetrics.density
        val gap = (4 * density).toInt()
        val w = max(width - gap, 1)
        val cell = LayoutInflater.from(ctx).inflate(R.layout.cell_programme, h.timeline, false)
        val onNow = p != null && p.isOn(now)
        cell.setBackgroundResource(if (onNow) R.drawable.cell_now_bg else R.drawable.cell_bg)
        cell.clipToOutline = true
        cell.findViewById<TextView>(R.id.cellTitle).text = p?.title ?: "No listings"
        cell.findViewById<TextView>(R.id.cellTime).apply {
            text = if (p == null) "" else Times.range(p.start, p.end)
            visibility = if (p == null || w < 70 * density) View.GONE else View.VISIBLE
        }
        if (p != null && onNow) {
            val fraction = (now - p.start).toDouble() / (p.end - p.start)
            cell.findViewById<View>(R.id.progressTrack).visibility = View.VISIBLE
            val fill = cell.findViewById<View>(R.id.progressFill)
            fill.visibility = View.VISIBLE
            fill.layoutParams = fill.layoutParams.apply { this.width = (w * fraction).toInt() }
        }
        cell.layoutParams = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = left }
        // Finished programmes you can't get on demand are greyed out.
        if (p != null && p.end <= now && !p.onDemandAt(now)) {
            cell.findViewById<View>(R.id.cellTitle).alpha = 0.45f
            cell.findViewById<View>(R.id.cellTime).alpha = 0.45f
        }
        cell.setOnClickListener { host.onCellClick(row, p) }
        cell.setOnLongClickListener { host.showOptions(row); true }
        cell.setOnFocusChangeListener { v, has ->
            // The focused tile lifts slightly, as on the Google TV home screen.
            v.animate().scaleX(if (has) 1.03f else 1f).scaleY(if (has) 1.12f else 1f)
                .translationZ(if (has) 8 * density else 0f).setDuration(120).start()
            if (has) host.onCellFocused(row, p)
        }
        cell.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN) host.onCellKey(row, p, code) else host.isGuideKey(code)
        }
        h.timeline.addView(cell)
        h.cells += p to cell
    }
}
