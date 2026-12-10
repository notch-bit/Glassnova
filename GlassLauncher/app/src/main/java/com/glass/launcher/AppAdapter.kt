package com.glass.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView

class AppEntry(
    val label: String,
    val pkg: String,
    val component: ComponentName,
    val icon: Drawable
) {
    val key: String = label.lowercase()
}

/** Minimal adapter: view recycling + in-memory filter. No RecyclerView needed. */
class AppAdapter(private val ctx: Context) : BaseAdapter() {

    private class Holder(val icon: ImageView, val label: TextView)

    private var all: List<AppEntry> = emptyList()
    private var shown: List<AppEntry> = emptyList()
    private var query = ""

    fun submit(list: List<AppEntry>) {
        all = list
        applyFilter()
    }

    fun filter(q: String) {
        query = q.trim().lowercase()
        applyFilter()
    }

    private fun applyFilter() {
        shown = if (query.isEmpty()) all else {
            // prefix matches first, then substring matches
            val (prefix, rest) = all.filter { it.key.contains(query) }.partition { it.key.startsWith(query) }
            prefix + rest
        }
        notifyDataSetChanged()
    }

    override fun getCount() = shown.size
    override fun getItem(position: Int): AppEntry = shown[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(ctx).inflate(R.layout.item_app, parent, false).also {
            it.tag = Holder(it.findViewById(R.id.icon), it.findViewById(R.id.label))
        }
        val h = v.tag as Holder
        val app = shown[position]
        h.icon.setImageDrawable(app.icon)
        h.label.text = app.label
        return v
    }
}
