package adm.line

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import kotlin.math.abs

// sure: read to the tick as it happened, not worked out afterwards or seen late.
class Moment(val tick: Int, val ms: Long, val what: String, val who: String = "", val sure: Boolean = true)

// Zero-registry plain-text extractor for TextLog component blobs (tags 0, 1, 2) and embedded TeamSet parameters.
object TextPlain {
    fun strip(s: String): String {
        if ('§' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '§' && i + 1 < s.length) i += 2
            else { sb.append(s[i]); i++ }
        }
        return sb.toString()
    }

    fun blob(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return when (bytes[0].toInt() and 0xff) {
            1 -> String(bytes, 1, bytes.size - 1)
            2 -> {
                val r = LogReader().apply { of(bytes, bytes.size, 1) }
                val sb = StringBuilder()
                readSimple(r, sb)
                sb.toString()
            }
            0 -> readNbtText(bytes, 1, bytes.size - 1)
            else -> ""
        }
    }

    // Reads (prefix, suffix) plain text from a TeamSet(method=0 or 2) compact payload.
    fun teamParams(bytes: ByteArray): Pair<String, String> {
        val r = LogReader().apply { of(bytes, bytes.size, 0) }
        readEmbedded(r) // displayName
        val pref = readEmbedded(r)
        val suff = readEmbedded(r)
        return pref to suff
    }

    private fun readEmbedded(r: LogReader): String = when (r.u8()) {
        1 -> String(r.blob())
        2 -> {
            val sb = StringBuilder()
            readSimple(r, sb)
            sb.toString()
        }
        0 -> {
            val raw = r.blob()
            readNbtText(raw, 0, raw.size)
        }
        else -> ""
    }

    private fun readSimple(r: LogReader, sb: StringBuilder) {
        val flags = r.u8()
        val hasText = (flags and 1) != 0
        val hasSibs = (flags and 2) != 0
        val hasTri = (flags and 4) != 0
        val colorCode = flags ushr 3
        if (hasTri) r.u8()
        if (colorCode == 17) { r.u8(); r.u8(); r.u8() }
        if (hasText) sb.append(String(r.blob()))
        if (hasSibs) {
            val n = r.varint()
            repeat(n) { readSimple(r, sb) }
        }
    }

    // Minimal anonymous network-NBT text extractor (tagType + payload, no root name).
    private fun readNbtText(bytes: ByteArray, off: Int, len: Int): String {
        if (len <= 0) return ""
        return try {
            val d = DataInputStream(ByteArrayInputStream(bytes, off, len))
            val sb = StringBuilder()
            val t = d.readUnsignedByte()
            extractTag(d, t, sb, true)
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractTag(d: DataInputStream, type: Int, sb: StringBuilder, collect: Boolean) {
        when (type) {
            0 -> {}
            1 -> d.readByte()
            2 -> d.readShort()
            3 -> d.readInt()
            4 -> d.readLong()
            5 -> d.readFloat()
            6 -> d.readDouble()
            7 -> { val n = d.readInt(); skip(d, n) }
            8 -> {
                val s = d.readUTF()
                if (collect) sb.append(s)
            }
            9 -> {
                val elem = d.readUnsignedByte()
                val n = d.readInt()
                repeat(n) { extractTag(d, elem, sb, collect) }
            }
            10 -> {
                // Compound: in MC text components, "text" (or "") comes before "extra".
                var text: String? = null
                var extra: String? = null
                while (true) {
                    val ct = d.readUnsignedByte()
                    if (ct == 0) break
                    val name = d.readUTF()
                    if (collect && (name == "text" || name == "") && ct == 8) {
                        text = d.readUTF()
                    } else if (collect && name == "extra") {
                        val esb = StringBuilder()
                        extractTag(d, ct, esb, true)
                        extra = esb.toString()
                    } else {
                        extractTag(d, ct, sb, false)
                    }
                }
                if (collect) {
                    if (text != null) sb.append(text)
                    if (extra != null) sb.append(extra)
                }
            }
            11 -> { val n = d.readInt(); skip(d, n * 4) }
            12 -> { val n = d.readInt(); skip(d, n * 8) }
        }
    }

    private fun skip(d: DataInputStream, n: Int) {
        var rem = n
        while (rem > 0) {
            val s = d.skipBytes(rem)
            if (s <= 0) break
            rem -= s
        }
    }
}

// Rejoin-safe server clock anchored to world gameTime packets.
object RunClock {
    var offset: Int? = null
    var behind = false
    private var gt = -1L
    private var ms = 0L
    private var lastG = -1L
    private var lastTick = 0

    fun clear() {
        reset()
        lastG = -1L
        lastTick = 0
    }

    fun reset() {
        offset = null
        behind = false
        gt = -1L
        ms = 0L
    }

    fun time(g: Long, tick: Int, now: Long): Int {
        val agrees = lastG >= 0 && abs((g - lastG) - (tick - lastTick)) <= 2
        lastG = g
        lastTick = tick
        if (!Run.here || !agrees) return 0
        val o = offset
        if (o == null) {
            offset = (tick - g).toInt()
            gt = g
            ms = now
            return 0
        }
        if (gt >= 0 && g < gt - 2) {
            if (behind) Run.start(Run.server)
            return 0
        }
        if (gt >= 0 && g - gt > (now - ms) / 50 + 400) return 0
        gt = g
        ms = now
        val d = (g + o - tick).toInt()
        if (behind) {
            behind = false
            Run.shift(d)
        }
        return d
    }
}

object Phases {
    val all = listOf("open", "blood", "portal", "boss", "maxor", "storm", "terms", "goldor", "necron", "dragons", "end")
    private val bosses = mapOf(
        "F1" to "Bonzo", "M1" to "Bonzo",
        "F2" to "Scarf", "M2" to "Scarf",
        "F3" to "The Professor", "M3" to "The Professor",
        "F4" to "Thorn", "M4" to "Thorn",
        "F5" to "Livid", "M5" to "Livid",
        "F6" to "Sadan", "M6" to "Sadan",
        "F7" to "Maxor", "M7" to "Maxor",
    )
    private val entries = mapOf(
        "Bonzo" to "[BOSS] Bonzo: Gratz for making it this far, but I'm basically unbeatable.",
        "Scarf" to "[BOSS] Scarf: This is where the journey ends for you, Adventurers.",
        "The Professor" to "[BOSS] The Professor: I was burdened with terrible news recently...",
        "Thorn" to "[BOSS] Thorn: Welcome Adventurers! I am Thorn, the Spirit! And host of the Vegan Trials!",
        "Livid" to "[BOSS] Livid: Welcome, you've arrived right on time. I am Livid, the Master of Shadows.",
        "Sadan" to "[BOSS] Sadan: So you made it all the way here... Now you wish to try your luck with me?!",
        "Maxor" to "[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!",
    )
    private val bars = listOf(
        "Wither King" to "dragons",
        "Necron" to "necron",
        "Goldor" to "terms",
        "Storm" to "storm",
        "Maxor" to "maxor",
    )
    private var sawWatcher = false

    fun reset() { sawWatcher = false }

    fun boss(floor: String): String? = bosses[floor]
    fun entry(floor: String): String? = bosses[floor]?.let(entries::get)
    fun watched(): Boolean = sawWatcher

    private fun order(floor: String): List<String> = when (floor) {
        "E" -> listOf("open", "blood", "end")
        "F7" -> listOf("open", "blood", "portal", "boss", "maxor", "storm", "terms", "goldor", "necron", "end")
        "M7" -> listOf("open", "blood", "portal", "boss", "maxor", "storm", "terms", "goldor", "necron", "dragons", "end")
        else -> listOf("open", "blood", "portal", "boss", "end")
    }

    fun reached(what: String, tick: Int, ms: Long, sure: Boolean) {
        if (what == "dragons" && Run.floor != "M7") Run.floorIs("M7")
        else if (what in setOf("maxor", "storm", "terms", "goldor", "necron") && Run.floor.isEmpty()) Run.floorIs("F7")
        if (what == "maxor") reached("boss", tick, ms, sure)
        val t = Run.timeline
        val i = t.indexOfFirst { it.what == what }
        if (i >= 0) {
            if (!t[i].sure && sure) {
                t[i] = Moment(tick, ms, what, sure = true)
                Run.changed()
            }
            return
        }
        if (what != "end") {
            val ord = order(Run.floor)
            val pos = ord.indexOf(what)
            if (pos > 0) {
                for (p in ord.take(pos)) {
                    if (t.none { it.what == p }) t += Moment(tick, ms, p, sure = false)
                }
            }
        }
        t += Moment(tick, ms, what, sure = sure)
        Run.changed()
    }

    fun bar(name: String, tick: Int, ms: Long) {
        if (!Run.here || Run.over) return
        if ("The Watcher" in name) {
            sawWatcher = true
            if (Run.reached("open") && !Run.reached("blood")) reached("blood", tick, ms, false)
            return
        }
        if (!Run.reached("open")) return
        for ((who, phase) in bars) {
            if (who in name) {
                reached(phase, tick, ms, false)
                return
            }
        }
    }

    fun position(x: Double, z: Double, tick: Int, ms: Long) {
        if (!Run.here || Run.over || !Run.reached("open") || Run.reached("boss")) return
        if (Run.floor == "E") return
        if (x >= 0.0 && z >= 0.0) reached("boss", tick, ms, false)
    }
}

object Steps {
    private val lines = mapOf(
        "The Energy Laser is charging up!" to "laser",
        "[BOSS] Maxor: YOU TRICKED ME!" to "hit",
        "[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!" to "hit",
        "The gate has been destroyed!" to "gate",
    )
    private val done = Regex("""^(\S+) (?:activated|completed) a (?:terminal|device|lever)! \((\d+)/(\d+)\)$""")
    private val crystal = Regex("""^(\S{1,16}) picked up an Energy Crystal!$""")
    private val placed = Regex("""^(\d)/(\d) Energy Crystals are now active!$""")
    private const val SAME_HIT = 60

    fun read(m: String, tick: Int, ms: Long) {
        val t = Run.timeline
        lines[m]?.let { what ->
            if (what == "hit" && t.lastOrNull { it.what == "hit" }?.let { tick - it.tick < SAME_HIT } == true) return
            t += Moment(tick, ms, what)
            if (what == "gate") section(tick, ms, "")
            Run.changed()
            return
        }
        crystal.matchEntire(m)?.let {
            t += Moment(tick, ms, "crystal", it.groupValues[1])
            Run.changed()
            return
        }
        placed.matchEntire(m)?.let {
            t += Moment(tick, ms, "placed", "${it.groupValues[1]}/${it.groupValues[2]}")
            Run.changed()
            return
        }
        val d = done.matchEntire(m)?.groupValues ?: return
        t += Moment(tick, ms, "term", "${d[1]} ${d[2]}/${d[3]}")
        if (d[2] != d[3]) {
            Run.changed()
            return
        }
        t += Moment(tick, ms, "full", d[1])
        section(tick, ms, d[1])
        Run.changed()
    }

    private fun section(tick: Int, ms: Long, who: String) {
        val t = Run.timeline
        if (Run.phase != "terms") return
        val since = t.indexOfLast { it.what == "section" || it.what == "terms" }
        if (t.count { it.what == "section" } >= 3) return
        val after = t.drop(since + 1)
        val full = after.lastOrNull { it.what == "full" } ?: return
        if (after.any { it.what == "gate" }) t += Moment(tick, ms, "section", who.ifEmpty { full.who })
    }
}

object RunChat {
    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private const val ROOMY = "[BOSS] The Watcher: Things feel a little more roomy now, eh?"
    private const val BLOOD_DOOR = "The BLOOD DOOR has been opened!"
    private val defeated = Regex("""^\s*☠ Defeated .+ in """)
    private val obtained = Regex("""^(?:\[[^\]]+] )?(\S{1,16}) has obtained (Wither|Blood) Key!$""")
    private val collected = Regex("""^A (Wither|Blood) Key was picked up!$""")
    private val witherDoor = Regex("""^(\S{1,16}) opened a WITHER door!$""")
    private val ghost = Regex("""^ ?☠ (\S+) .*became a ghost\.$""")
    private val entered = Regex("""entered (MM )?The Catacombs, (?:Floor ([IVX]+)|Entrance)!""")
    private val roman = listOf("I", "II", "III", "IV", "V", "VI", "VII")

    private val phases = mapOf(
        "[BOSS] The Watcher: You have proven yourself. You may pass." to "portal",
        "[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!" to "maxor",
        "[BOSS] Storm: Pathetic Maxor, just like expected." to "storm",
        "[BOSS] Goldor: Who dares trespass into my domain?" to "terms",
        "The Core entrance is opening!" to "goldor",
        "[BOSS] Necron: You went further than any human before, congratulations." to "necron",
        "[BOSS] Wither King: You... again?" to "dragons",
    )

    fun read(raw: String, tick: Int, ms: Long) {
        val m = raw.trim()
        if (m.isEmpty()) return
        val t = Run.timeline
        val open = Run.reached("open")
        entered.find(m)?.let { e ->
            if (Run.floor.isEmpty()) {
                val f = e.groupValues[2].ifEmpty { null }?.let {
                    (if (e.groupValues[1].isEmpty()) "F" else "M") + (roman.indexOf(it) + 1)
                } ?: "E"
                Run.floorIs(f)
            }
        }
        if (m == MORT ||
            m.endsWith("Mort: Here, I found this map when I first entered the dungeon.") ||
            m.contains("Mort: You should find it useful if you get lost.")
        ) {
            Phases.reached("open", tick, ms, true)
            return
        }
        if (open && defeated.containsMatchIn(m)) Run.cleared = true
        if (Run.over) return
        if (!open) {
            val earlyKey = obtained.matches(m) || collected.matches(m) || witherDoor.matches(m) || m == BLOOD_DOOR || m.startsWith("[BOSS] The Watcher: ")
            if (!earlyKey) return
            Phases.reached("open", tick, ms, false)
        }

        Steps.read(m, tick, ms)
        val got = obtained.matchEntire(m)?.groupValues
        val key = got?.get(2) ?: collected.matchEntire(m)?.groupValues?.get(1)
        val door = witherDoor.matchEntire(m)?.groupValues
        when {
            key == "Wither" -> {
                Run.witherKeys++
                t += Moment(tick, ms, "key", got?.get(1) ?: "")
                Run.changed()
            }
            key == "Blood" -> {
                Run.bloodKey = true
                if (t.none { it.what == "bloodkey" }) {
                    t += Moment(tick, ms, "bloodkey", got?.get(1) ?: "")
                    Run.changed()
                }
            }
            door != null -> {
                Run.witherKeys = maxOf(0, Run.witherKeys - 1)
                t += Moment(tick, ms, "door", door[1])
                Run.changed()
            }
            m == BLOOD_DOOR -> Run.bloodKey = false
        }
        if (ghost.matches(m)) {
            t += Moment(tick, ms, "death", ghost.matchEntire(m)!!.groupValues[1])
            Run.changed()
        }
        val boss = Phases.boss(Run.floor) ?: "Maxor"
        if (m == Phases.entry(Run.floor)) Phases.reached("boss", tick, ms, true)
        else if (m.startsWith("[BOSS] $boss: ") && Run.reached("portal") && !Run.reached("boss")) {
            Phases.reached("boss", tick, ms, Phases.watched())
        }
        if (m == ROOMY && !Run.reached("roomy")) {
            t += Moment(tick, ms, "roomy")
            Run.changed()
        }
        val greeting = m.startsWith("[BOSS] The Watcher: ") && m !in phases
        val phase = when {
            m == "> EXTRA STATS <" || defeated.containsMatchIn(m) -> "end"
            m == BLOOD_DOOR -> "blood"
            greeting -> if (Run.reached("blood")) return else "blood"
            else -> phases[m] ?: return
        }
        Phases.reached(phase, tick, ms, !greeting || Phases.watched())
    }
}

object Run {
    var server = ""
        private set
    val here get() = Core.inDungeon && Core.server == server && server.isNotEmpty()

    val timeline = mutableListOf<Moment>()
    private var whats = emptySet<String>()
    private var whatsSize = -1
    private var whatsLast: Moment? = null

    var cleared = false
    var floor = ""
        private set
    var witherKeys = 0
    var bloodKey = false

    var version = 0
        private set

    private val listeners = ArrayList<() -> Unit>()

    fun onChange(fn: () -> Unit) { listeners += fn }

    internal fun changed() {
        version++
        for (fn in listeners) fn()
    }

    fun reached(what: String): Boolean {
        val last = timeline.lastOrNull()
        if (timeline.size != whatsSize || last !== whatsLast) {
            whats = timeline.mapTo(HashSet()) { it.what }
            whatsSize = timeline.size
            whatsLast = last
        }
        return what in whats
    }

    val over get() = timeline.lastOrNull()?.what == "end"
    val phase get() = timeline.lastOrNull { it.what in Phases.all }?.what

    fun floorIs(f: String) {
        if (f == floor) return
        floor = f
        changed()
    }

    fun shift(d: Int) {
        val back = timeline.indexOfLast { it.what == "back" }
        if (back < 0 || d == 0) return
        for (i in back until timeline.size) {
            timeline[i].let { timeline[i] = Moment(it.tick + d, it.ms, it.what, it.who, it.sure) }
        }
        changed()
    }

    fun start(srv: String) {
        server = srv
        timeline.clear()
        whats = emptySet()
        whatsSize = -1
        whatsLast = null
        cleared = false
        floor = ""
        witherKeys = 0
        bloodKey = false
        Phases.reset()
        RunClock.reset()
        changed()
    }

    fun reset() {
        start("")
        RunClock.clear()
    }

    // How much real time has gone missing to server lag since open (ms).
    fun lagMs(nowMs: Long = Core.ms, nowTick: Int = Core.serverTick): Long {
        val open = timeline.firstOrNull { it.what == "open" } ?: return 0L
        val end = timeline.lastOrNull { it.what == "end" }
        val dt = (end?.tick ?: nowTick) - open.tick
        val dm = (end?.ms ?: nowMs) - open.ms
        return maxOf(0L, dm - dt * 50L)
    }
}
