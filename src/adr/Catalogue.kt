package com.engineerclient.adr

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.tukaani.xz.XZInputStream
import org.slf4j.LoggerFactory
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

// Site template catalogues (see Templates): <section>-<version>.json.xz at site /adr/cat/, built by site tools/catalogue.mjs from its own runs; immutable once published. Consts below = versions this build emits (viewer has all). Fetched once into dir; unfetchable/broken -> skipped, run uploads without it.
class Catalogue(val blocks: Blocks?, val values: Values? = null, val skulls: Skulls? = null, val dict: Dict? = null) {

    // blocks-N.json.xz: {pieces:[Templates piece key], next:[[pieceIdx] most-likely-first], ends:[{boxes,min,near,rule,cells}]} (Templates.ends)
    class Blocks(val version: Int, val pieces: List<String>, val next: List<IntArray>, val ends: List<Templates.End>) {
        val id = HashMap<String, Int>(pieces.size * 2).apply { pieces.forEachIndexed { i, k -> putIfAbsent(k, i) } }
    }

    // values-N.json.xz: {fields:{field:[value|null]}} (gear, head skins, names, poses, types); lookup by canon().
    class Values(val version: Int, val fields: Map<String, Map<String, Int>>, val lists: Map<String, List<com.google.gson.JsonElement>> = emptyMap())

    // skulls-N.json.xz: {tex:[skin], spots:[[space,a,y,b,texIdx]]}; key = skullKey() in Templates.Frame coords.
    class Skulls(val version: Int, val id: Map<String, Int>)

    // Shared dictionary text (site's own runs, no player data); uploads are packed after it to back-reference it (UploadPacker). packed = its LZMA2 prefix, omitted from uploads; site+viewer have it.
    class Dict(val version: Int, val text: ByteArray, val packed: ByteArray) {
        // Whether this build packs text to exactly packed; set once by UploadPacker.
        @Volatile var usable: Boolean? = null
    }

