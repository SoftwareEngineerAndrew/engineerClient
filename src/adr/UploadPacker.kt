package com.engineerclient.adr

import com.google.gson.*
import org.slf4j.LoggerFactory
import org.tukaani.xz.*
import java.io.*
import java.math.BigDecimal
import java.nio.file.*
import java.util.*
import java.util.zip.GZIPInputStream

object UploadPacker {
    private val ENTITY_KINDS = setOf("spawn", "arc", "gone", "name", "stand", "frame")
    private val WORLD = setOf("lib", "dslots", "door", "vol", "chunk", "pal", "skull", "skin", "party", "floor")
    private const val RUN_START = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private val RUN_END = Regex("""^\s*☠ Defeated """)
    private val PRIVATE_LINE = Regex("""^(?:(?:From|To) (?:\[[^\]]+] )?\w{1,16}: |(?:Guild|Officer|Co-op|Friend) > |Friend request from |You are now friends with |-*\s*Friends \(Page |Guild Name: |Total Members: |Online Members: |Offline Members: |-- .+ --$)""")
    private val PRIVATE_ANYWHERE = Regex("""(?i)\bco-op\b|\b(?:joined|left) the guild\b|\bto join (?:their|the|your) guild\b|\bremoved you from your friends\b""")
    private const val COLS_TICKS = 1_000_000_000; private const val COLS_MAX = 100_000; private const val NL = "\n"
    private const val CAM_TOLERANCE = 1.0; private const val CAM_GAP = 1.95; private const val MOUSE_TOLERANCE = 1.0; private const val MOUSE_GAP = 2.0
    private const val COVER_MARGIN = 600; private const val MAX_MOVES = 50; private const val ALIGNED_MARGIN = 40
    private const val LIFE_MARGIN = 10; private const val AGREE_DIST = 1.5; private const val AGREE_SAMPLES = 30
    private const val SKULLS_LINE = 1200; private const val AIR = "minecraft:air"; private const val XZ_MEMORY_KIB = 65536
    private const val SIB_MAX_CHARS = 300_000_000L; private const val SIB_MAX_LINES = 3_000_000; private const val SIB_MAX_LINE = 1 shl 20
    private const val SIB_MAX_IDS = 500_000; private const val SIB_MAX_ROWS = 5_000_000; private const val SIB_MAX_TICK = 1_000_000L
    private const val MAX_BLOCKS = 1_000_000; private const val MAX_PAL = 65_536; private const val MAX_COMPARES = 20_000_000
    private val log = LoggerFactory.getLogger("engineerclient")

