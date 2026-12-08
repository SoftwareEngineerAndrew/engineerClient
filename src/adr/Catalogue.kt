package com.engineerclient.adr

import com.google.gson.*
import com.google.gson.stream.*
import it.unimi.dsi.fastutil.longs.*
import org.slf4j.LoggerFactory
import org.tukaani.xz.*
import java.io.*
import java.lang.ref.SoftReference
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.file.*

class Catalogue(val blocks: Blocks?, val values: Values? = null, val skulls: Skulls? = null, val dict: Dict? = null) {
    class Blocks(val version: Int, val pieces: List<String>, val next: List<IntArray>, val ends: List<Templates.End>) {
        val id = HashMap<String, Int>(pieces.size * 2).apply { pieces.forEachIndexed { i, k -> putIfAbsent(k, i) } }
    }
    class Values(val version: Int, val fields: Map<String, Map<String, Int>>, val lists: Map<String, List<JsonElement>> = emptyMap())
    class Skulls(val version: Int, val id: Map<String, Int>)
    class Dict(val version: Int, val text: ByteArray, val packed: ByteArray) { @Volatile var usable: Boolean? = null }

    companion object {
        const val DICT = 1; const val BLOCKS = 1; const val VALUES = 3; const val SKULLS = 1; const val DICT_WINDOW = 8 shl 20
        private const val MAX_BYTES = 16 shl 20; private const val MAX_TEXT = 256L shl 20; private const val DICT_TEXT = 6 shl 20
        private val log = LoggerFactory.getLogger("engineerclient"); private var cached: SoftReference<Catalogue>? = null

        @Synchronized fun load(dir: Path, fetch: (String) -> ByteArray?): Catalogue {
            cached?.get()?.let { if (it.blocks != null && it.values != null && it.skulls != null && it.dict != null) return it }
            val cur = setOf("blocks-$BLOCKS.json.xz", "values-$VALUES.json.xz", "skulls-$SKULLS.json.xz", "dict-$DICT.bin")
            val c = Catalogue(
                section(dir, "blocks-$BLOCKS.json.xz", fetch) { readBlocks(it, BLOCKS) },
                section(dir, "values-$VALUES.json.xz", fetch) { readValues(it, VALUES) },
                section(dir, "skulls-$SKULLS.json.xz", fetch) { readSkulls(it, SKULLS) },
                section(dir, "dict-$DICT.bin", fetch, true) { readDict(it, DICT) },
            )
            runCatching { Files.list(dir).use { l -> l.filter { it.fileName.toString().let { n -> (n.endsWith(".json.xz") || n.endsWith(".bin")) && n !in cur } }.toList() }.forEach(Files::deleteIfExists) }
            return c.also { cached = SoftReference(it) }
        }
        private fun <T> section(dir: Path, name: String, fetch: (String) -> ByteArray?, raw: Boolean = false, read: (InputStream) -> T): T? {
            val file = dir.resolve(name)
            return try {
                if (!Files.isRegularFile(file)) { val bytes = fetch(name)?.takeIf { it.size in 1..MAX_BYTES } ?: return null; AdrCodec.atomicWrite(file) { Files.write(it, bytes) } }
                Files.newInputStream(file).use { read(if (raw) it.buffered() else XZInputStream(it.buffered(), 32768)) }
            } catch (e: Exception) { log.warn("[ec] adr: catalogue $name couldn't be had, uploading without it: $e"); runCatching { Files.deleteIfExists(file) }; null }
        }
        fun readBlocks(input: InputStream, version: Int): Blocks {
            val pieces = ArrayList<String>(); val next = ArrayList<IntArray>(); val ends = ArrayList<Templates.End>()
            JsonReader(InputStreamReader(Capped(input, MAX_TEXT), Charsets.UTF_8)).use { r ->
                r.beginObject()
                while (r.hasNext()) when (r.nextName()) {
                    "pieces" -> { r.beginArray(); while (r.hasNext()) pieces += r.nextString(); r.endArray() }
                    "next" -> { r.beginArray(); while (r.hasNext()) next += readInts(r); r.endArray() }
                    "ends" -> { r.beginArray(); while (r.hasNext()) ends += readEnd(r); r.endArray() }
                    else -> r.skipValue()
                }; r.endObject()
            }
            check(pieces.isNotEmpty()) { "no pieces" }; for (l in next) for (n in l) check(n in pieces.indices) { "next $n of ${pieces.size}" }
            while (next.size < pieces.size) next += IntArray(0); return Blocks(version, pieces, next, ends)
        }
        fun readValues(input: InputStream, version: Int): Values {
            val o = JsonParser.parseReader(InputStreamReader(Capped(input, MAX_TEXT), Charsets.UTF_8)).asJsonObject
            val fields = HashMap<String, Map<String, Int>>(); val lists = HashMap<String, List<JsonElement>>()
            for ((f, list) in o.getAsJsonObject("fields").entrySet()) {
                val arr = list.asJsonArray; val m = HashMap<String, Int>(arr.size() * 2)
                arr.forEachIndexed { i, v -> if (!v.isJsonNull) m.putIfAbsent(canon(v), i) }; fields[f] = m; lists[f] = arr.toList()
            }
            check(fields.isNotEmpty()) { "no fields" }; return Values(version, fields, lists)
        }
        fun readDict(input: InputStream, version: Int): Dict {
            val all = Capped(input, MAX_BYTES.toLong()).readAllBytes()
            check(all.size >= 9 && String(all, 0, 4, Charsets.US_ASCII) == "ADRD") { "not a dictionary" }
            val len = ByteBuffer.wrap(all, 4, 4).int; check(len in 1..DICT_TEXT) { "dictionary of $len" }
            val packed = all.copyOfRange(8, all.size)
            val text = LZMA2InputStream(ByteArrayInputStream(packed + 0.toByte()), DICT_WINDOW).use { Capped(it, len.toLong() + 1).readAllBytes() }
            check(text.size == len) { "dictionary text ${text.size} of $len" }; return Dict(version, text, packed)
        }
        fun readSkulls(input: InputStream, version: Int): Skulls {
            val o = JsonParser.parseReader(InputStreamReader(Capped(input, MAX_TEXT), Charsets.UTF_8)).asJsonObject
            val tex = o.getAsJsonArray("tex").map { it.asString }; val id = HashMap<String, Int>()
            o.getAsJsonArray("spots").forEachIndexed { i, e -> val a = e.asJsonArray; id.putIfAbsent(skullKey(a[0].asString, a[1].asInt, a[2].asInt, a[3].asInt, tex[a[4].asInt]), i) }
            check(id.isNotEmpty()) { "no spots" }; return Skulls(version, id)
        }
        fun skullKey(space: String, a: Int, y: Int, b: Int, tex: String) = "$space|$a,$y,$b|$tex"
        fun canon(e: JsonElement): String = when {
            e is JsonArray -> e.joinToString(",", "[", "]") { canon(it) }
            e is JsonPrimitive && e.isNumber -> runCatching { BigDecimal(e.asString).stripTrailingZeros().toPlainString() }.getOrDefault(e.asString).let { if (it == "-0") "0" else it }
            e is JsonObject -> e.entrySet().joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + canon(it.value) }
            else -> e.toString()
        }
        private fun readInts(r: JsonReader): IntArray { r.beginArray(); val l = ArrayList<Int>(); while (r.hasNext()) l += r.nextInt(); r.endArray(); return l.toIntArray() }
        private fun readEnd(r: JsonReader): Templates.End {
            val boxes = ArrayList<IntArray>(); val cells = ArrayList<IntArray>(); var min = Int.MAX_VALUE; var near = 0; var all = false; r.beginObject()
            while (r.hasNext()) when (r.nextName()) {
                "boxes" -> { r.beginArray(); while (r.hasNext()) boxes += readInts(r).also { require(it.size == 6) }; r.endArray() }
                "cells" -> { r.beginArray(); while (r.hasNext()) cells += readInts(r).also { require(it.size == 3) }; r.endArray() }
                "min" -> min = r.nextInt(); "near" -> near = r.nextInt()
                "rule" -> all = if (r.peek() == JsonToken.STRING) r.nextString() == "all" else { r.skipValue(); false }
                else -> r.skipValue()
            }; r.endObject(); return Templates.End(boxes, min, near, all, cells)
        }
    }
    private class Capped(private val input: InputStream, private var max: Long) : InputStream() {
        override fun read() = if (max-- <= 0) throw IOException("too big") else input.read()
        override fun read(b: ByteArray, off: Int, len: Int) = if (max <= 0) throw IOException("too big") else input.read(b, off, minOf(len.toLong(), max).toInt()).also { if (it > 0) max -= it }
        override fun close() = input.close()
    }
}

