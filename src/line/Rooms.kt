package adm.line

import adm.line.Catalogue.Kind
import adm.line.Catalogue.base
import adm.line.Catalogue.designs
import adm.line.Catalogue.doorKind
import adm.line.Catalogue.doorProbes
import adm.line.Catalogue.doorTable
import adm.line.Catalogue.floorAt
import adm.line.Catalogue.kinds
import adm.line.Catalogue.names
import adm.line.Catalogue.puzzles
import adm.line.Catalogue.reps
import adm.line.Catalogue.row
import adm.line.Catalogue.table
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.util.Mth
import net.minecraft.world.level.block.Block


object Rooms {
    // One cell of a room as it stands: which tile of it, the room's turn (south, west, north, east), and the room's NW cell.
    class Cell(val kind: Kind, val tile: Int, val turn: Int, val design: Int, val read: Boolean, val match: Int, val nwI: Int, val nwJ: Int) {
        val room get() = kind.name
        val tx get() = kind.tiles[2 * tile]
        val tz get() = kind.tiles[2 * tile + 1]
        internal var got: HashMap<Int, Int>? = null
        var patterns: IntArray? = null
            internal set
        var variant: Int = -1
            internal set
    }

    var stats: HashMap<String, Int>? = null
    private fun count(k: String, n: Int = 1) { stats?.merge(k, n, Int::plus) }

    private val probes = arrayOfNulls<IntArray>(9)
    private val type = intArrayOf(0, 7, 3, 4, 8, 6, 1, 5, 2)
    private var nameOf = IntArray(0)

    private val cells = arrayOfNulls<Cell>(36)
    private var matches = 0
    fun cell(n: Int) = cells[n]
    var entranceCell = -1
        private set
    private val doorAt = IntArray(72)
    private val doorFloors = arrayOfNulls<IntArray>(72)
    fun door(edge: Int): String? = doorAt[edge].takeIf { it >= 0 }?.let(Catalogue::door)
    internal fun doorStamp(edge: Int) = doorAt[edge]
    internal fun doorFloor(edge: Int) = doorFloors[edge]
    private val seen = ByteArray(256)
    var on = false
    var biomeBits = 0

    fun reset(minY: Int) {
        Wire.minY = minY
        cells.fill(null)
        entranceCell = -1
        doorAt.fill(-1)
        doorFloors.fill(null)
        Grids.reset()
    }

    fun warmUp() = load()

    private fun load() {
        if (nameOf.isNotEmpty()) return
        for (cls in 0 until 9) {
            val rep = reps[type[cls] shr 2]
            probes[cls] = IntArray(rep.size).also { p ->
                for (q in 0 until rep.size / 3) {
                    var x = rep[3 * q]
                    var z = rep[3 * q + 2]
                    repeat(type[cls] and 3) { val t = x; x = 30 - z; z = t }
                    p[3 * q] = x; p[3 * q + 1] = rep[3 * q + 1]; p[3 * q + 2] = z
                }
            }
        }
        nameOf = IntArray(Block.BLOCK_STATE_REGISTRY.size()) { -1 }
        Wire.stateBits = Mth.ceillog2(Block.BLOCK_STATE_REGISTRY.size())
    }

    private fun named(state: Int): Int {
        if (state !in nameOf.indices) return 254
        var v = nameOf[state]
        if (v < 0) {
            val i = names.indexOf(name(state))
            v = if (i in 0..253) i else 254
            nameOf[state] = v
        }
        return v
    }
    fun name(state: Int): String = BuiltInRegistries.BLOCK.getKey(Block.stateById(state).block).path

    private fun x0(i: Int) = -200 + 32 * i
    private fun band(l: Int) = if (l < 8) 0 else if (l < 24) 1 else 2

    // Returns true when every cell overlapped by this chunk is a matched dungeon room and Grids.verify() accepts all
    // 65,536 blocks + biomes; false sends the chunk to raw.packet (unknown/ambiguous rooms, >MAX_DIFFS changes, biome
    // diffs, and unmatched non-grid chunks).
    fun chunk(x: Int, z: Int, sections: ByteArray, out: (Line) -> Unit): Boolean {
        if (!on) return false
        load()
        if (biomeBits == 0) Values.registries?.let { biomeBits = Mth.ceillog2(it.lookupOrThrow(Registries.BIOME).size()) }
        Wire.biomeBits = biomeBits
        Wire.of(sections)
        val cx = x * 16
        val cz = z * 16
        var touched = 0
        var allOk = true
        for (i in 0 until 6) for (j in 0 until 6) {
            val lx0 = maxOf(cx, x0(i)) - x0(i)
            val lx1 = minOf(cx + 15, x0(i) + 30) - x0(i)
            val lz0 = maxOf(cz, x0(j)) - x0(j)
            val lz1 = minOf(cz + 15, x0(j) + 30) - x0(j)
            if (lx0 > lx1 || lz0 > lz1) continue
            touched++
            if (!piece(i, j, x0(i) - cx, x0(j) - cz, band(lx0) * 3 + band(lz0), lx0, lx1, lz0, lz1, out)) allOk = false
        }
        if (touched > 0) {
            doors(cx, cz, out)
            return allOk && Grids.verify(x, z, sections, out)
        }
        return if (Grids.touchesEntrance(x, z)) Grids.verify(x, z, sections, out) else Grids.verifyStatic(x, z, sections, out)
    }

