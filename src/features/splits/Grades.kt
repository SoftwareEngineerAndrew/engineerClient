package adm.features.splits

import adm.kit.Settings
import java.nio.file.Files
import java.util.Locale
import kotlin.math.abs

class Gate(val name: String, val colour: Int)
class Grade(val name: String, val colour: Int, val pb: Boolean = false)

object Grades {
    val floors = listOf("E", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "M1", "M2", "M3", "M4", "M5", "M6", "M7")
    const val DEFAULT = "fast=ff55ff55,okay=ffffff55,slow=ffffaa00"
    private val TIME_RE = Regex("""^(\d+)\s*(?::|m\s*)(\d+(?:\.\d+)?)$""")

    fun gates(s: String): List<Gate> = s.split(',').mapNotNull { e ->
        val i = e.indexOf('=')
        if (i <= 0) return@mapNotNull null
        Gate(e.substring(0, i), e.substring(i + 1).toLongOrNull(16)?.toInt() ?: -1)
    }

    fun write(gates: List<Gate>) = gates.joinToString(",") { "${it.name}=${it.colour.toUInt().toString(16).padStart(8, '0')}" }

    fun typed(t: Times, row: String) = parseRow(t.get(), row)

    fun times(t: Times, row: String, count: Int): List<Double> {
        val mine = typed(t, row)
        return (0 until count).mapNotNull { i -> mine.getOrNull(i) ?: Defaults.gate(t.floor, row, i, count) }
    }

    fun type(t: Times, row: String, index: Int, value: Double?) {
        val map = parseFloor(t.get()).toMutableMap()
        val list = map[row]?.toMutableList() ?: mutableListOf()
        while (list.size <= index) list += null
        list[index] = value
        while (list.isNotEmpty() && list.last() == null) list.removeAt(list.size - 1)
        if (list.isEmpty()) map.remove(row) else map[row] = list
        t.set(writeFloor(map, pace(t)))
    }

    fun drop(t: Times, index: Int) {
        val map = parseFloor(t.get()).toMutableMap()
        for (k in map.keys.toList()) {
            val list = map[k]!!.toMutableList()
            if (index < list.size) list.removeAt(index)
            while (list.isNotEmpty() && list.last() == null) list.removeAt(list.size - 1)
            if (list.isEmpty()) map.remove(k) else map[k] = list
        }
        val p = pace(t)
        val next = if (p.startsWith("g")) p.drop(1).toIntOrNull()?.let { if (it == index) "usual" else if (it > index) "g${it - 1}" else p } ?: p else p
        t.set(writeFloor(map, next))
    }

    fun pace(t: Times): String {
        val s = t.get()
        return s.split(';').firstOrNull { it.startsWith("@pace=") }?.drop(6) ?: "usual"
    }

    fun pace(t: Times, target: String) = t.set(writeFloor(parseFloor(t.get()), target))

    fun target(t: Times, row: String, count: Int, server: Boolean): Double? = when (val p = pace(t)) {
        "best" -> History.best(t.floor, row, server) ?: Defaults.best(t.floor, row)
        "usual" -> History.median(t.floor, row, server) ?: Defaults.median(t.floor, row)
        else -> if (p.startsWith("g")) p.drop(1).toIntOrNull()?.let { times(t, row, count).getOrNull(it) } else null
    }

    fun grade(t: Times, row: String, seconds: Double, gates: List<Gate>, slower: Int, pbColour: Int, best: Double?): Grade {
        if (best != null && seconds < best - 1e-6) return Grade("PB", pbColour, pb = true)
        val cuts = times(t, row, gates.size)
        for (i in gates.indices) {
            val cut = cuts.getOrNull(i) ?: continue
            if (seconds <= cut) return Grade(gates[i].name, gates[i].colour)
        }
        return Grade("slower", slower)
    }

    fun parse(s: String): Double? {
        val t = s.trim().lowercase().removeSuffix("s")
        if (t.isEmpty()) return null
        val m = TIME_RE.matchEntire(t)
        if (m != null) return m.groupValues[1].toInt() * 60 + m.groupValues[2].toDouble()
        return t.toDoubleOrNull()?.takeIf { it >= 0 }
    }

    fun seconds(v: Double) = "%.2f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.')

    private fun parseFloor(s: String): Map<String, List<Double?>> = s.split(';').mapNotNull { e ->
        if (e.startsWith("@")) return@mapNotNull null
        val i = e.indexOf('=')
        if (i <= 0) return@mapNotNull null
        e.substring(0, i) to e.substring(i + 1).split(',').map { it.toDoubleOrNull() }
    }.toMap()