// Run-invariant content sent as catalogue indices; MUST mirror site public/adr/tpl.js line for line.
object Templates {
    private val ROT = listOf("SOUTH", "WEST", "NORTH", "EAST"); private val DIR = listOf("north", "east", "south", "west")
    private fun inGrid(x: Int, z: Int) = x >= -200 && x < -8 && z >= -200 && z < -8
    private fun gap(x: Int, z: Int) = (x + 200) % 32 == 31 || (z + 200) % 32 == 31
    private fun ufFind(par: IntArray, i0: Int): Int { var i = i0; while (par[i] != i) { par[i] = par[par[i]]; i = par[i] }; return i }
    private fun ufUnion(par: IntArray, a: Int, b: Int) { val ra = ufFind(par, a); val rb = ufFind(par, b); if (ra != rb) par[maxOf(ra, rb)] = minOf(ra, rb) }
    fun turn(s: String, q0: Int): String {
        val q = ((q0 % 4) + 4) % 4; if (q == 0 || !s.contains('[')) return s
        val at = s.indexOf('['); val props = HashMap<String, String>()
        fun step(d: String) = DIR[(DIR.indexOf(d) - q + 8) % 4]
        for (p in s.substring(at + 1, s.length - 1).split(',')) {
            val kv = p.split('='); val k = kv[0]; val v = kv.getOrElse(1) { "undefined" }
            when { k == "facing" && v in DIR -> props[k] = step(v); k in DIR -> props[step(k)] = v; k == "axis" && q % 2 == 1 && v != "y" -> props[k] = if (v == "x") "z" else "x"; k == "rotation" -> props[k] = v.toIntOrNull()?.let { ((it - 4 * q + 64) % 16).toString() } ?: "NaN"; else -> props[k] = v }
        }
        return s.substring(0, at) + "[" + props.keys.sorted().joinToString(",") { "$it=${props[it]}" } + "]"
    }
    class Framed(val space: String, val a: Int, val y: Int, val b: Int, val state: String)
    class Frame(rooms: JsonArray?) {
        private class Room(val space: String, val q: Int, val x0: Int, val z0: Int, val w: Int, val d: Int)
        private val byTile = Long2ObjectOpenHashMap<Room>(); private val bySpace = HashMap<String, Room>(); private val count = HashMap<String, Int>()
        init {
            for (e in rooms ?: JsonArray()) runCatching {
                val r = e.asJsonArray; val name = r[0].asString; val q = ROT.indexOf(r[3].asString); val tiles = r[5].asJsonArray.map { it.asJsonArray[0].asInt to it.asJsonArray[1].asInt }
                val key = r.takeIf { it.size() > 8 }?.get(8)?.takeIf { it.isJsonPrimitive }?.asString; if (name.isEmpty() || q < 0 || tiles.isEmpty()) return@runCatching
                val space = if (!key.isNullOrEmpty()) key.split('|').filterIndexed { i, _ -> i != 1 }.joinToString("|") else name
                val xs = tiles.map { it.first }; val zs = tiles.map { it.second }
                val f = Room(space, q, -200 + 32 * xs.min(), -200 + 32 * zs.min(), 32 * (xs.max() - xs.min()) + 31, 32 * (zs.max() - zs.min()) + 31)
                for ((tx, tz) in tiles) byTile.put(tile(tx, tz), f); count.merge(space, 1, Int::plus); bySpace[space] = f
            }
        }
        private fun tile(tx: Int, tz: Int) = (tx.toLong() shl 32) or (tz.toLong() and 0xffffffffL)
        fun fwd(x: Int, y: Int, z: Int, s: String): Framed? {
            if (!inGrid(x, z)) return Framed("boss", x, y, z, s); if (gap(x, z)) return null
            val f = byTile.get(tile(Math.floorDiv(x + 200, 32), Math.floorDiv(z + 200, 32))) ?: return null; if (count[f.space] != 1) return null
            var a = x - f.x0; var b = z - f.z0; var w = f.w; var d = f.d
            repeat(f.q) { val na = b; b = w - 1 - a; a = na; val nw = d; d = w; w = nw }; return Framed(f.space, a, y, b, turn(s, f.q))
        }
        fun inv(space: String, a0: Int, y: Int, b0: Int, s: String): Pair<IntArray, String>? {
            if (space == "boss") return intArrayOf(a0, y, b0) to s
            val f = bySpace[space] ?: return null; if (count[space] != 1) return null
            var w = if (f.q % 2 == 1) f.d else f.w; var d = if (f.q % 2 == 1) f.w else f.d; var a = a0; var b = b0
            repeat(f.q) { val na = d - 1 - b; b = a; a = na; val nw = d; d = w; w = nw }; return intArrayOf(a + f.x0, y, b + f.z0) to turn(s, -f.q)
        }
    }
    private fun short(s: String) = if (s.startsWith("minecraft:")) s.substring(10) else s
    private fun long(s: String) = if (s.contains(':')) s else "minecraft:$s"
    class Change(val t: Int, val x: Int, val y: Int, val z: Int, val state: String)
    class Piece(val t: Int, val key: String, val idx: IntArray) { var id = -1 }
    fun pieces(changes: List<Change>, frame: Frame): List<Piece> {
        val fr = changes.map { frame.fwd(it.x, it.y, it.z, it.state) }; val out = ArrayList<Piece>(); val at = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }; var i = 0
        while (i < changes.size) {
            var j = i; while (j < changes.size && changes[j].t == changes[i].t) j++
            val ids = (i until j).filter { fr[it] != null }; at.clear()
            ids.forEachIndexed { q, k -> at.putIfAbsent(AdrCodec.packPos(changes[k].x, changes[k].y, changes[k].z), q) }
            val par = IntArray(ids.size) { it }
            ids.forEachIndexed { q, k -> val c = changes[k]; val sp = fr[k]!!.space; for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) { val a = at.get(AdrCodec.packPos(c.x + dx, c.y + dy, c.z + dz)); if (a >= 0 && fr[ids[a]]!!.space == sp) ufUnion(par, a, q) } }
            val groups = LinkedHashMap<Int, MutableList<Int>>(); ids.forEachIndexed { q, k -> groups.getOrPut(ufFind(par, q)) { ArrayList() } += k }
            for (l in groups.values) {
                l.sortWith(compareBy<Int>({ fr[it]!!.a }, { fr[it]!!.y }, { fr[it]!!.b }, { it }))
                var a = 0; var y = 0; var b = 0; var st: String? = null; val key = StringBuilder(fr[l[0]]!!.space).append('\n')
                l.forEachIndexed { n, k -> val f = fr[k]!!; if (n > 0) key.append(' '); key.append(f.a - a).append(',').append(f.y - y).append(',').append(f.b - b); if (f.state != st) key.append('=').append(short(f.state)); a = f.a; y = f.y; b = f.b; st = f.state }
                out += Piece(changes[i].t, key.toString(), l.toIntArray())
            }; i = j
        }; return out
    }
    fun keyCells(key: String): Pair<String, List<Pair<IntArray, String>>>? {
        val nl = key.indexOf('\n'); if (nl < 0) return null; var a = 0; var y = 0; var b = 0; var st: String? = null; val cells = ArrayList<Pair<IntArray, String>>()
        for (c in key.substring(nl + 1).split(' ')) {
            val eq = c.indexOf('='); val d = (if (eq < 0) c else c.substring(0, eq)).split(',').map { it.toIntOrNull() ?: return null }
            if (d.size != 3) return null; a += d[0]; y += d[1]; b += d[2]; if (eq >= 0) st = long(c.substring(eq + 1)); cells += intArrayOf(a, y, b) to (st ?: return null)
        }; return key.substring(0, nl) to cells
    }
    fun pieceCells(key: String, frame: Frame, t: Int): List<Change>? {
        val (space, cells) = keyCells(key) ?: return null
        return cells.map { (p, s) -> val (w, st) = frame.inv(space, p[0], p[1], p[2], s) ?: return null; Change(t, w[0], w[1], w[2], st) }
    }
    fun streams(pieces: List<Piece>): List<List<Int>> {
        val par = IntArray(pieces.size) { it }; val owner = HashMap<String, Int>()
        pieces.forEachIndexed { i, p -> val (sp, cells) = keyCells(p.key)!!; for ((c, _) in cells) { val cell = "$sp|${c[0]},${c[1]},${c[2]}"; val o = owner[cell]; if (o == null) owner[cell] = i else ufUnion(par, i, o) } }
        val g = LinkedHashMap<Int, MutableList<Int>>(); pieces.indices.forEach { g.getOrPut(ufFind(par, it)) { ArrayList() } += it }; return g.values.toList()
    }
    class End(val boxes: List<IntArray>, val min: Int, val near: Int, val all: Boolean, val cells: List<IntArray>)
    fun ends(changes: List<Change>, ends: List<End>): List<Change> {
        var out = changes
        for (e in ends) {
            fun inBox(c: Change) = e.boxes.any { b -> c.x in b[0]..b[1] && c.y in b[2]..b[3] && c.z in b[4]..b[5] }
            val per = LinkedHashMap<Int, Int>(); for (c in out) if (c.state == AIR && inBox(c)) per.merge(c.t, 1, Int::plus)
            var at: Int? = null; var n = 0; for ((t, m) in per) if (m > n || (m == n && t < at!!)) { at = t; n = m }
            val tick = at ?: continue; if (n < e.min) continue
            val cells = LongOpenHashSet(e.cells.size * 2).apply { for (c in e.cells) add(AdrCodec.packPos(c[0], c[1], c[2])) }
            fun near(c: Change) = c.state == AIR && kotlin.math.abs(c.t - tick) <= e.near && AdrCodec.packPos(c.x, c.y, c.z) in cells
            val gone = LongOpenHashSet(); for (c in out) if (near(c)) gone.add(AdrCodec.packPos(c.x, c.y, c.z))
            val all = e.all || gone.size * 2 >= cells.size; out = out.filterNot(::near); if (all) out = out + e.cells.map { Change(tick, it[0], it[1], it[2], AIR) }
        }; return out
    }
    private const val AIR = "minecraft:air"
}
