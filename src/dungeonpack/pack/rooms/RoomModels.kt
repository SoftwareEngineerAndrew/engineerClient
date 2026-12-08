package com.engineerclient.dungeonpack.pack.rooms

import com.engineerclient.dungeonpack.pack.*
import java.io.*
import java.nio.file.Path
import java.util.zip.*

object RoomCore {
    private const val AIR = "minecraft:air"
    fun hash(name: (Int) -> String?): Int {
        val sb = StringBuilder(); var found = false; var bedrock = 0; var y = 140
        while (y >= 12) {
            val b = name(y)?.takeIf { it != AIR }
            if (!found) { if (b != null && b != "minecraft:gold_block") found = true else sb.append('0') }
            if (found) {
                if (b == null && bedrock >= 2 && y < 69) { repeat(y - 11) { sb.append('0') }; break }
                if (b == "minecraft:bedrock") bedrock++ else { bedrock = 0; if (b == "minecraft:oak_planks" || b == "minecraft:trapped_chest" || b == "minecraft:chest") { y--; continue } }
                sb.append("Block{").append(b ?: AIR).append('}')
            }
            y--
        }
        return sb.toString().hashCode()
    }
    fun ofStates(state: (Int) -> String?) = hash { state(it)?.substringBefore('[') }
    fun ofVolume(volume: RoomVolume, x: Int, z: Int) = ofStates { if (volume.contains(x, it, z)) volume.stateAt(x, it, z) else null }
}

data class WorldPos(val x: Int, val y: Int, val z: Int)
class PlacementException(message: String) : RuntimeException(message)

class Placement private constructor(val shape: String, val w: Int, val d: Int, val rot: Rot, val worldTiles: List<Tile>, val originX: Int, val originZ: Int) {
    val quarterTurns get() = rot.q
    val boxW get() = if (rot == Rot.SOUTH || rot == Rot.NORTH) w else d
    val boxD get() = if (rot == Rot.SOUTH || rot == Rot.NORTH) d else w
    fun tiles() = worldTiles
    fun toWorld(x: Int, y: Int, z: Int): WorldPos {
        val (px, pz) = when (rot) { Rot.SOUTH -> x to z; Rot.NORTH -> (w - 1 - x) to (d - 1 - z); Rot.WEST -> (d - 1 - z) to x; Rot.EAST -> z to (w - 1 - x) }
        return WorldPos(originX + px, y, originZ + pz)
    }
    fun toCanonical(wx: Int, wz: Int): Pair<Int, Int>? {
        val px = wx - originX; val pz = wz - originZ; if (px !in 0 until boxW || pz !in 0 until boxD) return null
        return when (rot) { Rot.SOUTH -> px to pz; Rot.NORTH -> (w - 1 - px) to (d - 1 - pz); Rot.WEST -> pz to (d - 1 - px); Rot.EAST -> (w - 1 - pz) to px }
    }
    private val tx0 = worldTiles.minOf { it.x }; private val tz0 = worldTiles.minOf { it.z }
    fun worldTileOf(ix: Int, iz: Int) = canonicalSize(shape).let { (nx, nz) -> placeTile(rot, ix, iz, nx, nz, tx0, tz0) }

