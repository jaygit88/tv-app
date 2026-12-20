package uk.tvguide

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.view.Gravity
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

/** One row per channel; each row lays its programmes out along the visible time window. */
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

        /** The cell showing what's on at [t], or the nearest one. */
        fun cellAt(t: Long): View? =
            cells.firstOrNull { (p, _) -> p == null || p.isOn(t) }?.second
                ?: cells.minByOrNull { (p, _) -> abs((p?.start ?: 0L) - t) }?.second
    }

    override fun getItemCount() = channels.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        RowHolder(LayoutInflater.from(parent.context).inflate(R.layout.row_channel, parent, false))

    override fun onBindViewHolder(h: RowHolder, position: Int) {
        val ch = channels[position]
        h.name.text = ch.name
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
        val gap = (3 * density).toInt()
        val cell = TextView(ctx).apply {
            text = label(p, width / density)
            setTextColor(ctx.getColorStateList(R.color.button_text))
            textSize = 15f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            val pad = (10 * density).toInt()
            setPadding(pad, 0, pad, 0)
            setBackgroundResource(if (p != null && p.isOn(now)) R.drawable.cell_now_bg else R.drawable.cell_bg)
            isFocusable = true
            isClickable = true
            isLongClickable = true
            layoutParams = FrameLayout.LayoutParams(max(width - gap, 1), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { leftMargin = left }
            setOnClickListener { host.onCellClick(row) }
            setOnLongClickListener { host.showOptions(row); true }
            setOnFocusChangeListener { _, has -> if (has) host.onCellFocused(row, p) }
            setOnKeyListener { _, code, ev ->
                if (ev.action == KeyEvent.ACTION_DOWN) host.onCellKey(row, p, code) else host.isGuideKey(code)
            }
        }
        h.timeline.addView(cell)
        h.cells += p to cell
    }

    private fun label(p: Programme?, widthDp: Float): CharSequence {
        if (p == null) return "No listings"
        if (widthDp < 110) return p.title
        val sb = SpannableStringBuilder(p.title).append('\n')
        val timeStart = sb.length
        sb.append(Times.range(p.start, p.end))
        sb.setSpan(RelativeSizeSpan(0.8f), timeStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }
}
