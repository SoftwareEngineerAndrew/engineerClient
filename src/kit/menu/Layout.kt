package adm.kit.menu

import adm.kit.Feature

// features.txt: the tabs and the features in them, by name, in the menu's order. A feature that exists in code is
// found by its id; one in code that the file doesn't name still shows, at the end.
object Layout {
    class Entry(val name: String, val feature: Feature?)
    class Tab(val name: String, val entries: List<Entry>)

    fun read(text: String, features: List<Feature>): List<Tab> {
        val byId = features.associateBy { it.id }
        val tabs = ArrayList<Pair<String, ArrayList<Entry>>>()
        val named = HashSet<String>()
        for (l in text.lines()) {
            if (l.isBlank() || l.trimStart().startsWith("#")) continue
            if (!l[0].isWhitespace()) { tabs += l.trim() to ArrayList(); continue }
            val line = l.substringBefore('<').substringBefore(':').trim()
            val id = Regex("""\[(\w+)]""").find(line)?.groupValues?.get(1)
            id?.let(named::add)
            tabs.lastOrNull()?.second?.add(Entry(line.replace(Regex("""\s*\[\w+]"""), ""), id?.let(byId::get)))
        }
        val rest = features.filter { it.id !in named }.map { Entry(it.id, it) }
        if (rest.isNotEmpty()) tabs += "Other" to ArrayList(rest)
        return tabs.map { Tab(it.first, it.second) }
    }
}
