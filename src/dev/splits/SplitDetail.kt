package com.devgineerclient.splits

// A step is one of the split's own milestones and shows at every level; everything else only Debug shows.
class SplitDetail {

    data class Entry(val label: String, val at: Stamp, val who: String = "", val step: Boolean = false, val note: String = "")

    private val entries = linkedMapOf<String, MutableList<Entry>>()

    fun reset() = entries.clear()

    fun add(split: String, at: Stamp, label: String, who: String = "", step: Boolean = false, note: String = "") {
        add(split, Entry(label, at, who, step, note))
    }

    fun add(split: String, e: Entry) {
        entries.getOrPut(split) { mutableListOf() } += e
    }

    fun replace(split: String, old: Entry, new: Entry) {
        val l = entries[split] ?: return
        val i = l.indexOfFirst { it === old }
        if (i >= 0) l[i] = new
    }

    fun lines(split: String): List<Entry> = entries[split].orEmpty()
}