    private fun piece(i: Int, j: Int, ox: Int, oz: Int, cls: Int, lx0: Int, lx1: Int, lz0: Int, lz1: Int, out: (Line) -> Unit): Boolean {
        count("pieces")
        val known = cells[i * 6 + j]
        if (known != null) {
            pattern(known, i, j, ox, oz, lx0, lx1, lz0, lz1, out)
            return true
        }
        val p = probes[cls]!!
        val np = p.size / 3
        for (q in 0 until np) seen[q] = named(Wire.at(ox + p[3 * q], p[3 * q + 1], oz + p[3 * q + 2])).toByte()
        val t = type[cls] shr 2
        val m = type[cls] and 3
        var b1 = 5
        var b2 = 5
        var best = -1
        var next = -1
        for (d in 0 until designs.size / 3) {
            val o = d * row + base[t]
            for (k in 0 until designs[3 * d + 2]) {
                val jj = (m - k) and 3
                var miss = 0
                for (q in 0 until np) {
                    val e = table[o + 4 * q + jj]
                    if (e != WILD && e != seen[q] && ++miss >= b2) break
                }
                if (miss < b1) { b2 = b1; next = best; b1 = miss; best = d * 4 + k } else if (miss < b2) { b2 = miss; next = d * 4 + k }
            }
        }
        if (b1 > 2) { count("pieces unknown"); return false }
        if (b2 < b1 + 2) {
            if (stats != null) count("ambiguous $b1 $b2 " + kinds[designs[3 * (best shr 2)]].name + " | " + kinds[designs[3 * (next shr 2)]].name)
            count("pieces ambiguous")
            return false
        }
        val d = best shr 2
        val kind = kinds[designs[3 * d]]
        val tile = designs[3 * d + 1]
        val turn = best and 3
        val (oi, oj) = kind.placed(turn, kind.tiles[2 * tile], kind.tiles[2 * tile + 1])
        val nwI = i - oi
        val nwJ = j - oj
        for (n in 0 until kind.tiles.size / 2) {
            val (pi, pj) = kind.placed(turn, kind.tiles[2 * n], kind.tiles[2 * n + 1])
            val ci = nwI + pi
            val cj = nwJ + pj
            if (ci !in 0..5 || cj !in 0..5) { count("rooms off the grid"); continue }
            if (cells[ci * 6 + cj] != null) count("rooms over a known cell")
            cells[ci * 6 + cj] = Cell(kind, n, turn, if (n == tile) d else design(kind, n), n == tile, matches, nwI, nwJ)
            if (kind.type == "entrance") entranceCell = ci * 6 + cj
        }
        matches++
        out(RoomPlaced(i * 6 + j, Catalogue.number(kind), turn, tile))
        count("rooms")
        count("rooms from " + if (lx1 - lx0 < 8 && lz1 - lz0 < 8) "corner" else if (lx1 - lx0 < 8 || lz1 - lz0 < 8) "side" else "middle")
        if (b1 > 0) count("rooms with a probe off", b1)
        pattern(cells[i * 6 + j] ?: return true, i, j, ox, oz, lx0, lx1, lz0, lz1, out)
        return true
    }

    private fun design(kind: Kind, tile: Int): Int {
        val k = kinds.indexOf(kind)
        var found = -1
        for (d in 0 until designs.size / 3) if (designs[3 * d] == k && designs[3 * d + 1] == tile) { if (found >= 0) return -1; found = d }
        return found
    }

    // A puzzle's pattern: the blocks of its groups, as the room was built, in the room's frame. Written once all are in.
    private fun pattern(cell: Cell, i: Int, j: Int, ox: Int, oz: Int, lx0: Int, lx1: Int, lz0: Int, lz1: Int, out: (Line) -> Unit) {
        val gs = puzzles[cell.kind] ?: return
        val got = cell.got ?: HashMap<Int, Int>().also { cell.got = it }
        if (got.containsKey(-1)) return
        var all = true
        for (g in gs) for (a in g.at) {
            if (a in got) continue
            var x = a % 31
            var z = a / 31 % 31
            repeat(cell.turn) { val t = x; x = 30 - z; z = t }
            if (x in lx0..lx1 && z in lz0..lz1) got[a] = named(Wire.at(ox + x, a / 961, oz + z)) else all = false
        }
        if (!all) return
        got[-1] = 0
        val ids = IntArray(gs.size) { n -> gs[n].patterns.indexOfFirst { l -> l.indices.all { l[it] < 0 || l[it] == got[gs[n].at[it]] } } }
        cell.patterns = ids
        out(RoomPuzzle(i * 6 + j, Catalogue.number(cell.kind), IntArray(ids.size) { ids[it] and 255 }))
        count("puzzles")
        if (ids.any { it < 0 }) count("puzzles with a pattern unknown")
    }

    private const val WILD: Byte = -1