    private fun parseRow(s: String, row: String): List<Double?> = parseFloor(s)[row].orEmpty()

    private fun writeFloor(m: Map<String, List<Double?>>, pace: String) =
        (listOfNotNull(("@pace=$pace").takeIf { pace != "usual" }) +
            m.entries.map { (k, v) -> "$k=${v.joinToString(",") { it?.let(::seconds) ?: "" }}" }).joinToString(";")
}

object Defaults {
    private val data: Map<Pair<String, String>, List<Double>> by lazy {
        val stream = Defaults::class.java.getResourceAsStream("/splits/gates.txt") ?: return@lazy emptyMap()
        stream.bufferedReader().readLines().mapNotNull { line ->
            val p = line.trim().split(' ')
            if (p.size < 22 || p[0].startsWith("#")) return@mapNotNull null
            (p[0] to p[1]) to p.drop(2).mapNotNull { it.toDoubleOrNull() }
        }.toMap()
    }

    fun gate(floor: String, row: String, index: Int, count: Int): Double? {
        val list = data[floor to row] ?: return null
        val p = if (count <= 1) 50 else 10 + index * 65 / (count - 1)
        val i = (p / 5).coerceIn(1, list.size - 1)
        return list[i]
    }

    fun best(floor: String, row: String) = data[floor to row]?.firstOrNull()
    fun median(floor: String, row: String) = data[floor to row]?.getOrNull(10)
}

object History {
    class Record(
        var bestMs: Long? = null,
        var bestTicks: Int? = null,
        val samples: ArrayDeque<Pair<Long, Int>> = ArrayDeque(),
    )

    private const val KEEP = 50
    private val file by lazy { Settings.configDir.resolve("adm-splits.txt") }
    private val records = LinkedHashMap<Pair<String, String>, Record>()
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        if (!Files.exists(file)) return
        for (line in runCatching { Files.readAllLines(file) }.getOrDefault(emptyList())) {
            val p = line.trim().split(' ')
            if (p.size < 4) continue
            val r = Record(p[2].toLongOrNull(), p[3].toIntOrNull())
            for (s in p.drop(4)) {
                val pair = s.split('/')
                val ms = pair.getOrNull(0)?.toLongOrNull() ?: continue
                val ticks = pair.getOrNull(1)?.toIntOrNull() ?: continue
                r.samples.addLast(ms to ticks)
            }
            records[p[0] to p[1]] = r
        }
    }

    fun save() {
        val text = records.entries.joinToString("\n") { (k, r) ->
            "${k.first} ${k.second} ${r.bestMs ?: "-"} ${r.bestTicks ?: "-"} " +
                r.samples.joinToString(" ") { "${it.first}/${it.second}" }
        }
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
    }

    fun of(floor: String, row: String): Record? {
        load()
        return records[floor to row]
    }

    fun best(floor: String, row: String, server: Boolean): Double? = of(floor, row)?.let {
        if (server) it.bestTicks?.let { t -> t / 20.0 } else it.bestMs?.let { m -> m / 1000.0 }
    }

    fun median(floor: String, row: String, server: Boolean): Double? {
        val s = of(floor, row)?.samples ?: return null
        if (s.isEmpty()) return null
        val v = s.map { if (server) it.second / 20.0 else it.first / 1000.0 }.sorted()
        return v[v.size / 2]
    }

    fun record(floor: String, row: String, ms: Long, ticks: Int, server: Boolean): Pair<Boolean, Double?> {
        load()
        val r = records.getOrPut(floor to row) { Record() }
        val was = best(floor, row, server)
        if (r.bestMs == null || ms < r.bestMs!!) r.bestMs = ms
        if (r.bestTicks == null || ticks < r.bestTicks!!) r.bestTicks = ticks
        r.samples.addLast(ms to ticks)
        while (r.samples.size > KEEP) r.samples.removeFirst()
        save()
        val now = if (server) ticks / 20.0 else ms / 1000.0
        return (was != null && now < was - 1e-6) to was
    }

    fun importBest(floor: String, row: String, seconds: Double) {
        load()
        val r = records.getOrPut(floor to row) { Record() }
        val ms = (seconds * 1000).toLong()
        val ticks = (seconds * 20).toInt()
        if (r.bestMs == null || ms < r.bestMs!!) r.bestMs = ms
        if (r.bestTicks == null || ticks < r.bestTicks!!) r.bestTicks = ticks
    }

    fun clear() {
        records.clear()
        save()
    }

    fun diff(now: Double, was: Double) = (if (now < was) "-" else "+") + Grades.seconds(abs(now - was)) + "s"
}