    companion object {
        const val DICT = 1
        const val BLOCKS = 1
        const val VALUES = 3
        const val SKULLS = 1
        private const val MAX_BYTES = 16 shl 20
        private const val MAX_TEXT = 256L shl 20
        private val log = LoggerFactory.getLogger("engineerclient")
        // Strong for the game session, explicit lifecycle (clearCache: ADR turned off). Was a SoftReference: cleared at
        // every heap peak, so post-run uploads re-read + re-parsed all sections (~170 MB of reads, big byte[]/char[] churn).
        // Bounded: a load estimated over cacheCapMb isn't kept (logged).
        private var cached: Catalogue? = null
        @JvmField @Volatile var cacheCapMb = 512
        @JvmField @Volatile var cachedBytes = 0L
        @JvmField @Volatile var loads = 0
        @JvmField @Volatile var hits = 0

        @Synchronized fun clearCache() {
            if (cached != null) log.info("[TickWave][AdrCatalogue] cache released (~{} KB)", cachedBytes shr 10)
            cached = null
            cachedBytes = 0L
        }

        @Synchronized fun load(dir: Path, fetch: (String) -> ByteArray?): Catalogue {
            cached?.let { if (it.blocks != null && it.values != null && it.skulls != null && it.dict != null) { hits++; return it } }
            return loadUncached(dir, fetch).also { c ->
                loads++
                val bytes = estimateBytes(c)
                val keep = bytes <= cacheCapMb.toLong() shl 20
                cached = if (keep) c else null
                cachedBytes = if (keep) bytes else 0L
                log.info("[TickWave][AdrCatalogue] loaded #{}: ~{} KB (cap {} MB) {}", loads, bytes shr 10, cacheCapMb, if (keep) "cached" else "NOT cached: over cap")
            }
        }

        // Rough retained size: strings 2 B/char + ~48 B per map entry/object.
        fun estimateBytes(c: Catalogue): Long {
            var b = 0L
            c.dict?.let { b += it.text.size + it.packed.size }
            c.values?.let { v -> for ((f, m) in v.fields) { b += f.length * 2L + 48; for (k in m.keys) b += k.length * 2L + 64 }; for (l in v.lists.values) b += l.size * 48L }
            c.skulls?.let { s -> for (k in s.id.keys) b += k.length * 2L + 64 }
            c.blocks?.let { bl -> for (p in bl.pieces) b += p.length * 4L + 96; for (n in bl.next) b += n.size * 4L + 16; b += bl.ends.size * 256L }
            return b
        }

        private fun loadUncached(dir: Path, fetch: (String) -> ByteArray?): Catalogue {
            val blocks = section(dir, "blocks-$BLOCKS.json.xz", fetch) { readBlocks(it, BLOCKS) }
            val values = section(dir, "values-$VALUES.json.xz", fetch) { readValues(it, VALUES) }
            val skulls = section(dir, "skulls-$SKULLS.json.xz", fetch) { readSkulls(it, SKULLS) }
            val dict = section(dir, "dict-$DICT.bin", fetch, raw = true) { readDict(it, DICT) }
            val current = setOf("blocks-$BLOCKS.json.xz", "values-$VALUES.json.xz", "skulls-$SKULLS.json.xz", "dict-$DICT.bin")
            // Delete versions this build no longer emits.
            runCatching { Files.list(dir).use { l -> l.filter { it.fileName.toString().let { n -> (n.endsWith(".json.xz") || n.endsWith(".bin")) && n !in current } }.toList() }.forEach(Files::deleteIfExists) }
            return Catalogue(blocks, values, skulls, dict)
        }

        private fun <T> section(dir: Path, name: String, fetch: (String) -> ByteArray?, raw: Boolean = false, read: (InputStream) -> T): T? {
            val file = dir.resolve(name)
            try {
                if (!Files.isRegularFile(file)) {
                    val bytes = fetch(name)?.takeIf { it.size in 1..MAX_BYTES } ?: return null
                    Files.createDirectories(dir)
                    val part = dir.resolve("$name.part")
                    Files.write(part, bytes)
                    Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }
                return Files.newInputStream(file).use { read(if (raw) it.buffered() else XZInputStream(it.buffered(), 32768)) }
            } catch (e: Exception) {
                // deleted -> refetched next time
                log.warn("[ec] adr: catalogue $name couldn't be had, uploading without it: $e")
                runCatching { Files.deleteIfExists(file) }
                return null
            }
        }

        fun readBlocks(input: InputStream, version: Int): Blocks {
            val pieces = ArrayList<String>()
            val next = ArrayList<IntArray>()
            val ends = ArrayList<Templates.End>()
            JsonReader(InputStreamReader(Capped(input, MAX_TEXT), Charsets.UTF_8)).use { r ->
                r.beginObject()
                while (r.hasNext()) when (r.nextName()) {
                    "pieces" -> { r.beginArray(); while (r.hasNext()) pieces += r.nextString(); r.endArray() }
                    "next" -> { r.beginArray(); while (r.hasNext()) { r.beginArray(); val l = ArrayList<Int>(); while (r.hasNext()) l += r.nextInt(); r.endArray(); next += l.toIntArray() }; r.endArray() }
                    "ends" -> { r.beginArray(); while (r.hasNext()) ends += readEnd(r); r.endArray() }
                    else -> r.skipValue()
                }
                r.endObject()
            }
            if (pieces.isEmpty()) throw IllegalStateException("no pieces")
            for (l in next) for (n in l) if (n !in pieces.indices) throw IllegalStateException("next $n of ${pieces.size}")
            while (next.size < pieces.size) next += IntArray(0)
            return Blocks(version, pieces, next, ends)
        }

        fun readValues(input: InputStream, version: Int): Values {
            val o = com.google.gson.JsonParser.parseReader(InputStreamReader(Capped(input, MAX_TEXT), Charsets.UTF_8)).asJsonObject
            val fields = HashMap<String, Map<String, Int>>()
            val lists = HashMap<String, List<com.google.gson.JsonElement>>()
            for ((f, list) in o.getAsJsonObject("fields").entrySet()) {
                val m = HashMap<String, Int>()
                list.asJsonArray.forEachIndexed { i, v -> if (!v.isJsonNull) m.putIfAbsent(canon(v), i) } // null = removed entry
                fields[f] = m; lists[f] = list.asJsonArray.toList()
            }
            if (fields.isEmpty()) throw IllegalStateException("no fields")
            return Values(version, fields, lists)
        }

        // dict-N.bin: "ADRD", int32 BE text len, then LZMA2 chunks (no end marker).
        fun readDict(input: InputStream, version: Int): Dict {
            val all = Capped(input, MAX_BYTES.toLong()).readAllBytes()
            if (all.size < 9 || String(all, 0, 4, Charsets.US_ASCII) != "ADRD") throw IllegalStateException("not a dictionary")
            val len = java.nio.ByteBuffer.wrap(all, 4, 4).int
            if (len !in 1..DICT_TEXT) throw IllegalStateException("dictionary of $len")
            val packed = all.copyOfRange(8, all.size)
            // + 0 byte = LZMA2 end marker
            val text = org.tukaani.xz.LZMA2InputStream(java.io.ByteArrayInputStream(packed + 0.toByte()), DICT_WINDOW).use { Capped(it, len.toLong() + 1).readAllBytes() }
            if (text.size != len) throw IllegalStateException("dictionary text ${text.size} of $len")
            return Dict(version, text, packed)
        }
        private const val DICT_TEXT = 6 shl 20
        const val DICT_WINDOW = 8 shl 20

        fun readSkulls(input: InputStream, version: Int): Skulls {
            val o = com.google.gson.JsonParser.parseReader(InputStreamReader(Capped(input, MAX_TEXT), Charsets.UTF_8)).asJsonObject
            val tex = o.getAsJsonArray("tex").map { it.asString }
            val id = HashMap<String, Int>()
            o.getAsJsonArray("spots").forEachIndexed { i, e ->
                val a = e.asJsonArray
                id.putIfAbsent(skullKey(a[0].asString, a[1].asInt, a[2].asInt, a[3].asInt, tex[a[4].asInt]), i)
            }
            if (id.isEmpty()) throw IllegalStateException("no spots")
            return Skulls(version, id)
        }
        fun skullKey(space: String, a: Int, y: Int, b: Int, tex: String) = "$space|$a,$y,$b|$tex"

        // Canonical text so -10.0 == -10, as viewer does.
        fun canon(e: com.google.gson.JsonElement): String = when {
            e is com.google.gson.JsonArray -> e.joinToString(",", "[", "]") { canon(it) }
            e is com.google.gson.JsonPrimitive && e.isNumber -> runCatching { java.math.BigDecimal(e.asString).stripTrailingZeros().toPlainString() }.getOrDefault(e.asString).let { if (it == "-0") "0" else it }
            e is com.google.gson.JsonObject -> e.entrySet().joinToString(",", "{", "}") { com.google.gson.JsonPrimitive(it.key).toString() + ":" + canon(it.value) }
            else -> e.toString()
        }

        private fun readEnd(r: JsonReader): Templates.End {
            val boxes = ArrayList<IntArray>(); val cells = ArrayList<IntArray>()
            var min = Int.MAX_VALUE; var near = 0; var all = false
            fun ints(): IntArray { r.beginArray(); val l = ArrayList<Int>(); while (r.hasNext()) l += r.nextInt(); r.endArray(); return l.toIntArray() }
            r.beginObject()
            while (r.hasNext()) when (r.nextName()) {
                "boxes" -> { r.beginArray(); while (r.hasNext()) boxes += ints().also { require(it.size == 6) }; r.endArray() }
                "cells" -> { r.beginArray(); while (r.hasNext()) cells += ints().also { require(it.size == 3) }; r.endArray() }
                "min" -> min = r.nextInt()
                "near" -> near = r.nextInt()
                "rule" -> all = if (r.peek() == JsonToken.STRING) r.nextString() == "all" else { r.skipValue(); false }
                else -> r.skipValue()
            }
            r.endObject()
            return Templates.End(boxes, min, near, all, cells)
        }
    }

    private class Capped(private val input: InputStream, private var max: Long) : InputStream() {
        override fun read(): Int = if (max-- <= 0) throw java.io.IOException("too big") else input.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (max <= 0) throw java.io.IOException("too big")
            val n = input.read(b, off, minOf(len.toLong(), max).toInt())
            if (n > 0) max -= n
            return n
        }
        override fun close() = input.close()
    }
}