    private class Malformed(what: String) : IOException(what)
    private fun obj(line: String) = JsonParser.parseString(line).takeIf { it.isJsonObject }?.asJsonObject ?: throw Malformed("not an object")
    private fun arr(e: JsonElement?) = (e as? JsonArray) ?: throw Malformed("not an array")
    private fun at(a: JsonArray, i: Int) = if (i in 0 until a.size()) a[i] else throw Malformed("index $i of ${a.size()}")
    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: throw Malformed("not a string")
    private fun long(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toLongOrNull() ?: throw Malformed("not a whole number")
    private fun int(e: JsonElement?) = long(e).let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else throw Malformed("$it isn't an int") }
    private fun num(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble

    fun privateChat(text: String) = text.lineSequence().any { val l = it.trim(); PRIVATE_LINE.containsMatchIn(l) || (!l.startsWith("Party > ") && PRIVATE_ANYWHERE.containsMatchIn(l)) }
    fun partyChat(text: String) = text.lineSequence().any { it.trim().startsWith("Party > ") }
    private fun privateChatLine(line: String, party: Boolean) = runCatching { (JsonParser.parseString(line).asJsonObject["m"] as? JsonPrimitive)?.asString?.let { privateChat(it) || (party && partyChat(it)) } ?: false }.getOrDefault(true)

    internal class Proj(val spawn: JsonObject) { val t0 = spawn["t"].asInt; val arcs = JsonArray(); var stuck: JsonArray? = null; val moves = JsonArray(); var gone: Int? = null; var foldable = true }
    class Scan internal constructor(
        val summary: JsonObject, internal val layout: String?, internal val world: List<String>, internal val counts: Map<Int, Int>,
        private val projs: Map<Int, Proj>, internal val self: String, internal val startMs: Long,
        internal val camKeep: List<BooleanArray?>, internal val camTimes: DoubleArray,
        internal val blocks: List<Pair<Long, String>>, internal val mouseKeep: List<BooleanArray?> = emptyList(),
    ) { internal fun fold(id: Int) = projs[id]?.takeIf { it.foldable } }

    fun scan(file: Path, privateRun: Boolean): Scan {
        val summary = JsonObject(); var ticks = 0; var startTick: Int? = null; var endTick: Int? = null; var layout: String? = null
        val world = ArrayList<String>(); val counts = HashMap<Int, Int>(); val projs = HashMap<Int, Proj>(); val flying = HashSet<Int>()
        var self = ""; var startMs = 0L; val frames = ArrayList<DoubleArray>(); var camLines = 0; val mice = ArrayList<DoubleArray>(); var mouseLines = 0; val blocks = BlockReader()
        lines(Files.newInputStream(file)).use { r ->
            for (line in r.lineSequence()) {
                val kind = AdrCodec.kindOf(line) ?: continue; val t = AdrCodec.HEAD_RE.find(line)?.groupValues?.get(2)?.toInt()
                if (t != null && t > ticks && kind !in WORLD) ticks = t; if (kind in WORLD) world += line; blocks.read(kind, line)
                when (kind) {
                    "meta" -> JsonParser.parseString(line).asJsonObject.let { summary.add("self", it["self"]); summary.add("startMs", it["startMs"]); self = it["self"]?.asString ?: ""; startMs = it["startMs"]?.asLong ?: 0L }
                    "cam" -> { JsonParser.parseString(line).asJsonObject.getAsJsonArray("d").forEachIndexed { k, f -> val a = f.asJsonArray; frames += doubleArrayOf(t!! - 1 + a[0].asDouble, a[1].asDouble, a[2].asDouble, camLines.toDouble(), k.toDouble()) }; camLines++ }
                    "mouse" -> { runCatching { JsonParser.parseString(line).asJsonObject.getAsJsonArray("d") }.getOrNull()?.forEachIndexed { k, f -> val a = f.asJsonArray; mice += doubleArrayOf(t!! - 1 + a[0].asDouble, a[1].asDouble, a[2].asDouble, mouseLines.toDouble(), k.toDouble()) }; mouseLines++ }
                    "floor" -> summary.add("floor", JsonParser.parseString(line).asJsonObject["floor"])
                    "party" -> summary.add("party", JsonParser.parseString(line).asJsonObject["m"])
                    "rooms" -> if (line.length > (layout?.length ?: -1)) layout = line
                    "chat" -> JsonParser.parseString(line).asJsonObject["m"]?.asString?.let { m -> if (startTick == null && m.startsWith(RUN_START)) startTick = t ?: 0 else if (RUN_END.containsMatchIn(m)) endTick = t ?: 0 }
                }
                if (kind == "e") {
                    var mine: JsonArray? = null
                    for (m in AdrCodec.ROW_ID_RE.findAll(line)) {
                        val id = m.groupValues[1].toInt(); counts.merge(id, 1, Int::plus)
                        if (id in flying) {
                            val rows = mine ?: JsonParser.parseString(line).asJsonObject.getAsJsonArray("d").also { mine = it }
                            val row = rows.first { it.asJsonArray[0].asInt == id }.asJsonArray; val p = projs.getValue(id)
                            val at = JsonArray().apply { add(t!! - p.t0); for (i in 1 until row.size()) add(row[i]) }
                            if (p.stuck == null) p.stuck = at else if (p.moves.size() < MAX_MOVES) p.moves.add(at) else p.foldable = false
                        }
                    }
                } else if (kind in ENTITY_KINDS || kind == "tag" || (kind == "eq" && line.contains("\"id\":"))) {
                    val id = AdrCodec.ID_RE.find(line)?.groupValues?.get(1)?.toInt() ?: continue; if (kind != "tag") counts.merge(id, 1, Int::plus)
                    when {
                        kind == "spawn" && line.contains("\"v\":[") -> { projs[id] = Proj(JsonParser.parseString(line).asJsonObject); flying += id }
                        id !in flying -> {}
                        kind == "arc" -> projs.getValue(id).let { p -> val l = JsonParser.parseString(line).asJsonObject; p.arcs.add(JsonArray().apply { add(t!! - p.t0); add(l["x"]); add(l["y"]); add(l["z"]); l.getAsJsonArray("v").forEach(::add) }) }
                        kind == "gone" -> { projs.getValue(id).gone = t; flying -= id }
                        else -> projs.getValue(id).foldable = false
                    }
                }
            }
        }
        if (!summary.has("floor")) summary.addProperty("floor", ""); if (!summary.has("party")) summary.add("party", JsonArray()); summary.addProperty("ticks", ticks)
        val cleared = startTick != null && endTick != null && endTick!! > startTick!!; summary.addProperty("cleared", if (cleared) 1 else 0)
        if (privateRun) summary.addProperty("private", 1); if (cleared) summary.addProperty("timeMs", (endTick!! - startTick!!) * 50L)
        val (camKeep, camTimes) = thinCam(frames, camLines)
        return Scan(summary, layout?.replaceFirst(""""k":"rooms"""", """"k":"roomsAll""""), world, counts, projs, self, startMs, camKeep, camTimes, blocks.changes(), thinMouse(mice, mouseLines))
    }

    private fun splitKeep(pts: List<DoubleArray>, kept: BooleanArray, lines: Int): List<BooleanArray?> {
        val keep = arrayOfNulls<BooleanArray>(lines); val counts = IntArray(lines)
        for (f in pts) counts[f[3].toInt()] = maxOf(counts[f[3].toInt()], f[4].toInt() + 1)
        pts.forEachIndexed { i, f -> val li = f[3].toInt(); val a = keep[li] ?: BooleanArray(counts[li]).also { keep[li] = it }; a[f[4].toInt()] = kept[i] }
        return keep.toList()
    }
    private fun thinMouse(pts: MutableList<DoubleArray>, lines: Int): List<BooleanArray?> {
        if (pts.size < 3) return arrayOfNulls<BooleanArray>(lines).toList(); pts.sortBy { it[0] }
        return splitKeep(pts, AdrCodec.greedyThin(pts.size) { k, c ->
            val pk = pts[k]; val pc = pts[c]; val span = pc[0] - pk[0]
            if (span > MOUSE_GAP && c - k > 1 && pc[0] - pts[c - 1][0] <= MOUSE_GAP) return@greedyThin false
            (k + 1 until c).all { j -> val a = if (span > MOUSE_GAP) 0.0 else (pts[j][0] - pk[0]) / span; Math.hypot(pk[1] + (pc[1] - pk[1]) * a - pts[j][1], pk[2] + (pc[2] - pk[2]) * a - pts[j][2]) <= MOUSE_TOLERANCE }
        }, lines)
    }
    private fun thinCam(frames: MutableList<DoubleArray>, lines: Int): Pair<List<BooleanArray?>, DoubleArray> {
        if (frames.size < 3) return arrayOfNulls<BooleanArray>(lines).toList() to DoubleArray(0); frames.sortBy { it[0] }
        val kept = AdrCodec.greedyThin(frames.size) { k, c ->
            val fk = frames[k]; val fc = frames[c]; val span = fc[0] - fk[0]; if (span > CAM_GAP) return@greedyThin false
            (k + 1 until c).all { j -> val a = (frames[j][0] - fk[0]) / span; val yaw = fk[1] + AdrCodec.turn(fc[1] - fk[1]) * a; val pitch = fk[2] + (fc[2] - fk[2]) * a; kotlin.math.abs(AdrCodec.turn(frames[j][1] - yaw)) <= CAM_TOLERANCE && kotlin.math.abs(pitch - frames[j][2]) <= CAM_TOLERANCE }
        }
        val times = frames.indices.filter { kept[it] }.map { val t = Math.floor(frames[it][0]); t + Math.round((frames[it][0] - t) * 10) / 10.0 }.sorted().toDoubleArray()
        return splitKeep(frames, kept, lines) to times
    }

    private class Sibling(val self: String, val startMs: Long, val counts: Map<Int, Int>, val players: Map<String, List<LongRange>>, val blocks: List<Pair<Long, String>>, val mobs: Map<Int, Track>, val lives: Map<Int, List<SibLife>>, val playerAt: Map<String, Track>, val lerp: Int) {
        fun mobAt(id: Int, life: SibLife, t: Long) = mobs[id]?.at(t, lerp)?.takeIf { it[0] >= life.from } ?: doubleArrayOf(t.toDouble(), life.x, life.y, life.z)
    }
    private class SibLife(val from: Long, var to: Long, val x: Double, val y: Double, val z: Double, val type: String?)
    private class Track {
        private var t = LongArray(8); private var p = DoubleArray(24); var n = 0; private set
        fun add(tick: Long, x: Double, y: Double, z: Double) { if (n == t.size) { t = t.copyOf(n * 2); p = p.copyOf(n * 6) }; t[n] = tick; p[3 * n] = x; p[3 * n + 1] = y; p[3 * n + 2] = z; n++ }
        fun sort() { if ((1 until n).all { t[it - 1] <= t[it] }) return; val order = (0 until n).sortedBy { t[it] }; val t2 = LongArray(t.size); val p2 = DoubleArray(p.size); order.forEachIndexed { k, i -> t2[k] = t[i]; for (c in 0..2) p2[3 * k + c] = p[3 * i + c] }; t = t2; p = p2 }
        fun at(at: Long, lerp: Int): DoubleArray? {
            if (n == 0 || t[0] > at) return null; var lo = 0; var hi = n - 1; while (lo < hi) { val m = (lo + hi + 1) ushr 1; if (t[m] <= at) lo = m else hi = m - 1 }
            if (lerp > 0 && lo + 1 < n && t[lo + 1] - t[lo] in 2..lerp.toLong()) { val f = (at - t[lo]).toDouble() / (t[lo + 1] - t[lo]); return doubleArrayOf(t[lo].toDouble(), p[3 * lo] + (p[3 * lo + 3] - p[3 * lo]) * f, p[3 * lo + 1] + (p[3 * lo + 4] - p[3 * lo + 1]) * f, p[3 * lo + 2] + (p[3 * lo + 5] - p[3 * lo + 2]) * f) }
            return doubleArrayOf(t[lo].toDouble(), p[3 * lo], p[3 * lo + 1], p[3 * lo + 2])
        }
    }
    private fun dist(a: DoubleArray, b: DoubleArray) = Math.sqrt((a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]) + (a[3] - b[3]) * (a[3] - b[3]))
    private fun sample(rows: List<DoubleArray>) = if (rows.size <= AGREE_SAMPLES) rows else List(AGREE_SAMPLES) { rows[it * rows.size / AGREE_SAMPLES] }
    private fun covered(life: MobPlan.Life, sib: Sibling, offset: Long, ticks: Int): Boolean {
        if (life.proj) return false; val theirs = sib.lives[life.id] ?: return false
        val s = life.spawn.toLong(); val g = (life.gone ?: ticks).toLong(); var from = s + LIFE_MARGIN; var to = g - LIFE_MARGIN; if (from > to) { from = (s + g) / 2; to = from }
        val sl = theirs.firstOrNull { it.from + offset <= from && it.to + offset >= to } ?: return false; if (sl.type != null && sl.type != life.type) return false
        val pts = sample(life.rows.filter { it[0] >= from && it[0] <= to }).ifEmpty { listOf(doubleArrayOf(from.toDouble(), life.at[0], life.at[1], life.at[2])) }
        return pts.count { q -> dist(sib.mobAt(life.id, sl, q[0].toLong() - offset), q) <= AGREE_DIST } * 10 >= pts.size * 9
    }

    private class BlockReader(private val cat: Catalogue.Blocks? = null) {
        private val pal = HashMap<Int, String>(); private val raw = ArrayList<Triple<Long, String, Int>>()
        private val framed = ArrayList<Pair<Long, String>>(); private var frame: Templates.Frame? = null; private var catOk = false
        fun read(kind: String, line: String) {
            if (kind == "meta" && cat != null) { val catVer = cat.version; catOk = runCatching { int((obj(line)["cat"] as? JsonObject)?.get("blocks")) == catVer }.getOrDefault(false); return }
            if (kind == "roomsAll" && cat != null) { frame = Templates.Frame(obj(line)["r"] as? JsonArray); return }
            if (kind == "btpl") { val f = frame; if (cat != null && catOk && f != null) for (c in decodeBtpl(obj(line), cat, f, MAX_BLOCKS - raw.size - framed.size)) framed += c.t.toLong() to "${c.x},${c.y},${c.z},${c.state}"; return }
            if (kind != "pal" && kind != "block" && kind != "blocks") return; val l = obj(line)
            when (kind) {
                "pal" -> { val i = int(l["i"]); if (pal.size < MAX_PAL || i in pal) pal[i] = str(l["s"]) }
                "block" -> if (raw.size < MAX_BLOCKS) raw += Triple(long(l["t"]), "${int(l["x"])},${int(l["y"])},${int(l["z"])}", int(l["s"]))
                else -> { var t = 0L; var x = 0; var y = 0; var z = 0; for (e in arr(l["d"])) { if (raw.size >= MAX_BLOCKS) break; val b = arr(e); t += long(at(b, 0)); x += int(at(b, 1)); y += int(at(b, 2)); z += int(at(b, 3)); raw += Triple(t, "$x,$y,$z", int(at(b, 4))) } }
            }
        }
        fun changes() = raw.map { (t, at, s) -> t to "$at,${pal[s] ?: "?"}" } + framed
    }
    private fun decodeBtpl(l: JsonObject, cat: Catalogue.Blocks, frame: Templates.Frame, max: Int): List<Templates.Change> {
        val out = ArrayList<Templates.Change>(); var qt = 0L
        for (e in arr(l["s"])) {
            val s = arr(e); if (s.size() < 2 || s.size() % 2 != 0) throw Malformed("device"); qt += long(s[0]); var t = qt; var id = int(s[1]); var i = 0
            while (true) {
                if (id !in cat.pieces.indices) throw Malformed("piece $id"); if (t !in 0..SIB_MAX_TICK) throw Malformed("tick $t")
                out += Templates.pieceCells(cat.pieces[id], frame, t.toInt()) ?: throw Malformed("piece $id isn't in this run")
                if (out.size > max) throw Malformed("too many block changes"); i += 2; if (i >= s.size()) break; t += long(s[i]); val c = int(s[i + 1])
                id = if (c >= 0) cat.next.getOrNull(id)?.getOrNull(c) ?: throw Malformed("next") else -(c.toLong() + 1).toInt()
            }
        }; return out
    }
    private class BlockTemplates(val cat: Catalogue.Blocks, val frame: Templates.Frame, private val pal: Map<Int, String>) {
        private val index = HashMap<String, Int>().apply { for ((i, st) in pal.entries.sortedBy { it.key }) putIfAbsent(st, i) }
        class Result(val streams: List<List<Templates.Piece>>, val rest: List<IntArray>, val all: List<Templates.Change>)
        fun encode(sorted: List<IntArray>): Result? {
            val changes = sorted.map { Templates.Change(it[0], it[1], it[2], it[3], pal[it[4]] ?: return null) }
            val all = if (cat.ends.isEmpty() || AIR !in index) changes else Templates.ends(changes, cat.ends).withIndex().sortedWith(compareBy({ it.value.t }, { it.value.y }, { it.value.z }, { it.value.x }, { it.index })).map { it.value }
            val covered = Templates.pieces(all, frame).filter { p -> cat.id[p.key]?.also { p.id = it } != null }
            val used = BooleanArray(all.size); for (p in covered) for (i in p.idx) used[i] = true
            val streams = Templates.streams(covered).map { s -> s.map { covered[it] } }.sortedWith(compareBy({ it[0].t }, { it[0].id }))
            val rest = all.indices.filter { !used[it] }.map { val c = all[it]; intArrayOf(c.t, c.x, c.y, c.z, index[c.state] ?: return null) }
            return Result(streams, rest, all)
        }
        fun line(streams: List<List<Templates.Piece>>): String {
            var pt = 0
            return AdrCodec.jObj("k" to "btpl", "v" to cat.version, "s" to JsonArray().apply {
                for (st in streams) add(JsonArray().apply { add(st[0].t - pt); add(st[0].id); pt = st[0].t; for (i in 1 until st.size) { val r = cat.next[st[i - 1].id].indexOf(st[i].id); add(st[i].t - st[i - 1].t); add(if (r >= 0) r else -(st[i].id + 1)) } })
            }).toString()
        }
        fun check(lines: List<String>, all: List<Templates.Change>): Boolean {
            fun into(m: HashMap<String, MutableList<String>>, t: Long, x: Int, y: Int, z: Int, st: String) { m.getOrPut("$t,$x,$y,$z") { ArrayList() } += st }
            val want = HashMap<String, MutableList<String>>(); val got = HashMap<String, MutableList<String>>(); for (c in all) into(want, c.t.toLong(), c.x, c.y, c.z, c.state)
            for (line in lines) {
                val l = obj(line)
                when (str(l["k"])) {
                    "btpl" -> for (c in decodeBtpl(l, cat, frame, MAX_BLOCKS)) into(got, c.t.toLong(), c.x, c.y, c.z, c.state)
                    "blocks" -> { var t = 0L; var x = 0; var y = 0; var z = 0; for (e in arr(l["d"])) { val b = arr(e); t += long(b[0]); x += int(b[1]); y += int(b[2]); z += int(b[3]); into(got, t, x, y, z, pal[int(b[4])] ?: return false) } }
                    else -> return false
                }
            }; return got == want
        }
    }
    private fun lineUp(scan: Scan, sib: Sibling): Pair<Long, Int> {
        if (kotlin.math.abs(sib.startMs - scan.startMs) > 3_600_000L) return 0L to COVER_MARGIN
        val guess = (sib.startMs - scan.startMs) / 50; val theirs = HashMap<String, MutableList<Long>>(); for ((t, k) in sib.blocks) theirs.getOrPut(k) { ArrayList() } += t
        val diffs = ArrayList<Long>(); var compares = 0
        pairs@ for ((t, k) in scan.blocks) for (ts in theirs[k] ?: continue) { val d = t - ts; if (kotlin.math.abs(d - guess) <= 400) diffs += d; if (diffs.size > 2000 || ++compares > MAX_COMPARES) break@pairs }
        if (diffs.size < 3) return guess to COVER_MARGIN; diffs.sort(); return diffs[diffs.size / 2] to ALIGNED_MARGIN
    }
    fun pack(file: Path, scan: Scan, sibling: ByteArray?, hideParty: Boolean = false, cat: Catalogue? = null): Pair<Path, Int> {
        val sib = sibling?.let { runCatching { readSibling(it.inputStream(), cat?.blocks, cat?.values, cat?.dict) }.onFailure { e -> log.warn("[ec] adr: a party member's upload couldn't be read, nothing left out: {}", e.toString()) }.getOrNull() }
        if (sib != null) { try { return write(file, scan, sib, hideParty, cat) } catch (e: Exception) { log.warn("[ec] adr: packing with a party member's upload failed, packing it whole", e) } }
        return write(file, scan, null, hideParty, cat)
    }
    private fun write(file: Path, scan: Scan, sibling: Sibling?, hideParty: Boolean, cat: Catalogue?): Pair<Path, Int> {
        val aligned = sibling?.let { lineUp(scan, it) }; val sib = sibling?.takeIf { aligned?.second == ALIGNED_MARGIN }
        if (sibling != null && sib == null) log.info("[ec] adr: a party member's upload doesn't line up with this one, nothing left out")
        val plan = lines(Files.newInputStream(file)).use { MobPlan.read(it.lineSequence()) { id -> scan.fold(id) != null } }
        val ticks = scan.summary["ticks"]?.asInt ?: 0
        val left = sib?.let { s -> plan.lives.values.flatten().filter { covered(it, s, aligned!!.first, ticks) }.toHashSet() } ?: emptySet()
        val players = sib?.let { Players(scan, it, aligned!!, plan.players) }
        val others = lines(Files.newInputStream(file)).use { PlayerPlan.read(it.lineSequence(), scan.self, scan.camTimes) }
        val out = Files.createTempFile("adr-upload-", ".jsonl.xz")
        try { writeTo(file, scan, out, plan, others, left, players, hideParty, cat) } catch (t: Throwable) { Files.deleteIfExists(out); throw t }
        return out to left.size
    }
    private fun writeTo(file: Path, scan: Scan, out: Path, plan: MobPlan, others: PlayerPlan, left: Set<MobPlan.Life>, players: Players?, hideParty: Boolean, cat: Catalogue?) {
        var camLine = 0; var mouseLine = 0
        val blockTpl = cat?.blocks?.let { b ->
            val rooms = scan.layout?.let { runCatching { obj(it)["r"] as? JsonArray }.getOrNull() } ?: return@let null
            val pal = HashMap<Int, String>(); for (l in scan.world) if (AdrCodec.kindOf(l) == "pal") runCatching { val o = obj(l); pal.putIfAbsent(int(o["i"]), str(o["s"])) }
            BlockTemplates(b, Templates.Frame(rooms), pal)
        }
        val file0 = Files.newOutputStream(out); val dict = cat?.dict?.takeIf(::dictUsable); val cut = dict?.let { DictCut(file0, it) }
        val stream = XZOutputStream(cut ?: file0, xzOptions()); if (dict != null) { stream.write(dict.text); stream.flush(); cut!!.cut() }
        BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8), 1 shl 16).use { w ->
            val cols = Stretch(w, blockTpl, cat?.values); val mobs = MobWriter(plan) { it in left }
            val timeline: (String) -> Unit = { l -> if (players == null) cols.put(l) else players.put(l, cols::put) }
            fun put(line: String, timed: Boolean = true) {
                var kept = fold(line, scan) ?: return
                if (kept.startsWith("{\"k\":\"cam\"")) kept = thin(kept, scan.camKeep.getOrNull(camLine++)) ?: return
                if (kept.startsWith("{\"k\":\"mouse\"")) kept = mouse(kept, scan.mouseKeep.getOrNull(mouseLine++)) ?: return
                if (!timed) { if (players?.keepsWorld(kept) != false) { w.write(kept); w.write(NL) }; return }
                others.put(kept) { mobs.put(it, timeline) }
            }
            lines(Files.newInputStream(file)).use { r ->
                var first = true
                for (line in r.lineSequence()) {
                    if (first) {
                        first = false
                        put(runCatching { obj(line).apply { for (k in META_FLAGS) addProperty(k, 1); addProperty("lerp", MobPlan.LERP_GAP); addProperty("plerp", MobPlan.LERP_GAP); val catMeta = AdrCodec.jObj("blocks" to blockTpl?.cat?.version, "values" to cat?.values?.version, "skulls" to cat?.skulls?.version); if (catMeta.size() > 0) add("cat", catMeta) }.toString() }.getOrDefault(line), timed = false)
                        scan.layout?.let { w.write(it); w.write(NL) }
                        val skulls = ArrayList<String>(); for (l in scan.world) if (AdrCodec.kindOf(l) == "skull") skulls += l else put(l, timed = false)
                        val frame = blockTpl?.frame ?: scan.layout?.let { runCatching { Templates.Frame(obj(it)["r"] as? JsonArray) }.getOrNull() }
                        for (l in skullsLines(skulls, cat?.skulls?.takeIf { frame != null }, frame)) { w.write(l); w.write(NL) }; continue
                    }
                    if (!line.startsWith("{") || !line.endsWith("}")) continue; val kind = AdrCodec.kindOf(line)
                    if (kind == "chat" && privateChatLine(line, hideParty)) continue
                    if (kind == "chat") { put(plainChat(line)); continue }; if (kind !in WORLD) put(line)
                }
            }
            others.end { mobs.put(it, timeline) }; mobs.end(timeline); cols.end()
        }
    }
    private val META_FLAGS = listOf("hy", "selfcam", "sthin", "walkyaw", "erel", "eqtab", "pj2", "tab2", "eqfold", "slots2")
    private fun skullsLines(lines: List<String>, cat: Catalogue.Skulls? = null, frame: Templates.Frame? = null): List<String> {
        val at = TreeMap<Triple<Int, Int, Int>, String>(compareBy({ it.first }, { it.third }, { it.second }))
        for (line in lines) runCatching { val l = obj(line); at[Triple(int(l["x"]), int(l["y"]), int(l["z"]))] = (l["tex"] as JsonPrimitive).asString }
        val ids = TreeSet<Int>()
        if (cat != null && frame != null) at.entries.removeIf { (p, tex) ->
            val f = frame.fwd(p.first, p.second, p.third, "") ?: return@removeIf false; val id = cat.id[Catalogue.skullKey(f.space, f.a, f.y, f.b, tex)] ?: return@removeIf false
            if (frame.inv(f.space, f.a, f.y, f.b, "")?.first?.contentEquals(intArrayOf(p.first, p.second, p.third)) != true) return@removeIf false; ids += id; true
        }
        return ids.chunked(SKULLS_LINE * 10).map { part -> var prev = 0; AdrCodec.jObj("k" to "skulls", "v" to cat!!.version, "cat" to AdrCodec.jArr(part.map { (it - prev).also { _ -> prev = it } })).toString() } +
            at.entries.chunked(SKULLS_LINE).map { part -> val tex = LinkedHashMap<String, Int>(); var p = Triple(0, 0, 0); val d = JsonArray().apply { for ((q, t) in part) { add(AdrCodec.jArr(q.first - p.first, q.second - p.second, q.third - p.third, tex.getOrPut(t) { tex.size })); p = q } }; AdrCodec.jObj("k" to "skulls", "tex" to AdrCodec.jArr(tex.keys), "d" to d).toString() }
    }
    private fun xzOptions() = LZMA2Options(9).apply { niceLen = 273; dictSize = 8 shl 20; pb = 0; lc = 4; lp = 0 }
    private fun plainChat(line: String): String = runCatching { val l = obj(line); val c = (l["c"] as? JsonPrimitive)?.asString ?: return line; if ((l["m"] as? JsonPrimitive)?.asString != c.replace(AdrCodec.FORMAT_CODES, "")) return line; l.remove("m"); l.toString() }.getOrDefault(line)
    private fun dictUsable(d: Catalogue.Dict) = d.usable ?: runCatching {
        val b = ByteArrayOutputStream(); XZOutputStream(b, xzOptions()).apply { write(d.text); flush() }
        val all = b.toByteArray(); val start = 12 + ((all[12].toInt() and 0xff) + 1) * 4; all.copyOfRange(start, all.size).contentEquals(d.packed)
    }.getOrDefault(false).also { d.usable = it; if (!it) log.warn("[ec] adr: the shared dictionary doesn't pack the same here, uploading without it") }
    private class DictCut(private val out: OutputStream, private val dict: Catalogue.Dict) : OutputStream() {
        private var head: ByteArrayOutputStream? = ByteArrayOutputStream()
        fun cut() { val b = head!!.toByteArray(); head = null; val start = b.size - dict.packed.size; check(start == 12 + ((b[12].toInt() and 0xff) + 1) * 4 && b.copyOfRange(start, b.size).contentEquals(dict.packed)) { "the dictionary packed differently" }; out.write(byteArrayOf('A'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(), 'd'.code.toByte(), dict.version.toByte())); out.write(b, 0, start) }
        override fun write(b: Int) { head?.write(b) ?: out.write(b) }; override fun write(b: ByteArray, off: Int, len: Int) { head?.write(b, off, len) ?: out.write(b, off, len) }
        override fun flush() { if (head == null) out.flush() }; override fun close() = out.close()
    }
    private fun fold(line: String, scan: Scan): String? {
        val kind = AdrCodec.kindOf(line) ?: return line
        if (kind == "spawn" || kind == "arc" || kind == "gone") { val p = AdrCodec.ID_RE.find(line)?.groupValues?.get(1)?.toInt()?.let(scan::fold) ?: return line; return if (kind == "spawn") ProjPack.line(p).toString() else null }
        if (kind == "e") { if (AdrCodec.ROW_ID_RE.findAll(line).none { scan.fold(it.groupValues[1].toInt()) != null }) return line; val l = JsonParser.parseString(line).asJsonObject; val left = JsonArray().apply { for (e in l.getAsJsonArray("d")) if (scan.fold(e.asJsonArray[0].asInt) == null) add(e) }; return if (left.size() == 0) null else l.apply { add("d", left) }.toString() }
        return line
    }