    // The edges whose door box is in this chunk (each box is inside one), south and east of a cell. An edge inside one
    // room reads nothing; another reads the door probes, and a door's floor is read the first time it is seen. A chunk
    // sent again writes a door again only when it changed (opened).
    private fun doors(cx: Int, cz: Int, out: (Line) -> Unit) {
        for (i in 0 until 6) for (j in 0 until 6) for (side in 0..1) {
            val ni = i + side
            val nj = j + 1 - side
            if (ni > 5 || nj > 5) continue
            val ex = x0(i) + if (side == 0) 0 else 31
            val ez = x0(j) + if (side == 0) 31 else 30
            if ((ex + 15 * (1 - side)) shr 4 != cx shr 4 || (ez - 15 * side) shr 4 != cz shr 4) continue
            val a = cells[i * 6 + j]
            val b = cells[ni * 6 + nj]
            if (a != null && b != null && a.match == b.match) continue
            edge(ex - cx, ez - cz, side, doorProbes)
            val s = stamp()
            val e = (i * 6 + j) * 2 + side
            if (s < 0) { count("edges without a door"); continue }
            if (doorAt[e] == s) { count("doors again, same"); continue }
            val floor = doorAt[e] < 0
            doorAt[e] = s
            Grids.doorChanged(i, j, side)
            out(DoorSeen(e, s))
            count("doors " + Catalogue.door(s))
            if (!floor) continue
            edge(ex - cx, ez - cz, side, floorAt)
            val fl = IntArray(floorAt.size / 3) { seen[it].toInt() and 255 }
            doorFloors[e] = fl
            out(DoorFloor(e, fl))
        }
    }

    // Reads an edge's blocks at (y, along, across + 4) into seen. Along runs east on a south edge and north on an east
    // one; across, from the cell into the next.
    private fun edge(ox: Int, oz: Int, side: Int, at: IntArray) {
        for (q in 0 until at.size / 3) {
            val al = at[3 * q + 1]
            val ac = at[3 * q + 2] - 4
            seen[q] = named(if (side == 0) Wire.at(ox + al, at[3 * q], oz + ac) else Wire.at(ox + ac, at[3 * q], oz - al)).toByte()
        }
    }

    // The door stamp the probes read, taken as a room is, or -1.
    private fun stamp(): Int {
        val n = doorProbes.size / 3
        var b1 = 5
        var b2 = 5
        var best = -1
        for (s in doorKind.indices) {
            var miss = 0
            for (q in 0 until n) {
                val e = doorTable[s * n + q]
                if (e != WILD && e != seen[q] && ++miss >= b2) break
            }
            if (miss < b1) { b2 = b1; b1 = miss; best = s } else if (miss < b2) b2 = miss
        }
        return if (b1 <= 2 && b2 >= b1 + 2) best else -1
    }

    // A chunk as it came: sections one after another, each a block count, a fluid count, then blocks and biomes as
    // a palette and packed longs. Only the headers up to the section asked for are read, and one long per block.
    object Wire {
        var minY = 0
        var stateBits = 15
        var biomeBits = 0
        private var b = ByteArray(0)
        private var pos = 0
        private var parsed = 0
        private val bits = IntArray(32)
        private val data = IntArray(32)
        private val pal = IntArray(32 * 256)

        fun of(bytes: ByteArray) {
            b = bytes
            pos = 0
            parsed = 0
        }

        fun at(x: Int, y: Int, z: Int): Int {
            val s = (y - minY) shr 4
            if (s < 0 || x !in 0..15 || z !in 0..15) return 0
            while (parsed <= s) if (!section()) return 0
            val n = bits[s]
            if (n == 0) return pal[s shl 8]
            val i = (((y - minY) and 15) shl 8) or (z shl 4) or x
            val per = 64 / n
            val li = i / per
            var o = data[s] + li * 8
            var v = 0L
            repeat(8) { v = (v shl 8) or (b[o++].toLong() and 255) }
            val e = ((v ushr ((i - li * per) * n)) and ((1L shl n) - 1)).toInt()
            return if (n > 8) e else pal[(s shl 8) + e]
        }

        private fun section(): Boolean {
            if (pos >= b.size || parsed >= 32) return false
            val s = parsed++
            pos += 4
            var n = b[pos++].toInt()
            when {
                n == 0 -> pal[s shl 8] = varint()
                n <= 8 -> { if (n < 4) n = 4; repeat(varint()) { pal[(s shl 8) + it] = varint() } }
                else -> n = stateBits
            }
            bits[s] = n
            data[s] = pos
            if (n > 0) pos += (4096 + 64 / n - 1) / (64 / n) * 8
            var m = b[pos++].toInt()
            when {
                m == 0 -> varint()
                m <= 3 -> repeat(varint()) { varint() }
                else -> m = biomeBits
            }
            if (m > 0) pos += (64 + 64 / m - 1) / (64 / m) * 8
            return true
        }

        private fun varint(): Int {
            var v = 0
            var k = 0
            while (true) {
                val c = b[pos++].toInt()
                v = v or ((c and 127) shl k)
                if (c and 128 == 0) return v
                k += 7
            }
        }
    }
}
