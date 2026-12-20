package uk.tvguide

import android.app.Activity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Small helpers for building simple D-pad friendly screens in code. */
object TvScreens {
    fun scrollingColumn(activity: Activity): LinearLayout {
        val d = activity.resources.displayMetrics.density
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((48 * d).toInt(), (27 * d).toInt(), (48 * d).toInt(), (27 * d).toInt())
        }
        activity.setContentView(ScrollView(activity).apply { addView(column) })
        return column
    }

    fun heading(parent: LinearLayout, text: String, size: Float = 28f) = TextView(parent.context).apply {
        this.text = text
        textSize = size
        setTextColor(context.getColor(R.color.text))
        val d = resources.displayMetrics.density
        setPadding(0, (16 * d).toInt(), 0, (8 * d).toInt())
        parent.addView(this)
    }

    fun note(parent: LinearLayout, text: String) = TextView(parent.context).apply {
        this.text = text
        textSize = 15f
        setTextColor(context.getColor(R.color.text_dim))
        val d = resources.displayMetrics.density
        setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
        parent.addView(this)
    }

    fun button(parent: LinearLayout, text: String, onClick: () -> Unit): Button = Button(parent.context).apply {
        this.text = text
        isAllCaps = false
        textSize = 17f
        setTextColor(context.getColorStateList(R.color.button_text))
        setBackgroundResource(R.drawable.button_bg)
        val d = resources.displayMetrics.density
        setPadding((20 * d).toInt(), 0, (20 * d).toInt(), 0)
        textAlignment = TextView.TEXT_ALIGNMENT_VIEW_START
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * d).toInt())
            .apply { topMargin = (6 * d).toInt() }
        setOnClickListener { onClick() }
        parent.addView(this)
    }
}
