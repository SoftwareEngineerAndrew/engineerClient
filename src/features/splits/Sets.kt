package adm.features.splits

class Times(val floor: String, val get: () -> String, val set: (String) -> Unit)

object Sets {
    class Entry(var name: String, val floor: String, var data: String)

    private val s = Splits

    fun own(floor: String): Times {
        val t = s.floorTimes[floor]
        return Times(floor, { t?.value ?: "" }, { v -> t?.let { it.value = v } })
    }

    fun all(): List<Entry> = s.sets.value.split('|').mapNotNull { e ->
        val a = e.indexOf('@')
        if (a <= 0) return@mapNotNull null
        val b = e.indexOf(':', a + 1).let { if (it < 0) e.length else it }
        Entry(e.substring(0, a), e.substring(a + 1, b), if (b < e.length) e.substring(b + 1) else "")
    }

    fun on(floor: String) = all().filter { it.floor == floor }

    fun of(name: String): Times? {
        val e = all().firstOrNull { it.name == name } ?: return null
        return Times(e.floor, { all().firstOrNull { it.name == name }?.data ?: "" }, { v -> write(all().onEach { if (it.name == name) it.data = v }) })
    }

    fun picked(floor: String) = picks()[floor]?.takeIf { n -> all().any { it.name == n && it.floor == floor } }

    fun active(floor: String) = picked(floor)?.let(::of) ?: own(floor)

    fun pick(floor: String, name: String?) {
        val m = picks().toMutableMap()
        if (name == null) m.remove(floor) else m[floor] = name
        s.picks.value = m.entries.joinToString(",") { "${it.key}=${it.value}" }
    }

    fun add(floor: String): String {
        val taken = all().map { it.name }.toSet()
        val name = generateSequence(1) { it + 1 }.map { "set $it" }.first { it !in taken }
        write(all() + Entry(name, floor, ""))
        return name
    }

    fun rename(old: String, raw: String) {
        val name = raw.trim().filter { it !in "@|;=,:" }
        if (name.isEmpty() || name == old || all().any { it.name == name }) return
        write(all().onEach { if (it.name == old) it.name = name })
        val m = picks().toMutableMap()
        for ((f, n) in m.entries) if (n == old) m[f] = name
        s.picks.value = m.entries.joinToString(",") { "${it.key}=${it.value}" }
    }

    fun remove(name: String) {
        write(all().filter { it.name != name })
        val m = picks().toMutableMap()
        m.entries.removeAll { it.value == name }
        s.picks.value = m.entries.joinToString(",") { "${it.key}=${it.value}" }
    }

    private fun picks(): Map<String, String> = s.picks.value.split(',').mapNotNull { e ->
        val i = e.indexOf('=')
        if (i <= 0) null else e.substring(0, i) to e.substring(i + 1)
    }.toMap()

    private fun write(list: List<Entry>) {
        s.sets.value = list.joinToString("|") { "${it.name}@${it.floor}:${it.data}" }
    }
}