    companion object {
        fun canonicalTiles(shape: String) = when (shape) {
            "1x1" -> listOf(Tile(0, 0)); "1x2" -> listOf(Tile(0, 0), Tile(1, 0)); "1x3" -> listOf(Tile(0, 0), Tile(1, 0), Tile(2, 0))
            "1x4" -> listOf(Tile(0, 0), Tile(1, 0), Tile(2, 0), Tile(3, 0)); "2x2" -> listOf(Tile(0, 0), Tile(1, 0), Tile(0, 1), Tile(1, 1))
            "L" -> listOf(Tile(0, 0), Tile(0, 1), Tile(1, 1)); else -> throw PlacementException("unknown room shape '$shape'")
        }
        fun canonicalSize(shape: String) = canonicalTiles(shape).let { t -> (t.maxOf { it.x } + 1) to (t.maxOf { it.z } + 1) }
        fun footprint(shape: String) = canonicalSize(shape).let { (nx, nz) -> (31 + 32 * (nx - 1)) to (31 + 32 * (nz - 1)) }
        fun legalRotations(shape: String) = when (shape) { "1x1", "L" -> Rot.entries; "1x2", "1x3", "1x4" -> listOf(Rot.SOUTH, Rot.WEST); "2x2" -> listOf(Rot.SOUTH); else -> emptyList() }
        fun tilesFor(shape: String, rot: Rot, tx0: Int, tz0: Int) = canonicalSize(shape).let { (nx, nz) -> canonicalTiles(shape).map { placeTile(rot, it.x, it.z, nx, nz, tx0, tz0) }.sortedWith(compareBy({ it.z }, { it.x })) }
        private fun placeTile(rot: Rot, ix: Int, iz: Int, nx: Int, nz: Int, tx0: Int, tz0: Int) = when (rot) {
            Rot.SOUTH -> ix to iz; Rot.NORTH -> (nx - 1 - ix) to (nz - 1 - iz); Rot.WEST -> (nz - 1 - iz) to ix; Rot.EAST -> iz to (nx - 1 - ix)
        }.let { (a, b) -> Tile(tx0 + a, tz0 + b) }

        fun of(shape: String, w: Int, d: Int, rotWord: Rot, worldTiles: List<Tile>, fairy: Boolean = false): Placement {
            val rot = if (fairy) Rot.SOUTH else rotWord
            if (rot !in legalRotations(shape)) throw PlacementException("a $shape room is never placed $rot")
            val (fw, fd) = footprint(shape); if (w != fw || d != fd) throw PlacementException("a $shape room is ${fw}x$fd blocks, but the design says ${w}x$d")
            if (worldTiles.isEmpty()) throw PlacementException("a room needs at least one tile")
            val sorted = worldTiles.sortedWith(compareBy({ it.z }, { it.x })); val tx0 = sorted.minOf { it.x }; val tz0 = sorted.minOf { it.z }
            val (nx, nz) = canonicalSize(shape); val image = canonicalTiles(shape).map { placeTile(rot, it.x, it.z, nx, nz, tx0, tz0) }.toSet()
            if (image != sorted.toSet() || sorted.size != image.size) throw PlacementException("a $shape room placed $rot covers $image, not the layout's tiles $sorted")
            for (t in sorted) if (t.x !in 0..5 || t.z !in 0..5) throw PlacementException("tile ${t.x},${t.z} is outside the 6x6 grid")
            return Placement(shape, w, d, rot, sorted, -200 + 32 * tx0, -200 + 32 * tz0)
        }
    }
}

class RoomVolume(val w: Int, val d: Int, val h: Int, val y0: Int, val palette: List<String>, val cells: ShortArray) {
    init { require(cells.size == w * d * h) { "volume is ${w}x${d}x$h but has ${cells.size} cells" } }
    fun index(x: Int, y: Int, z: Int) = ((y - y0) * d + z) * w + x
    fun contains(x: Int, y: Int, z: Int) = x in 0 until w && z in 0 until d && y >= y0 && y < y0 + h
    fun paletteIndexAt(x: Int, y: Int, z: Int) = if (contains(x, y, z)) cells[index(x, y, z)].toInt() and 0xFFFF else 0
    fun stateAt(x: Int, y: Int, z: Int) = palette[paletteIndexAt(x, y, z)]
    fun isAir(x: Int, y: Int, z: Int) = paletteIndexAt(x, y, z).let { it == 0 || palette[it] == AIR }
    fun withPatch(patch: RoomPatch): RoomVolume {
        if (patch.w != w || patch.d != d || patch.h != h || patch.y0 != y0) throw PackFormatException("patch box ${patch.w}x${patch.d}x${patch.h}@${patch.y0} does not match its volume ${w}x${d}x${h}@$y0")
        val pal = ArrayList(palette); val map = HashMap<String, Int>().apply { pal.forEachIndexed { i, s -> putIfAbsent(s, i) } }
        val remap = IntArray(patch.palette.size) { i -> map.getOrPut(patch.palette[i]) { pal += patch.palette[i]; pal.size - 1 } }
        if (pal.size > 0xFFFF) throw PackFormatException("patched palette has ${pal.size} entries")
        return RoomVolume(w, d, h, y0, pal, cells.copyOf().also { out -> for (k in patch.indices.indices) out[patch.indices[k]] = remap[patch.values[k]].toShort() })
    }
    companion object { const val AIR = "minecraft:air" }
}

class RoomPatch(val w: Int, val d: Int, val h: Int, val y0: Int, val palette: List<String>, val indices: IntArray, val values: IntArray)