    private class Stretch(private val w: BufferedWriter, private val blockTpl: BlockTemplates? = null, private val values: Catalogue.Values? = null) {
        private class Item(val t: Int, val rows: JsonArray)
        private var end = -1; private val others = ArrayList<String>(); private val items = mapOf("e" to ArrayList<Item>(), "p" to ArrayList<Item>())
        private val groups = LinkedHashMap<String, ArrayList<JsonObject>>(); private val blocks = ArrayList<IntArray>()
        private val cams = ArrayList<Pair<Int, JsonArray>>(); private val mice = ArrayList<Pair<Int, JsonArray>>(); private val tables = (TABLED_FIELDS + "slot").associateWith { Table() }
        private class Table {
            val index = HashMap<String, Int>(); val order = ArrayList<String>()
            fun of(v: JsonElement, cat: Map<String, Int>?): JsonElement { if (v.isJsonNull || (v is JsonPrimitive && v.isString && v.asString.isEmpty())) return v; cat?.get(Catalogue.canon(v))?.let { return JsonPrimitive(-1 - it) }; val key = v.toString(); index[key]?.let { return JsonPrimitive(it) }; index[key] = order.size; order += key; return v }
            fun reset(size: Int) { while (order.size > size) index.remove(order.removeAt(order.size - 1)) }
        }
        fun put(line: String) {
            val head = AdrCodec.HEAD_RE.find(line); val t = head?.groupValues?.get(2)?.toInt()
            if (t != null && t >= end) { flush(); end = (t / COLS_TICKS + 1) * COLS_TICKS }
            if (end < 0) { w.write(line); w.write(NL); return }; val kind = head?.groupValues?.get(1); if (t == null || kind == null || !take(kind, t, line)) others += line
        }
        private fun take(kind: String, t: Int, line: String): Boolean = runCatching {
            when {
                kind in items -> { items.getValue(kind) += Item(t, JsonParser.parseString(line).asJsonObject.getAsJsonArray("d")); true }
                kind == "block" -> { val l = JsonParser.parseString(line).asJsonObject; if (l.keySet() != BLOCK_KEYS) return false; blocks += intArrayOf(t, int(l["x"]), int(l["y"]), int(l["z"]), int(l["s"])); true }
                kind == "cam" -> { val l = JsonParser.parseString(line).asJsonObject; val d = l.getAsJsonArray("d"); if (l.keySet() != CAM_KEYS || d.any { f -> f !is JsonArray || f.size() != 3 || f.any { scaleInt(it, 2) == null } }) return false; cams += t to d; true }
                kind == "mouse" -> { val l = JsonParser.parseString(line).asJsonObject; val d = l.getAsJsonArray("d"); if (l.keySet() != CAM_KEYS || d.any { f -> f !is JsonArray || f.size() != 3 || scaleInt(f[0], 2) == null || scaleInt(f[1], 1) == null || scaleInt(f[2], 1) == null }) return false; mice += t to d; true }
                kind in GROUPED || (kind == "eq" && line.contains("\"id\":")) || kind in SINGLES -> { groups.getOrPut(kind) { ArrayList() } += JsonParser.parseString(line).asJsonObject; true }
                kind in UI -> { groups.getOrPut("ui") { ArrayList() } += JsonParser.parseString(line).asJsonObject.apply { remove("k"); addProperty("of", kind) }; true }
                else -> false
            }
        }.getOrDefault(false)
        fun end() = flush()
        private fun flush() {
            stuckArrows(); groups["pj"]?.let { groups.remove("pj"); writeProjectiles(projectiles(it)) }; groups["eq"]?.let { groups["eq"] = gear(it) }; foldGear()
            for (kind in BEFORE_MOVES) groups[kind]?.let { write(it) { p -> group(kind, p) } }
            for ((kind, list) in items) if (list.isNotEmpty()) write(list) { encode(kind, it) }
            for ((kind, list) in groups) if (kind !in BEFORE_MOVES) write(list) { p -> group(kind, p) }
            if (blocks.isNotEmpty()) writeBlocks(); if (cams.isNotEmpty()) write(cams, ::camLine); if (mice.isNotEmpty()) write(mice, ::miceLine)
            for (l in others) { w.write(l); w.write(NL) }; items.values.forEach { it.clear() }; groups.clear(); blocks.clear(); cams.clear(); mice.clear(); others.clear()
        }
        private fun writeProjectiles(list: List<JsonObject>) {
            val odd = ArrayList<JsonObject>(); val byType = LinkedHashMap<String, ArrayList<JsonObject>>()
            for (o in list) if (!pjcRow(o)) odd += o else byType.getOrPut(if (o.has("spawn")) "\u0000stuck" else (o["type"] as? JsonPrimitive)?.asString ?: "") { ArrayList() } += o
            for ((key, rows) in byType) write(rows) { pjcLine(if (key.startsWith("\u0000")) null else key, it) }
            if (odd.isNotEmpty()) write(odd) { group("pj", it) }
        }
        private fun pjcRow(o: JsonObject): Boolean {
            if (!PJC_KEYS.containsAll(o.keySet())) return false
            if ((o["t"] as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toLongOrNull() == null || (o["id"] as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toLongOrNull() == null) return false
            if (COORDS.any { k -> (o[k] as? JsonPrimitive)?.takeIf { it.isNumber }?.let { runCatching { BigDecimal(it.asString).stripTrailingZeros().scale() <= 4 }.getOrNull() } != true }) return false
            val p = o["p"] ?: return true; return p is JsonArray && p.size() % 4 == 0 && p.all { (it as? JsonPrimitive)?.takeIf { q -> q.isNumber }?.asString?.toLongOrNull() != null }
        }
        private fun pjcLine(type: String?, rows: List<JsonObject>): String {
            val dec = rows.maxOf { o -> COORDS.maxOf { BigDecimal(o[it].asString).stripTrailingZeros().scale().coerceAtLeast(0) } }
            val np = JsonArray(); val pts = List(4) { ArrayList<Long>() }
            for (o in rows) { val p = o["p"] as? JsonArray; np.add((p?.size() ?: 0) / 4); p?.forEachIndexed { i, v -> pts[i % 4] += v.asLong } }
            val rest = rows.map { o -> JsonObject().apply { for ((k, v) in o.entrySet()) if (k !in PJC_COLUMNS) add(k, v) } }
            val fields = LinkedHashSet<String>().apply { for (o in rest) addAll(o.keySet()) }
            return AdrCodec.jObj(
                "k" to "pjc", "type" to type, "stuck" to if (type == null) 1 else null, "d" to dec, "t" to deltas(rows.map { it["t"].asLong }), "id" to deltas(rows.map { it["id"].asLong }),
                "x" to deltas(rows.map { BigDecimal(it["x"].asString).movePointRight(dec).longValueExact() }), "y" to deltas(rows.map { BigDecimal(it["y"].asString).movePointRight(dec).longValueExact() }), "z" to deltas(rows.map { BigDecimal(it["z"].asString).movePointRight(dec).longValueExact() }),
                "np" to np, "pt" to AdrCodec.jArr(pts[0]), "px" to AdrCodec.jArr(pts[1]), "py" to AdrCodec.jArr(pts[2]), "pz" to AdrCodec.jArr(pts[3]),
                "c" to JsonObject().apply { for (f in fields) add(f, column(rest.map { it[f] ?: JsonNull.INSTANCE })) },
            ).toString()
        }
        private fun <T> write(list: List<T>, encode: (List<T>) -> String) { for (l in lines(list, encode)) { w.write(l); w.write(NL) } }
        private fun <T> lines(list: List<T>, encode: (List<T>) -> String): List<String> {
            val sizes = tables.mapValues { it.value.order.size }; val line = encode(list)
            if (line.length > COLS_MAX && list.size > 1) { for ((f, t) in tables) t.reset(sizes.getValue(f)); return lines(list.subList(0, list.size / 2), encode) + lines(list.subList(list.size / 2, list.size), encode) }
            return listOf(line)
        }
        private fun writeBlocks() {
            val sorted = blocks.sortedWith(BLOCK_ORDER); val tpl = blockTpl
            val res = tpl?.let { runCatching { it.encode(sorted) }.onFailure { e -> log.warn("[ec] adr: block templates failed, sent as they are", e) }.getOrNull() }
            if (tpl != null && res != null) {
                val out = (if (res.streams.isEmpty()) emptyList() else lines(res.streams, tpl::line)) + (if (res.rest.isEmpty()) emptyList() else lines(res.rest, ::blockLine))
                if (runCatching { tpl.check(out, res.all) }.getOrDefault(false)) { for (l in out) { w.write(l); w.write(NL) }; return }
                log.warn("[ec] adr: block templates didn't read back the same, sent as they are")
            }; write(sorted, ::blockLine)
        }
        private fun gear(list: List<JsonObject>): ArrayList<JsonObject> {
            val byKey = LinkedHashMap<String, MutableList<Int>>(); list.forEachIndexed { i, o -> byKey.getOrPut((o["name"] ?: o["id"]).toString()) { ArrayList() } += i }
            val drop = BooleanArray(list.size)
            for (idx in byKey.values) { var kept: JsonObject? = null; idx.forEachIndexed { n, i -> val o = list[i]; val next = idx.getOrNull(n + 1)?.let { list[it] }; val was = kept; if (was != null && next != null && tick(next) - tick(o) < COSMETIC_TICKS && onlyCosmetic(o, was)) drop[i] = true else kept = o } }
            val out = ArrayList<JsonObject>(); val last = HashMap<String, String>()
            list.forEachIndexed { i, o ->
                if (drop[i]) return@forEachIndexed; val name = (o["name"] as? JsonPrimitive)?.asString ?: run { out += o; return@forEachIndexed }
                val c = o.deepCopy(); (c["eq"] as? JsonArray)?.takeIf { it.size() > 0 }?.set(0, JsonPrimitive("")); val look = c["eq"].toString() + "|" + c["headTex"]; if (last.put(name, look) != look) out += c
            }; return out
        }
        private fun tick(o: JsonObject) = (o["t"] as? JsonPrimitive)?.asInt ?: 0
        private fun onlyCosmetic(a: JsonObject, b: JsonObject): Boolean { val x = a["eq"] as? JsonArray ?: return false; val y = b["eq"] as? JsonArray ?: return false; return x.size() == y.size() && (0 until x.size()).all { (x[it] as? JsonPrimitive)?.asString?.replace(AdrCodec.DYE_RE, "") == (y[it] as? JsonPrimitive)?.asString?.replace(AdrCodec.DYE_RE, "") } }
        private fun foldGear() {
            val spawns = groups["spawn"] ?: return; val eqs = groups["eq"] ?: return; class Life(val row: JsonObject, var first: Boolean = true)
            val life = HashMap<Int, Life>(); val folded = HashSet<JsonObject>(); var s = 0
            for (e in eqs) { val t = tick(e); while (s < spawns.size && tick(spawns[s]) <= t) { idOf(spawns[s])?.let { life[it] = Life(spawns[s]) }; s++ }; val l = idOf(e)?.let { life[it] } ?: continue; if (l.first && tick(l.row) + 1 == t && !l.row.has("eq") && !l.row.has("headTex") && e.has("eq")) { l.row.add("eq", e["eq"]); e["headTex"]?.let { l.row.add("headTex", it) }; folded += e }; l.first = false }
            if (folded.isNotEmpty()) groups["eq"] = ArrayList(eqs.filter { it !in folded })
        }
        private fun idOf(o: JsonObject) = (o["id"] as? JsonPrimitive)?.takeIf { it.isNumber }?.asInt
        private fun stuckArrows() {
            val spawns = groups["spawn"] ?: return; val stuck = spawns.filter { s -> s.keySet().all { it in STUCK_KEYS } && (s["type"] as? JsonPrimitive)?.asString == "minecraft:arrow" && s.has("x") && s.has("y") && s.has("z") }; if (stuck.isEmpty()) return
            val named = HashMap<Int, Int>(); for ((kind, list) in groups) for (o in list) idOf(o)?.let { named.merge(it, if (kind == "spawn") 1 else 2, Int::plus) }
            for (it in items.getValue("e")) for (r in it.rows) named.merge(r.asJsonArray[0].asInt, 2, Int::plus); for (l in others) AdrCodec.ID_RE.find(l)?.groupValues?.get(1)?.toIntOrNull()?.let { named.merge(it, 2, Int::plus) }
            val moving = stuck.filter { named[it["id"].asInt] == 1 }.toSet(); if (moving.isEmpty()) return; groups["spawn"] = ArrayList(spawns.filter { it !in moving })
            val rows = moving.map { s -> AdrCodec.jObj("t" to s["t"], "id" to s["id"], "spawn" to 1, "x" to s["x"], "y" to s["y"], "z" to s["z"], "yaw" to s["yaw"], "g" to s["life"]) }
            groups["pj"] = ArrayList(((groups["pj"] ?: emptyList()) + rows).sortedBy { it["t"].asInt })
        }
        private fun projectiles(list: List<JsonObject>): ArrayList<JsonObject> {
            val seen = HashSet<String>(); val out = ArrayList<JsonObject>()
            for (o in list) {
                val p = o["p"] as? JsonArray; val g = (o["g"] as? JsonPrimitive)?.asInt
                if (p != null && !o.has("type") && g != null && g <= DUD_TICKS && (0 until p.size() / 4).all { i -> Math.hypot(Math.hypot(p[4 * i + 1].asDouble, p[4 * i + 2].asDouble), p[4 * i + 3].asDouble) < DUD_TENTHS }) continue
                if (!seen.add(JsonObject().apply { for ((k, v) in o.entrySet()) if (k != "id") add(k, v) }.toString())) continue
                out += if (p != null && g != null && p.size() >= 4) o.deepCopy().apply { addProperty("g", g - p[p.size() - 4].asInt) } else o
            }; return out
        }
        private fun encode(kind: String, list: List<Item>): String {
            val tracks = LinkedHashMap<String, MutableList<Pair<Int, JsonArray>>>(); val keys = HashMap<String, JsonElement>()
            list.forEachIndexed { li, it -> for (r in it.rows) { val row = r.asJsonArray; val k = row[0].toString(); keys.getOrPut(k) { row[0] }; tracks.getOrPut(k) { ArrayList() } += li to row } }
            val byId = kind == "e" && keys.values.all { (it as? JsonPrimitive)?.isNumber == true && it.asString.toLongOrNull() != null }
            val order = if (byId) tracks.keys.sortedBy { keys.getValue(it).asLong } else tracks.keys.toList()
            val width = tracks.values.maxOfOrNull { rows -> rows.maxOf { it.second.size() } } ?: 1
            val ks = JsonArray(); val n = JsonArray(); val li = JsonArray(); val sz = JsonArray()
            val vals = List(maxOf(0, width - 1)) { ArrayList<JsonElement>() }; val starts = List(maxOf(0, width - 1)) { ArrayList<Boolean>() }; var prevKey = 0L
            for (key in order) {
                val rows = tracks.getValue(key); ks.add(if (byId) keys.getValue(key).asLong.let { id -> JsonPrimitive(id - prevKey).also { prevKey = id } } else keys.getValue(key)); n.add(rows.size)
                var prevLi = 0; val first = BooleanArray(vals.size) { true }
                rows.forEachIndexed { j, (at, row) -> li.add(if (j == 0) at else at - prevLi); prevLi = at; sz.add(row.size()); for (c in 1 until row.size()) { vals[c - 1] += row[c]; starts[c - 1] += first[c - 1]; first[c - 1] = false } }
            }
            return AdrCodec.jObj("k" to "cols", "of" to kind, "flat" to 1, "kd" to if (byId) 1 else null, "t" to deltas(list.map { it.t.toLong() }),
                "keys" to ks, "n" to n, "li" to li, "sz" to sz, "cols" to JsonArray().apply { vals.forEachIndexed { c, v -> add(column(v, starts[c])) } }).toString()
        }
        private fun group(kind: String, list: List<JsonObject>): String {
            val fields = LinkedHashSet<String>().apply { for (o in list) for (f in o.keySet()) if (f != "k") add(f) }
            val c = JsonObject().apply { for (f in fields) add(f, column(list.map { o -> val v = o[f] ?: JsonNull.INSTANCE; when { kind in TABLED -> tables[f]?.of(v, values?.fields?.get(f)) ?: v; kind == "ui" && f == "s" && (o["of"] as? JsonPrimitive)?.asString == "slots" -> slots(v); else -> v } })) }
            return AdrCodec.jObj("k" to "grp", "of" to kind, "n" to list.size, "c" to c).toString()
        }
        private fun slots(v: JsonElement): JsonElement {
            val s = v as? JsonArray ?: return v; if (s.any { e -> ((e as? JsonArray)?.takeIf { it.size() > 0 }?.get(0) as? JsonPrimitive)?.let { it.isNumber && it.asDouble == it.asInt.toDouble() } != true }) return v
            var prev = -1; return JsonArray().apply { for (e in s) { val a = e.asJsonArray; val slot = a[0].asInt; add(slot - prev - 1); prev = slot; add(tables.getValue("slot").of(JsonArray().apply { for (i in 1 until a.size()) add(a[i]) }, values?.fields?.get("slot"))) } }
        }
        private fun blockLine(list: List<IntArray>): String { var p = IntArray(4); return AdrCodec.jObj("k" to "blocks", "d" to JsonArray().apply { for (b in list.sortedWith(BLOCK_ORDER)) { add(JsonArray().apply { for (i in 0..3) add(b[i] - p[i]); add(b[4]) }); p = b } }).toString() }
        private fun camLine(list: List<Pair<Int, JsonArray>>): String {
            val t = JsonArray(); val n = JsonArray(); val pt = JsonArray(); val yaw = JsonArray(); val pitch = JsonArray(); var pT = 0; var pY = 0L; var pP = 0L
            for ((tick, d) in list) { t.add(tick - pT); pT = tick; n.add(d.size()); for (f in d) { val a = f.asJsonArray; pt.add(Math.round(a[0].asDouble * 10)); val y = Math.round(a[1].asDouble * 10); val p = Math.round(a[2].asDouble * 10); yaw.add(y - pY); pitch.add(p - pP); pY = y; pP = p } }
            return AdrCodec.jObj("k" to "cams", "s" to 10, "ps" to 10, "t" to t, "n" to n, "pt" to pt, "yaw" to yaw, "pitch" to pitch).toString()
        }
        private fun miceLine(list: List<Pair<Int, JsonArray>>): String {
            val pt = ArrayList<Long>(); val x = ArrayList<Long>(); val y = ArrayList<Long>(); for ((_, d) in list) for (f in d) { val a = f.asJsonArray; pt += scaleInt(a[0], 2)!!; x += scaleInt(a[1], 1)!!; y += scaleInt(a[2], 1)!! }
            return AdrCodec.jObj("k" to "mice", "t" to deltas(list.map { it.first.toLong() }), "n" to AdrCodec.jArr(list.map { it.second.size() }), "pt" to AdrCodec.jArr(pt), "x" to deltas(x), "y" to deltas(y)).toString()
        }
        private fun deltas(v: List<Long>) = JsonArray().apply { var prev = 0L; for (x in v) { add(x - prev); prev = x } }
        private fun column(values: List<JsonElement>, starts: List<Boolean>? = null): JsonElement {
            val nums = values.map { (it as? JsonPrimitive)?.takeIf { p -> p.isNumber }?.let { p -> runCatching { BigDecimal(p.asString) }.getOrNull() } }
            if ((starts != null || values.isNotEmpty()) && nums.all { it != null }) {
                val dec = nums.maxOfOrNull { it!!.stripTrailingZeros().scale().coerceAtLeast(0) } ?: 0
                if (dec <= 4) return JsonArray().apply { add(dec); var prev = 0L; nums.forEachIndexed { i, b -> val q = b!!.movePointRight(dec).longValueExact(); add(if (starts?.get(i) == true) q else q - prev); prev = q } }
            }
            val r = JsonArray(); var last: JsonElement? = null; var n = 0
            for (v in values) { if (n > 0 && v == last) { n++; continue }; if (n > 0) { r.add(last); r.add(n) }; last = v; n = 1 }; if (n > 0) { r.add(last); r.add(n) }; return AdrCodec.jObj("r" to r)
        }
        companion object {
            private val BLOCK_KEYS = setOf("k", "t", "x", "y", "z", "s"); private val CAM_KEYS = setOf("k", "t", "d"); private val BLOCK_ORDER = compareBy<IntArray>({ it[0] }, { it[2] }, { it[3] }, { it[1] })
            private val PJC_COLUMNS = setOf("k", "t", "id", "x", "y", "z", "p", "type"); private val PJC_KEYS = PJC_COLUMNS + setOf("g", "s", "pw", "spawn", "yaw", "life"); private val COORDS = listOf("x", "y", "z")
            private val BEFORE_MOVES = listOf("spawn", "tag", "stand", "frame", "eq", "name"); private val GROUPED = BEFORE_MOVES.toSet() + setOf("gone", "st", "mp", "sw", "pj")
            private val SINGLES = setOf("mouse", "pgone", "use", "hotbar", "tp", "slotclick", "rooms", "held", "ether", "room"); private val UI = setOf("gui", "slots", "carried", "click", "guiclose")
            private val TABLED = setOf("eq", "spawn", "name", "stand"); private val TABLED_FIELDS = listOf("eq", "headTex", "c", "pose", "type", "item", "itemId")
            private const val COSMETIC_TICKS = 10; private const val DUD_TENTHS = 5.0; private const val DUD_TICKS = 3; private val STUCK_KEYS = setOf("k", "t", "id", "type", "x", "y", "z", "yaw", "life")
            fun scaleInt(e: JsonElement, s: Int) = (e as? JsonPrimitive)?.takeIf { it.isNumber }?.let { runCatching { BigDecimal(it.asString).movePointRight(s).longValueExact() }.getOrNull() }
        }
    }

    private fun mouse(line: String, keep: BooleanArray?) = runCatching {
        val l = JsonParser.parseString(line).asJsonObject; val left = JsonArray().apply { l.getAsJsonArray("d").forEachIndexed { k, f -> if (keep?.getOrElse(k) { true } != false) add(JsonArray().apply { f.asJsonArray.forEachIndexed { i, v -> add(if (i == 0) MobPlan.hundredth(v.asDouble) else MobPlan.tenth(v.asDouble)) } }) } }
        if (left.size() == 0) null else l.apply { add("d", left) }.toString()
    }.getOrDefault(line)
    private fun thin(line: String, keep: BooleanArray?): String? {
        if (keep == null || keep.all { it }) return line; if (keep.none { it }) return null
        val l = JsonParser.parseString(line).asJsonObject; return l.apply { add("d", JsonArray().apply { l.getAsJsonArray("d").forEachIndexed { k, f -> if (keep.getOrElse(k) { true }) add(f) } }) }.toString()
    }

    private class Players(private val scan: Scan, private val sib: Sibling, private val aligned: Pair<Long, Int>, private val ours: Map<String, List<DoubleArray>>) {
        private val covered = sib.players.mapValues { (name, list) -> val (offset, margin) = aligned; list.mapNotNull { r -> val a = r.first + offset + margin; val b = r.last + offset - margin; if (a <= b && same(name, a, b, offset)) a..b else null } }
        private fun same(name: String, a: Long, b: Long, offset: Long): Boolean { val pts = sample(ours[name]?.filter { it[0] >= a && it[0] <= b } ?: return true); val track = sib.playerAt[name] ?: return false; return pts.count { q -> track.at(q[0].toLong() - offset, sib.lerp)?.let { dist(it, q) <= AGREE_DIST } == true } * 10 >= pts.size * 9 }
        private val dropping = HashMap<String, Long>(); private val last = HashMap<String, JsonElement?>()
        private fun coverEnd(name: String, t: Long) = if (name == scan.self) null else covered[name]?.firstOrNull { t in it }?.last
        private fun theirs(line: String) = AdrCodec.kindOf(line).let { it == "eq" || it == "skin" || it == "held" } && sib.self.isNotEmpty() && sib.self != scan.self && line.contains("\"name\":${JsonPrimitive(sib.self)},")
        fun keepsWorld(line: String) = !theirs(line)
        fun put(line: String, out: (String) -> Unit) {
            val head = AdrCodec.HEAD_RE.find(line) ?: return out(line); val kind = head.groupValues[1]; val t = head.groupValues[2].toLong()
            if (dropping.isNotEmpty()) { val ended = dropping.filter { (_, end) -> t > end }.keys; if (ended.isNotEmpty()) { val rows = JsonArray().apply { for (name in ended) { dropping.remove(name); last.remove(name)?.let(::add) } }; if (rows.size() > 0) out(AdrCodec.jObj("k" to "p", "t" to t, "d" to rows).toString()) } }
            if (theirs(line)) return
            when (kind) {
                "p" -> {
                    val l = JsonParser.parseString(line).asJsonObject; val left = JsonArray(); val started = ArrayList<String>()
                    for (r in l.getAsJsonArray("d")) { val name = r.asJsonArray[0].asString; val end = dropping[name] ?: coverEnd(name, t)?.also { dropping[name] = it; started += name }; if (end == null) left.add(r) else last[name] = r }
                    if (left.size() == l.getAsJsonArray("d").size()) out(line) else if (left.size() > 0) out(l.apply { add("d", left) }.toString())
                    for (name in started) out(AdrCodec.jObj("k" to "pgone", "t" to t, "name" to name).toString())
                }
                "pgone" -> { val name = JsonParser.parseString(line).asJsonObject["name"]?.asString; if (name != null && name in dropping) last[name] = null else out(line) }
                else -> out(line)
            }
        }
    }

    private fun readSibling(input: InputStream, cat: Catalogue.Blocks? = null, values: Catalogue.Values? = null, dict: Catalogue.Dict? = null): Sibling {
        val out = HashMap<Int, Int>(); var self = ""; var startMs = 0L; var minT = Long.MAX_VALUE; var maxT = -1L; var rows = 0
        val seen = HashMap<String, MutableList<Long>>(); val blocks = BlockReader(cat); val mobs = HashMap<Int, Track>(); val playerAt = HashMap<String, Track>()
        val spawns = HashMap<Int, MutableList<DoubleArray>>(); val types = HashMap<Long, String>(); val gones = HashMap<Int, MutableList<Long>>()
        var lerp = 0; var erel = false; var tab2 = false; var valuesOk = false; val typeTable = ArrayList<String?>(); val relative = ArrayList<DoubleArray>()
        fun mob(id: Int, t: Long, x: Double?, y: Double?, z: Double?) { if (x != null && y != null && z != null) { if (++rows > SIB_MAX_ROWS) throw Malformed("too many rows"); if (erel) relative += doubleArrayOf(id.toDouble(), t.toDouble(), x, y, z) else mobs.getOrPut(id) { Track() }.add(t, x, y, z) } }
        fun player(name: String, t: Long, x: Double?, y: Double?, z: Double?) { if (x != null && y != null && z != null) playerAt.getOrPut(name) { Track() }.add(t, x, y, z) }
        fun tick(t: Long): Long { if (t !in 0..SIB_MAX_TICK) throw Malformed("tick $t"); if (t < minT) minT = t; if (t > maxT) maxT = t; return t }
        fun row(name: String, t: Long) { if (++rows > SIB_MAX_ROWS) throw Malformed("too many player rows"); seen.getOrPut(name) { ArrayList() } += t }
        fun count(id: Int, n: Int) { out.merge(id, n) { a, b -> minOf(a.toLong() + b, Int.MAX_VALUE.toLong()).toInt() }; if (out.size > SIB_MAX_IDS) throw Malformed("too many mobs") }
        fun addSpawn(i: Int, t: Double, life: Double, x: Double, y: Double, z: Double, back: Double, ty: String?) { spawns.getOrPut(i) { ArrayList() } += doubleArrayOf(t, life, x, y, z, back); if (ty != null) types[(i.toLong() shl 32) or t.toLong()] = ty; if (spawns.size > SIB_MAX_IDS) throw Malformed("too many mobs") }
        lines(input, dict).use { r ->
            for (line in capped(r)) {
                val kind = AdrCodec.kindOf(line) ?: continue; AdrCodec.HEAD_RE.find(line)?.let { if (kind !in WORLD) tick(it.groupValues[2].toLongOrNull() ?: throw Malformed("tick")) }; blocks.read(kind, line)
                when (kind) {
                    "meta" -> obj(line).let { m -> self = runCatching { str(m["self"]) }.getOrDefault("").takeIf { it.length <= 16 } ?: ""; startMs = runCatching { long(m["startMs"]) }.getOrDefault(0L); lerp = runCatching { int(m["lerp"]) }.getOrDefault(0).coerceIn(0, 200); erel = runCatching { int(m["erel"]) }.getOrDefault(0) == 1; tab2 = runCatching { int(m["tab2"]) }.getOrDefault(0) == 1; valuesOk = values != null && runCatching { int((m["cat"] as? JsonObject)?.get("values")) == values.version }.getOrDefault(false) }
                    "p" -> { val l = obj(line); val t = tick(long(l["t"])); for (x in arr(l["d"])) { val a = arr(x); val name = str(at(a, 0)); row(name, t); if (a.size() >= 4) player(name, t, num(a[1]), num(a[2]), num(a[3])) } }
                    "e" -> { val l = obj(line); val t = tick(long(l["t"])); for (x in arr(l["d"])) { val a = arr(x); val id = int(at(a, 0)); count(id, 1); if (a.size() >= 4) mob(id, t, num(a[1]), num(a[2]), num(a[3])) } }
                    "pgone" -> { val l = obj(line); row(str(l["name"]), -(tick(long(l["t"])) + 1)) }
                    "cols" -> {
                        val l = obj(line); var acc = 0L; val ticks = arr(l["t"]).map { acc += long(it); tick(acc) }; val byId = l.has("kd"); var id = 0L; val of = l["of"]?.let(::str)
                        fun ingest(key: JsonElement, lis: List<Int>, xs: List<Double?>, ys: List<Double?>, zs: List<Double?>) {
                            if (of == "e") { id = if (byId) id + long(key) else long(key); val mid = id.toInt().takeIf { it.toLong() == id } ?: throw Malformed("id"); count(mid, lis.size); lis.forEachIndexed { k, li -> mob(mid, ticks[li], xs.getOrNull(k), ys.getOrNull(k), zs.getOrNull(k)) } }
                            else if (of == "p") { val name = str(key); lis.forEachIndexed { k, li -> row(name, ticks[li]); player(name, ticks[li], xs.getOrNull(k), ys.getOrNull(k), zs.getOrNull(k)) } }
                        }
                        if (l.has("flat")) { for (f in flatRows(l, ticks.size)) ingest(f.key, f.lines, f.x, f.y, f.z); continue }
                        for (tr in arr(l["tr"])) { val a = arr(tr); var li = 0L; val lis = arr(at(a, 1)).mapIndexed { k, d -> val step = long(d); if (step < 0 || (k > 0 && step == 0L)) throw Malformed("line order"); li += step; if (li >= ticks.size) throw Malformed("line $li of ${ticks.size}"); li.toInt() }; val cols = arr(at(a, 3)); ingest(at(a, 0), lis, if (0 < cols.size()) nums(cols[0], lis.size) else emptyList(), if (1 < cols.size()) nums(cols[1], lis.size) else emptyList(), if (2 < cols.size()) nums(cols[2], lis.size) else emptyList()) }
                    }
                    "grp" -> {
                        val l = obj(line); val of = str(l["of"]); val n = int(l["n"]).also { if (it !in 0..SIB_MAX_ROWS) throw Malformed("rows") }
                        val c = l["c"] as? JsonObject ?: throw Malformed("columns"); c["t"]?.let { for (t in longs(it, n)) tick(t) }
                        if (of in ENTITY_KINDS || of == "eq") c["id"]?.let { for (id in longs(it, n)) count(id.toInt().takeIf { x -> x.toLong() == id } ?: throw Malformed("id"), 1) }
                        if (of == "pgone") { val ts = longs(c["t"] ?: throw Malformed("t"), n); val names = strs(c["name"] ?: throw Malformed("name"), n); for (k in ts.indices) names.getOrNull(k)?.let { row(it, -(tick(ts[k]) + 1)) } }
                        if ((of == "pj" && c["spawn"] != null) || of == "spawn" || of == "gone") {
                            val ts = nums(c["t"] ?: throw Malformed("t"), n); val ids = nums(c["id"] ?: throw Malformed("id"), n)
                            if (of == "gone") ts.indices.forEach { k -> val t = ts[k]?.toLong() ?: return@forEach; val i = ids.getOrNull(k)?.toInt() ?: return@forEach; gones.getOrPut(i) { ArrayList() } += t }
                            else {
                                val xs = c["x"]?.let { nums(it, n) }; val ys = c["y"]?.let { nums(it, n) }; val zs = c["z"]?.let { nums(it, n) }
                                if (of == "pj") { val sp = nums(c["spawn"]!!, n).map { it == 1.0 }; val g = c["g"]?.let { nums(it, n) }; for (k in ts.indices) if (sp.getOrNull(k) == true) { val t = ts[k] ?: continue; val i = ids.getOrNull(k)?.toInt() ?: continue; count(i, 1); addSpawn(i, t, g?.getOrNull(k) ?: -1.0, xs?.getOrNull(k) ?: Double.NaN, ys?.getOrNull(k) ?: Double.NaN, zs?.getOrNull(k) ?: Double.NaN, 0.0, "minecraft:arrow") } }
                                else { val life = c["life"]?.let { nums(it, n) }; val back = c["b"]?.let { nums(it, n) }; val v = c["v"]?.let { present(it, n) }; val ty = c["type"]?.let { if (tab2) tabled(it, n, typeTable, if (valuesOk) values?.lists?.get("type") else null) else strs(it, n) }; for (k in ts.indices) { val t = ts[k] ?: continue; val i = ids.getOrNull(k)?.toInt() ?: continue; if (v?.getOrNull(k) != true) addSpawn(i, t, life?.getOrNull(k) ?: -1.0, xs?.getOrNull(k) ?: Double.NaN, ys?.getOrNull(k) ?: Double.NaN, zs?.getOrNull(k) ?: Double.NaN, back?.getOrNull(k) ?: 0.0, ty?.getOrNull(k)) } }
                            }
                        }
                    }
                    "proj" -> { val l = obj(line); count(int(l["id"]), 1 + (l["arcs"]?.let { arr(it).size() } ?: 0) + (if (l.has("s")) 1 else 0) + (if (l.has("g")) 1 else 0)) }
                    else -> if (kind in ENTITY_KINDS || (kind == "eq" && line.contains("\"id\":"))) AdrCodec.ID_RE.find(line)?.groupValues?.get(1)?.let { count(it.toIntOrNull() ?: throw Malformed("id"), 1) }
                }
            }
        }
        if (maxT < 0) maxT = 0; val span = if (minT > maxT) 0L else maxT - minT + 1; val counts = out.mapValues { (_, n) -> minOf(n.toLong(), span).toInt() }
        val players = seen.mapValues { (_, events) -> val ranges = ArrayList<LongRange>(); var from: Long? = null; for (e in events.sortedBy { if (it < 0) -it - 1 else it }) if (e >= 0) { if (from == null) from = e } else { val t = -e - 1; from?.let { ranges += it until t }; from = null }; from?.let { ranges += it..maxT }; ranges }
        val lives = HashMap<Int, List<SibLife>>()
        for ((id, list) in spawns) { val gs = gones[id]?.sorted() ?: emptyList(); var type: String? = null; lives[id] = list.sortedBy { it[0] }.let { ss -> ss.mapIndexed { k, s -> val t = s[0].toLong(); type = types[(id.toLong() shl 32) or t] ?: if (s[5] > 0) type else null; val next = ss.getOrNull(k + 1)?.get(0)?.toLong() ?: Long.MAX_VALUE; SibLife(t, if (s[1] > 0) t + s[1].toLong() - 1 else gs.firstOrNull { it >= t && it <= next } ?: minOf(next, maxT), s[2], s[3], s[4], type) } } }
        if (relative.isNotEmpty()) { val sorted = spawns.mapValues { (_, l) -> l.sortedBy { it[0] } }; for (r in relative) { val s = sorted[r[0].toInt()]?.lastOrNull { it[0] <= r[1] } ?: continue; if (!s[2].isNaN() && !s[3].isNaN() && !s[4].isNaN()) mobs.getOrPut(r[0].toInt()) { Track() }.add(r[1].toLong(), r[2] + MobPlan.fifthOf(s[2]), r[3] + MobPlan.fifthOf(s[3]), r[4] + MobPlan.fifthOf(s[4])) } }
        mobs.values.forEach { it.sort() }; playerAt.values.forEach { it.sort() }; return Sibling(self, startMs, counts, players, blocks.changes(), mobs, lives, playerAt, lerp)
    }
    private fun <T> rleDecode(r: JsonArray, n: Int, stopOnNull: Boolean = false, map: (JsonElement) -> T): List<T> {
        val out = ArrayList<T>(); var i = 0
        while (i + 1 < r.size() && out.size < n) { val k = long(r[i + 1]); if (k < 0) throw Malformed("run"); if (stopOnNull && r[i] is JsonNull) break; val v = map(r[i]); repeat(minOf(k, (n - out.size).toLong()).toInt()) { out += v }; i += 2 }
        return out
    }
    private fun tabled(col: JsonElement, n: Int, table: MutableList<String?>, cat: List<JsonElement>?): List<String?> {
        fun numbered(q: Long) = if (q >= 0) table.getOrNull(q.toInt()) else cat?.getOrNull((-1 - q).toInt())?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.asString }
        if (col is JsonArray) return nums(col, n).map { q -> q?.takeIf { it == Math.floor(it) }?.let { numbered(it.toLong()) } }
        return rleDecode(arr((col as? JsonObject ?: throw Malformed("column"))["r"]), n) { v -> when { v is JsonPrimitive && v.isNumber -> numbered(long(v)); v is JsonPrimitive && v.isString -> v.asString.take(64).also { if (it.isNotEmpty() && table.size < SIB_MAX_IDS) table += it }; else -> null } }
    }
    private fun nums(col: JsonElement, n: Int): List<Double?> {
        if (col is JsonArray) { if (col.size() == 0) return emptyList(); val dec = long(col[0]).also { if (it !in 0..8) throw Malformed("decimals") }; val scale = Math.pow(10.0, dec.toDouble()); var q = 0L; return (1 until minOf(col.size(), n + 1)).map { q += long(col[it]); q / scale } }
        return rleDecode(arr((col as? JsonObject ?: throw Malformed("column"))["r"]), n, map = ::num)
    }
    private fun present(col: JsonElement, n: Int) = ((col as? JsonObject)?.get("r") as? JsonArray)?.let { rleDecode(it, n) { v -> v !is JsonNull } } ?: List(n) { false }
    private fun strs(col: JsonElement, n: Int) = ((col as? JsonObject)?.get("r") as? JsonArray)?.let { rleDecode(it, n) { v -> (v as? JsonPrimitive)?.takeIf { it.isString }?.asString?.take(64) } } ?: List(n) { null }
    private fun longs(col: JsonElement, n: Int): List<Long> {
        if (col is JsonArray) { if (col.size() == 0 || long(col[0]) != 0L) throw Malformed("not whole numbers"); var q = 0L; return (1 until minOf(col.size(), n + 1)).map { q += long(col[it]); q } }
        return rleDecode(arr((col as? JsonObject ?: throw Malformed("column"))["r"]), n, stopOnNull = true, map = ::long)
    }
    private class FlatRows(val key: JsonElement, val lines: List<Int>, val x: List<Double?>, val y: List<Double?>, val z: List<Double?>)
    private fun flatRows(l: JsonObject, lineCount: Int): List<FlatRows> {
        val keys = arr(l["keys"]); val ns = arr(l["n"]); val li = arr(l["li"]); val sz = arr(l["sz"]); val cols = arr(l["cols"])
        if (keys.size() != ns.size()) throw Malformed("keys"); if (li.size() != sz.size() || li.size() > SIB_MAX_ROWS) throw Malformed("rows")
        val xyz = (0..2).map { c -> (cols.getOrNull(c) as? JsonArray)?.takeIf { it.size() > 0 } }
        val scale = xyz.map { col -> col?.let { Math.pow(10.0, long(it[0]).also { d -> if (d !in 0..8) throw Malformed("decimals") }.toDouble()) } }
        val ptr = IntArray(3) { 1 }; val out = ArrayList<FlatRows>(); var row = 0
        for (k in 0 until keys.size()) {
            val n = long(ns[k]).also { if (it < 0 || row + it > li.size()) throw Malformed("rows") }.toInt()
            val lines = ArrayList<Int>(n); val vals = List(3) { ArrayList<Double?>(n) }; val q = LongArray(3); val started = BooleanArray(3); var at = 0L
            for (j in 0 until n) {
                val step = long(li[row]); if (step < 0 || (j > 0 && step == 0L)) throw Malformed("line order"); at = if (j == 0) step else at + step
                if (at >= lineCount) throw Malformed("line $at of $lineCount"); lines += at.toInt(); val size = long(sz[row]).also { if (it < 1 || it > 64) throw Malformed("row size") }
                for (c in 0..2) { val col = xyz[c]; if (size <= c + 1 || col == null || ptr[c] >= col.size()) { vals[c] += null; continue }; val d = long(col[ptr[c]++]); q[c] = if (started[c]) q[c] + d else d; started[c] = true; vals[c] += q[c] / scale[c]!! }; row++
            }; out += FlatRows(keys[k], lines, vals[0], vals[1], vals[2])
        }; return out
    }
    private fun JsonArray.getOrNull(i: Int) = if (i in 0 until size()) get(i) else null
    private fun capped(r: BufferedReader): Sequence<String> = sequence {
        val buf = CharArray(1 shl 16); val sb = StringBuilder(); var chars = 0L; var lines = 0
        fun line(): String { if (++lines > SIB_MAX_LINES) throw Malformed("too many lines"); if (sb.endsWith('\r')) sb.setLength(sb.length - 1); return sb.toString().also { sb.setLength(0) } }
        while (true) { val n = r.read(buf); if (n < 0) break; chars += n; if (chars > SIB_MAX_CHARS) throw Malformed("too big"); var from = 0; for (i in 0 until n) if (buf[i] == '\n') { sb.appendRange(buf, from, i); from = i + 1; yield(line()) }; sb.appendRange(buf, from, n); if (sb.length > SIB_MAX_LINE) throw Malformed("line too long") }
        if (sb.isNotEmpty()) yield(line())
    }
    private fun lines(raw: InputStream, dict: Catalogue.Dict? = null): BufferedReader {
        var input = BufferedInputStream(raw, 1 shl 16); input.mark(6); var head = input.readNBytes(6); input.reset(); var skip = 0L
        if (head.size >= 5 && String(head, 0, 4, Charsets.ISO_8859_1) == "ADRd") {
            if (dict == null || head[4].toInt() != dict.version) throw Malformed("packed after dictionary ${head[4]}, which isn't here")
            input.skipNBytes(5); val sh = input.readNBytes(13); if (sh.size < 13) throw Malformed("cut short"); val bh = input.readNBytes(((sh[12].toInt() and 0xff) + 1) * 4 - 1)
            input = BufferedInputStream(SequenceInputStream(Collections.enumeration(listOf(ByteArrayInputStream(sh + bh), ByteArrayInputStream(dict.packed), input))), 1 shl 16)
            head = sh.copyOf(6); skip = dict.text.size.toLong()
        }
        val xz = head.size >= 3 && head[0] == 0xFD.toByte() && head[1] == '7'.code.toByte() && head[2] == 'z'.code.toByte()
        val unpacked = if (xz) XZInputStream(input, XZ_MEMORY_KIB) else GZIPInputStream(input); if (skip > 0) unpacked.skipNBytes(skip)
        return BufferedReader(InputStreamReader(unpacked, Charsets.UTF_8), 1 shl 16)
    }
}