object RoomBlobs {
    private const val MAX_CELLS = 64 * 1024 * 1024
    fun crc32Hex(bytes: ByteArray, off: Int = 0, len: Int = bytes.size) = "%08x".format(CRC32().apply { update(bytes, off, len) }.value)
    fun inflate(compressed: ByteArray): ByteArray {
        val inf = Inflater()
        try {
            inf.setInput(compressed); val out = ByteArrayOutputStream(compressed.size * 4); val buf = ByteArray(1 shl 16)
            while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw PackFormatException("the blob ends early"); out.write(buf, 0, n) }
            return out.toByteArray()
        } catch (e: DataFormatException) { throw PackFormatException("the blob is not a zlib stream: ${e.message}", e) } finally { inf.end() }
    }
    fun decodeVolume(compressed: ByteArray): RoomVolume {
        val r = Reader(inflate(compressed)); r.magic("RVL1"); val w = r.u16(); val d = r.u16(); val h = r.u16(); val y0 = r.u16(); val n = w.toLong() * d * h
        if (n > MAX_CELLS) throw PackFormatException("volume ${w}x${d}x$h is implausibly large")
        val palette = r.palette(); if (palette.isEmpty() || palette[0] != RoomVolume.AIR) throw PackFormatException("palette entry 0 must be minecraft:air")
        val cells = ShortArray(n.toInt()); var i = 0
        while (i < cells.size) {
            val run = r.varint(); val pal = r.varint()
            if (run < 1) throw PackFormatException("run length $run"); if (pal >= palette.size) throw PackFormatException("palette index $pal of ${palette.size}")
            if (run > cells.size - i) throw PackFormatException("runs cover more than $n cells")
            java.util.Arrays.fill(cells, i, i + run, pal.toShort()); i += run
        }
        return RoomVolume(w, d, h, y0, palette, cells)
    }
    fun decodePatch(compressed: ByteArray): RoomPatch {
        val r = Reader(inflate(compressed)); r.magic("RPT1"); val w = r.u16(); val d = r.u16(); val h = r.u16(); val y0 = r.u16(); val n = w.toLong() * d * h
        val palette = r.palette(); val k = r.varint(); if (k > n) throw PackFormatException("patch has $k changes in a box of $n cells")
        val indices = IntArray(k); val values = IntArray(k); var prev = -1L
        for (i in 0 until k) {
            val delta = r.varint().toLong(); val idx = if (i == 0) delta else prev + delta
            if (i > 0 && delta < 1) throw PackFormatException("patch indices are not increasing"); if (idx >= n) throw PackFormatException("patch index $idx outside the box")
            val pal = r.varint(); if (pal >= palette.size) throw PackFormatException("patch palette index $pal of ${palette.size}")
            indices[i] = idx.toInt(); values[i] = pal; prev = idx
        }
        return RoomPatch(w, d, h, y0, palette, indices, values)
    }
    private class Reader(val b: ByteArray) {
        var p = 0
        fun need(n: Int) { if (p + n > b.size) throw PackFormatException("the blob ends early") }
        fun magic(m: String) { need(4); val got = String(b, 0, 4, Charsets.US_ASCII); if (got != m) throw PackFormatException("bad magic '$got', expected '$m'"); p = 4 }
        fun u16(): Int { need(2); return ((b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)).also { p += 2 } }
        fun varint(): Int {
            var v = 0L; var s = 0
            while (true) { need(1); val x = b[p++].toInt() and 0xFF; v = v or ((x and 0x7F).toLong() shl s); if (x and 0x80 == 0) break; s += 7; if (s > 35) throw PackFormatException("varint too long") }
            if (v > Int.MAX_VALUE) throw PackFormatException("varint too large"); return v.toInt()
        }
        fun palette() = List(varint().also { if (it > 0xFFFF) throw PackFormatException("palette has $it entries") }) { val len = varint(); need(len); String(b, p, len, Charsets.UTF_8).also { p += len } }
    }
}

interface BlobSource : Closeable { val size: Long; fun read(off: Long, len: Int): ByteArray }
class FileBlobSource(path: Path) : BlobSource {
    private val file = RandomAccessFile(path.toFile(), "r"); override val size = file.length()
    @Synchronized override fun read(off: Long, len: Int): ByteArray {
        if (off < 0 || len < 0 || off + len > size) throw PackFormatException("blob $off+$len is outside the file ($size bytes)")
        return ByteArray(len).also { file.seek(off); file.readFully(it) }
    }
    override fun close() = file.close()
}
