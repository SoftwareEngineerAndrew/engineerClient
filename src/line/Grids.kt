package adm.line

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.AnvilBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.AttachFace
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

// Full exact BlockState 32x32 tile grids (including internal seams between tiles of multi-tile rooms), multi-variant
// room grids (e.g. Blood's 3 themes), puzzle pattern overlays, and 20x2 door stamps from catalogue/grids.bin.
// Verifies all 65,536 blocks of a matched dungeon chunk linearly off the raw wire bytes, respecting live block edits
// (BlockSet/BlockSets/RoomDiff) so chunk reloads never replay known edits.
object Grids {
    const val MAX_DIFFS = 256
    var enabled = true

    private val ROTS = arrayOf(Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180, Rotation.COUNTERCLOCKWISE_90)

    // Exact Hypixel 1.8 room-paster forward rotation.
    fun hypixelRotate(st: BlockState, turn: Int): BlockState {
        val t = turn and 3
        if (t == 0) return st
        val b = st.block
        if (b === Blocks.END_PORTAL_FRAME) return st
        if (b is ButtonBlock && st.getValue(ButtonBlock.FACE) != AttachFace.WALL) return st
        if (b is AnvilBlock) return st.rotate(ROTS[t and 1])
        return st.rotate(ROTS[t])
    }

    // Exact inverse of hypixelRotate (AnvilBlock uses COUNTERCLOCKWISE_90 on odd turns so rotate(unrotate(st)) == st).
    fun hypixelUnrotate(st: BlockState, turn: Int): BlockState {
        val t = turn and 3
        if (t == 0) return st
        val b = st.block
        if (b === Blocks.END_PORTAL_FRAME) return st
        if (b is ButtonBlock && st.getValue(ButtonBlock.FACE) != AttachFace.WALL) return st
        if (b is AnvilBlock) return if ((t and 1) == 1) st.rotate(Rotation.COUNTERCLOCKWISE_90) else st
        return st.rotate(ROTS[(4 - t) and 3])
    }

    class Grid(val minY: Int, val height: Int, val stride: Int, val rotPal: Array<IntArray>, private val bytes: ByteArray?, private val shorts: ShortArray?) {
        fun at(y: Int, canonPos: Int): Int {
            val idx = (y - minY) * stride + canonPos
            return if (bytes != null) bytes[idx].toInt() and 0xff else shorts!![idx].toInt() and 0xffff
        }
    }

    class PuzPat(val pos: IntArray, val rotStates: Array<IntArray>) // pos[k] = (y << 10) | canonPos

    private var loaded = false
    private var grids = arrayOfNulls<Grid>(0)
    private var byTile = HashMap<Int, Grid>()
    private var variants = HashMap<Int, Array<Grid>>() // designId -> variant grids (e.g. Blood)
    private var entranceExt = HashMap<Int, Grid>() // Entrance designId -> 32x15 extension grid (canZ == -1 and 31..44)
    private var bossChunks = HashMap<Long, Grid>() // chunkKey -> static F7 boss arena 16x16 chunk grid (stride 256)
    private var puzPats = HashMap<Int, PuzPat>() // (kindId << 12) | (groupIdx << 6) | patIdx
    private var doorStamps = arrayOfNulls<IntArray>(0) // [stamp * 2 + side][810]: stateId or -1
    private var floorStateOf = IntArray(0)
    private var airId = 0

    // Live per-chunk overlay of already-known edits (prior RoomDiffs + BlockSet/BlockSets) so reloads don't re-emit them.
    private class Overlay {
        val map = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
        var secMask = 0
        fun put(pos16: Int, st: Int) { map.put(pos16, st); secMask = secMask or (1 shl (pos16 ushr 12)) }
        fun remove(pos16: Int) { map.remove(pos16) }
    }
    private val verified = HashSet<Long>()
    private val known = HashMap<Long, Overlay>()

    // Per-run lossless biome deduplication: first unique 16-section biome blob gets id 0 (default, 0 bytes per chunk);
    // chunks with any other biome blob emit room.biomedef (once per unique blob) + room.biome(cx, cz, id) (once per change).
    private class BiomeKey(val bytes: ByteArray, val len: Int = bytes.size) {
        val hash: Int = run {
            var h = 1
            for (i in 0 until len) h = 31 * h + bytes[i].toInt()
            h
        }
        override fun hashCode(): Int = hash
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is BiomeKey || other.len != len) return false
            for (i in 0 until len) if (bytes[i] != other.bytes[i]) return false
            return true
        }
    }
    private val biomeDefIds = HashMap<BiomeKey, Int>()
    private val lastChunkBiome = HashMap<Long, Int>()
    private val readBiomeDefs = ArrayList<ByteArray>()
    private val readChunkBiome = HashMap<Long, Int>()
    private var biomeBuf = ByteArray(512)

    // Reusable per-chunk scratch buffers (zero heap allocation on the hot path).
    private val colGrid = arrayOfNulls<Grid>(256)
    private val colPal = arrayOfNulls<IntArray>(256)
    private val colMinY = IntArray(256)
    private val colMaxY = IntArray(256)
    private val colCanon = IntArray(256)
    private val doorOv = IntArray(10 * 256) { -1 } // y = 66..75
    private var hasDoorOv = false
    private val puzOv = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
    private var puzMask = 0
    private val secPal = IntArray(256)
    private val diffs = IntArray(MAX_DIFFS * 2)

    private fun chunkKey(cx: Int, cz: Int) = (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL)

    fun reset() {
        verified.clear()
        known.clear()
        resetBiomes()
    }

    fun resetBiomes() {
        biomeDefIds.clear()
        lastChunkBiome.clear()
        readBiomeDefs.clear()
        readChunkBiome.clear()
    }

    fun defineBiome(data: ByteArray) {
        readBiomeDefs.add(data)
    }

    fun setChunkBiome(cx: Int, cz: Int, id: Int) {
        readChunkBiome[chunkKey(cx, cz)] = id
    }

    fun reconstructBiomes(cx: Int, cz: Int): ByteArray? =
        readBiomeDefs.getOrNull(readChunkBiome[chunkKey(cx, cz)] ?: 0)

    fun extractBiomes(sections: ByteArray): ByteArray {
        val stateBits = Rooms.Wire.stateBits
        val biomeBits = Rooms.Wire.biomeBits
        var pos = 0
        var len = 0
        var out = ByteArray(128)
        fun varint(): Int {
            var v = 0; var k = 0
            while (true) { val c = sections[pos++].toInt(); v = v or ((c and 127) shl k); if (c and 128 == 0) return v; k += 7 }
        }
        while (pos < sections.size) {
            pos += 4
            var n = sections[pos++].toInt() and 0xff
            when {
                n == 0 -> varint()
                n <= 8 -> { if (n < 4) n = 4; repeat(varint()) { varint() }; pos += (4096 + 64 / n - 1) / (64 / n) * 8 }
                else -> pos += (4096 + 64 / stateBits - 1) / (64 / stateBits) * 8
            }
            val bStart = pos
            val m = sections[pos++].toInt() and 0xff
            when {
                m == 0 -> varint()
                m <= 3 -> { repeat(varint()) { varint() }; val per = 64 / m; pos += ((64 + per - 1) / per) * 8 }
                else -> { val per = 64 / biomeBits; pos += ((64 + per - 1) / per) * 8 }
            }
            val span = pos - bStart
            if (len + span > out.size) {
                var cap = out.size * 2
                while (cap < len + span) cap *= 2
                out = out.copyOf(cap)
            }
            System.arraycopy(sections, bStart, out, len, span)
            len += span
        }
        return out.copyOf(len)
    }

    fun blockChanged(x: Int, y: Int, z: Int, stateId: Int) {
        val k = chunkKey(x shr 4, z shr 4)
        if (k !in verified) return
        val dy = y - Rooms.Wire.minY
        if (dy !in 0..255) return
        val pos16 = (dy shl 8) or ((z and 15) shl 4) or (x and 15)
        known.getOrPut(k) { Overlay() }.put(pos16, stateId)
    }

    internal fun doorChanged(i: Int, j: Int, side: Int) {
        val ex = -200 + 32 * i + if (side == 0) 0 else 31
        val ez = -200 + 32 * j + if (side == 0) 31 else 30
        val cx = (ex + 15 * (1 - side)) shr 4
        val cz = (ez - 15 * side) shr 4
        val ov = known[chunkKey(cx, cz)] ?: return
        val minY = Rooms.Wire.minY
        val wx0 = cx * 16; val wz0 = cz * 16
        for (y in 66..75) {
            val dy = y - minY
            if (dy !in 0..255) continue
            for (a in 11..19) for (d in -4..4) {
                val wx = if (side == 0) ex + a else ex + d
                val wz = if (side == 0) ez + d else ez - a
                ov.remove((dy shl 8) or ((wz - wz0) shl 4) or (wx - wx0))
            }
        }
    }

    fun warmUp() = load()

    private fun load() {
        if (loaded) return
        loaded = true
        airId = Block.getId(Blocks.AIR.defaultBlockState())
        val raw = Catalogue.res("grids.bin")
        DataInputStream(GZIPInputStream(ByteArrayInputStream(raw))).use { s ->
            s.skipNBytes(4) // "ADMG"
            val ver = s.readUnsignedByte()
            val nStates = s.readUnsignedShort()
            val rotStates = Array(4) { IntArray(nStates) }
            for (k in 0 until nStates) {
                val st = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, s.readUTF(), false).blockState
                rotStates[0][k] = Block.getId(st)
                rotStates[1][k] = Block.getId(hypixelRotate(st, 1))
                rotStates[2][k] = Block.getId(hypixelRotate(st, 2))
                rotStates[3][k] = Block.getId(hypixelRotate(st, 3))
            }
            fun readGrid(stride: Int = 1024): Grid {
                val minY = s.readUnsignedByte()
                val height = s.readUnsignedByte()
                val palSize = s.readUnsignedShort()
                val gPal = IntArray(palSize) { s.readUnsignedShort() }
                val rotPal = Array(4) { r -> IntArray(palSize) { rotStates[r][gPal[it]] } }
                val n = height * stride
                val bytes = if (palSize <= 256) ByteArray(n).also(s::readFully) else null
                val shorts = if (palSize > 256) ShortArray(n) { s.readUnsignedShort().toShort() } else null
                return Grid(minY, height, stride, rotPal, bytes, shorts)
            }
            val nDesigns = s.readUnsignedShort()
            val arr = arrayOfNulls<Grid>(Catalogue.designs.size / 3)
            repeat(nDesigns) {
                val id = s.readUnsignedShort()
                val g = readGrid()
                if (id in arr.indices) arr[id] = g
            }
            grids = arr

            val nFallback = s.readUnsignedShort()
            val map = HashMap<Int, Grid>(nFallback * 2)
            repeat(nFallback) {
                val key = s.readUnsignedShort()
                map[key] = readGrid()
            }
            byTile = map

            val nVarDesigns = s.readUnsignedShort()
            val vMap = HashMap<Int, Array<Grid>>(nVarDesigns * 2)
            repeat(nVarDesigns) {
                val id = s.readUnsignedShort()
                val cnt = s.readUnsignedByte()
                vMap[id] = Array(cnt) { readGrid() }
            }
            variants = vMap

            val nExt = s.readUnsignedShort()
            val eMap = HashMap<Int, Grid>(nExt * 2)
            repeat(nExt) {
                val id = s.readUnsignedShort()
                eMap[id] = readGrid(480)
            }
            entranceExt = eMap

            val nBiomes = s.readUnsignedShort()
            repeat(nBiomes) {
                s.readLong()
                s.readLong()
            }

            val nPuz = s.readUnsignedShort()
            val pMap = HashMap<Int, PuzPat>(nPuz * 2)
            repeat(nPuz) {
                val key = s.readInt()
                val cnt = s.readUnsignedShort()
                val pos = IntArray(cnt)
                val rs = Array(4) { IntArray(cnt) }
                for (k in 0 until cnt) {
                    pos[k] = s.readInt()
                    val gIdx = s.readUnsignedShort()
                    rs[0][k] = rotStates[0][gIdx]
                    rs[1][k] = rotStates[1][gIdx]
                    rs[2][k] = rotStates[2][gIdx]
                    rs[3][k] = rotStates[3][gIdx]
                }
                pMap[key] = PuzPat(pos, rs)
            }
            puzPats = pMap

            val nDoorEntries = s.readUnsignedShort()
            val ds = arrayOfNulls<IntArray>(Catalogue.doorKind.size * 2)
            repeat(nDoorEntries) {
                val idx = s.readUnsignedShort()
                val box = IntArray(810) {
                    val gIdx = s.readShort().toInt()
                    if (gIdx < 0) -1 else rotStates[0][gIdx]
                }
                if (idx in ds.indices) ds[idx] = box
            }
            doorStamps = ds

            val bossMap = HashMap<Long, Grid>()
            if (ver >= 6) {
                val nBoss = s.readUnsignedShort()
                repeat(nBoss) {
                    val ck = s.readLong()
                    bossMap[ck] = readGrid(256)
                }
            }
            bossChunks = bossMap
        }
        floorStateOf = IntArray(Catalogue.names.size) { n ->
            Block.getId(BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(Catalogue.names[n])).defaultBlockState())
        }
    }

    private fun gridFor(cell: Rooms.Cell): Grid? {
        if (cell.variant >= 0) {
            variants[cell.design]?.getOrNull(cell.variant)?.let { return it }
        }
        if (cell.design in grids.indices) grids[cell.design]?.let { return it }
        return byTile[(Catalogue.number(cell.kind) shl 4) or cell.tile]
    }

    // Picks the best variant for a multi-variant cell (e.g. Blood's 3 themes) directly on its first chunk.
    private fun pickVariants(cx: Int, cz: Int, sections: ByteArray, out: (Line) -> Unit) {
        if (variants.isEmpty()) return
        val wx0 = cx * 16; val wz0 = cz * 16
        val i0 = maxOf(0, Math.floorDiv(wx0 + 200, 32))
        val i1 = minOf(5, Math.floorDiv(wx0 + 15 + 200, 32))
        val j0 = maxOf(0, Math.floorDiv(wz0 + 200, 32))
        val j1 = minOf(5, Math.floorDiv(wz0 + 15 + 200, 32))
        for (i in i0..i1) for (j in j0..j1) {
            val cellIdx = i * 6 + j
            val cell = Rooms.cell(cellIdx) ?: continue
            if (cell.variant >= 0) continue
            val vs = variants[cell.design] ?: continue
            // Score each variant on this chunk slice using Rooms.Wire (runs once per Blood room per dungeon)
            Rooms.Wire.of(sections)
            val x0 = -200 + 32 * i; val z0 = -200 + 32 * j
            val lx0 = maxOf(wx0, x0) - x0; val lx1 = minOf(wx0 + 15, x0 + 30) - x0
            val lz0 = maxOf(wz0, z0) - z0; val lz1 = minOf(wz0 + 15, z0 + 30) - z0
            if (lx0 > lx1 || lz0 > lz1) continue
            val turn = cell.turn
            var bestV = 0; var bestMiss = Int.MAX_VALUE; var secondMiss = Int.MAX_VALUE
            for (v in vs.indices) {
                val g = vs[v]; val pal = g.rotPal[turn]
                val yMin = g.minY; val yMax = g.minY + g.height - 1
                var miss = 0
                outer@ for (lx in lx0..lx1) for (lz in lz0..lz1) {
                    val canX: Int; val canZ: Int
                    when (turn) {
                        0 -> { canX = lx; canZ = lz }
                        1 -> { canX = lz; canZ = 30 - lx }
                        2 -> { canX = 30 - lx; canZ = 30 - lz }
                        else -> { canX = 30 - lz; canZ = lx }
                    }
                    val p = (canZ shl 5) or canX
                    val gx = x0 + lx - wx0; val gz = z0 + lz - wz0
                    for (y in yMin..yMax) {
                        if (Rooms.Wire.at(gx, y, gz) != pal[g.at(y, p)]) {
                            if (++miss >= secondMiss) break@outer
                        }
                    }
                }
                if (miss < bestMiss) { secondMiss = bestMiss; bestMiss = miss; bestV = v }
                else if (miss < secondMiss) { secondMiss = miss }
            }
            if (bestMiss < secondMiss) {
                cell.variant = bestV
                out(RoomVariant(cellIdx, bestV))
            }
        }
    }

    // O(1) door binding: only inspects the 1-2 edges whose door box can fall inside chunk (cx, cz).
    private fun bindDoors(cx: Int, cz: Int) {
        hasDoorOv = false
        val wx0 = cx * 16; val wz0 = cz * 16
        val i0 = Math.floorDiv(wx0 + 200, 32)
        val j0 = Math.floorDiv(wz0 + 200, 32)
        val floorAt = Catalogue.floorAt
        for (i in maxOf(0, i0 - 1)..minOf(5, i0 + 1)) for (j in maxOf(0, j0 - 1)..minOf(5, j0 + 1)) for (side in 0..1) {
            if (side == 0 && j == 5 || side == 1 && i == 5) continue
            val ex = -200 + 32 * i + if (side == 0) 0 else 31
            val ez = -200 + 32 * j + if (side == 0) 31 else 30
            if ((ex + 15 * (1 - side)) shr 4 != cx || (ez - 15 * side) shr 4 != cz) continue
            val e = (i * 6 + j) * 2 + side
            val stamp = Rooms.doorStamp(e)
            if (stamp < 0) continue
            val box = doorStamps.getOrNull(stamp * 2 + side)
            val floor = Rooms.doorFloor(e)
            if (box == null && floor == null) continue
            if (!hasDoorOv) { doorOv.fill(-1); hasDoorOv = true }
            if (box != null) {
                for (y in 66..75) {
                    val yOff = (y - 66) shl 8
                    for (a in 11..19) for (d in -4..4) {
                        val st = box[((y - 66) * 9 + a - 11) * 9 + d + 4]
                        if (st < 0) continue
                        val wx = if (side == 0) ex + a else ex + d
                        val wz = if (side == 0) ez + d else ez - a
                        val lx = wx - wx0; val lz = wz - wz0
                        if (lx in 0..15 && lz in 0..15) doorOv[yOff or (lz shl 4) or lx] = st
                    }
                }
            }
            if (floor != null) {
                for (q in floor.indices) {
                    val y = floorAt[3 * q]
                    if (y !in 66..75) continue
                    val al = floorAt[3 * q + 1]
                    val ac = floorAt[3 * q + 2] - 4
                    val wx = if (side == 0) ex + al else ex + ac
                    val wz = if (side == 0) ez + ac else ez - al
                    val lx = wx - wx0; val lz = wz - wz0
                    val nameId = floor[q]
                    if (lx in 0..15 && lz in 0..15 && nameId in floorStateOf.indices) {
                        doorOv[((y - 66) shl 8) or (lz shl 4) or lx] = floorStateOf[nameId]
                    }
                }
            }
        }
    }

    // Populates puzOv / puzMask for any puzzle cell overlapped by chunk (cx, cz) whose patterns are known.
    private fun bindPuzzles(cx: Int, cz: Int): Long {
        if (puzMask != 0) { puzOv.clear(); puzMask = 0 }
        if (puzPats.isEmpty()) return 0L
        val wx0 = cx * 16; val wz0 = cz * 16
        val minY = Rooms.Wire.minY
        val i0 = maxOf(0, Math.floorDiv(wx0 + 200, 32))
        val i1 = minOf(5, Math.floorDiv(wx0 + 15 + 200, 32))
        val j0 = maxOf(0, Math.floorDiv(wz0 + 200, 32))
        val j1 = minOf(5, Math.floorDiv(wz0 + 15 + 200, 32))
        var pMinY = Int.MAX_VALUE; var pMaxY = Int.MIN_VALUE
        for (i in i0..i1) for (j in j0..j1) {
            val cell = Rooms.cell(i * 6 + j) ?: continue
            val pats = cell.patterns ?: continue
            val kindId = Catalogue.number(cell.kind)
            val turn = cell.turn
            val x0 = -200 + 32 * i; val z0 = -200 + 32 * j
            for (gIdx in pats.indices) {
                val pIdx = pats[gIdx]
                if (pIdx < 0) continue
                val pp = puzPats[(kindId shl 12) or (gIdx shl 6) or pIdx] ?: continue
                val stArr = pp.rotStates[turn]
                for (k in pp.pos.indices) {
                    val v = pp.pos[k]
                    val y = v ushr 10
                    val canX = v and 31; val canZ = (v ushr 5) and 31
                    val rx: Int; val rz: Int
                    when (turn) {
                        0 -> { rx = canX; rz = canZ }
                        1 -> { rx = 30 - canZ; rz = canX }
                        2 -> { rx = 30 - canX; rz = 30 - canZ }
                        else -> { rx = canZ; rz = 30 - canX }
                    }
                    val lx = x0 + rx - wx0; val lz = z0 + rz - wz0
                    if (lx !in 0..15 || lz !in 0..15) continue
                    val dy = y - minY
                    if (dy !in 0..255) continue
                    val pos16 = (dy shl 8) or (lz shl 4) or lx
                    puzOv.put(pos16, stArr[k])
                    puzMask = puzMask or (1 shl (dy ushr 4))
                    if (y < pMinY) pMinY = y
                    if (y > pMaxY) pMaxY = y
                }
            }
        }
        return if (puzMask == 0) 0L else (pMinY.toLong() shl 32) or (pMaxY.toLong() and 0xffffffffL)
    }

    // Returns true if chunk (cx, cz) overlaps the Entrance spawn-lobby extension (canZ in 31..44 outside the 6x6 grid).
    fun touchesEntrance(cx: Int, cz: Int): Boolean {
        val ec = Rooms.entranceCell
        if (ec < 0) return false
        val c = Rooms.cell(ec) ?: return false
        val ex0 = -200 + 32 * (ec / 6); val ez0 = -200 + 32 * (ec % 6)
        val wx0 = cx * 16; val wz0 = cz * 16
        // Entrance extension sticks out 14 blocks past one edge of (ex0..ex0+30, ez0..ez0+30)
        return wx0 + 15 >= ex0 - 15 && wx0 <= ex0 + 45 && wz0 + 15 >= ez0 - 15 && wz0 <= ez0 + 45
    }

    // Resolves all 256 columns of chunk (cx, cz) with zero heap allocations. Returns -1L if a cell has no grid.
    private fun bindColumns(cx: Int, cz: Int): Long {
        val wx0 = cx * 16
        val wz0 = cz * 16
        var chunkMinY = Int.MAX_VALUE
        var chunkMaxY = Int.MIN_VALUE
        val entIdx = Rooms.entranceCell
        val entCell = if (entIdx >= 0) Rooms.cell(entIdx) else null
        val entExt = if (entCell != null) entranceExt[entCell.design] else null
        val entX0 = if (entCell != null) -200 + 32 * (entIdx / 6) else 0
        val entZ0 = if (entCell != null) -200 + 32 * (entIdx % 6) else 0
        val boss = if (cx in -2..8 && cz in -2..9) bossChunks[chunkKey(cx, cz)] else null

        for (lz in 0 until 16) {
            val wz = wz0 + lz
            val j = Math.floorDiv(wz + 200, 32)
            val czLocal = wz + 200 - 32 * j
            val rowOff = lz shl 4
            for (lx in 0 until 16) {
                val col = rowOff or lx
                val wx = wx0 + lx
                val i = Math.floorDiv(wx + 200, 32)
                val cxLocal = wx + 200 - 32 * i

                val roomCell: Rooms.Cell? = when {
                    i in 0..5 && j in 0..5 && cxLocal <= 30 && czLocal <= 30 -> Rooms.cell(i * 6 + j)
                    cxLocal == 31 && czLocal <= 30 && i in 0..4 && j in 0..5 -> {
                        val a = Rooms.cell(i * 6 + j); val b = Rooms.cell((i + 1) * 6 + j)
                        if (a != null && b != null && a.match == b.match) a else null
                    }
                    czLocal == 31 && cxLocal <= 30 && i in 0..5 && j in 0..4 -> {
                        val a = Rooms.cell(i * 6 + j); val b = Rooms.cell(i * 6 + j + 1)
                        if (a != null && b != null && a.match == b.match) a else null
                    }
                    cxLocal == 31 && czLocal == 31 && i in 0..4 && j in 0..4 -> {
                        val a = Rooms.cell(i * 6 + j); val b = Rooms.cell((i + 1) * 6 + j)
                        val c = Rooms.cell(i * 6 + j + 1); val d = Rooms.cell((i + 1) * 6 + j + 1)
                        if (a != null && b != null && c != null && d != null && a.match == b.match && a.match == c.match && a.match == d.match) a else null
                    }
                    else -> null
                }

                if (roomCell == null) {
                    if (entExt != null && entCell != null) {
                        val ox = wx - entX0; val oz = wz - entZ0
                        val canX: Int; val canZ: Int
                        when (entCell.turn) {
                            0 -> { canX = ox; canZ = oz }
                            1 -> { canX = oz; canZ = 30 - ox }
                            2 -> { canX = 30 - ox; canZ = 30 - oz }
                            else -> { canX = 30 - oz; canZ = ox }
                        }
                        if (canX in 0..30 && (canZ == -1 || canZ in 31..44)) {
                            val zRow = if (canZ == -1) 0 else canZ - 30
                            colGrid[col] = entExt
                            colPal[col] = entExt.rotPal[entCell.turn]
                            colMinY[col] = entExt.minY
                            val yMax = entExt.minY + entExt.height - 1
                            colMaxY[col] = yMax
                            colCanon[col] = (zRow shl 5) or canX
                            if (entExt.minY < chunkMinY) chunkMinY = entExt.minY
                            if (yMax > chunkMaxY) chunkMaxY = yMax
                            continue
                        }
                    }
                    if (boss != null && (wx !in -200..-10 || wz !in -200..-10)) {
                        colGrid[col] = boss
                        colPal[col] = boss.rotPal[0]
                        colMinY[col] = boss.minY
                        val yMax = boss.minY + boss.height - 1
                        colMaxY[col] = yMax
                        colCanon[col] = col
                        if (boss.minY < chunkMinY) chunkMinY = boss.minY
                        if (yMax > chunkMaxY) chunkMaxY = yMax
                        continue
                    }
                    colGrid[col] = null
                    continue
                }
                val kind = roomCell.kind
                val turn = roomCell.turn
                val ox = wx - (-200 + 32 * roomCell.nwI)
                val oz = wz - (-200 + 32 * roomCell.nwJ)
                val canX: Int; val canZ: Int
                when (turn) {
                    0 -> { canX = ox; canZ = oz }
                    1 -> { canX = oz; canZ = kind.d - 1 - ox }
                    2 -> { canX = kind.w - 1 - ox; canZ = kind.d - 1 - oz }
                    else -> { canX = kind.w - 1 - oz; canZ = ox }
                }
                val tx = canX shr 5; val tz = canZ shr 5
                // Inline Kind.placed(turn, tx, tz) to avoid allocating Pair<Int, Int> 256 times per chunk.
                val mx = 32 * tx + 15; val mz = 32 * tz + 15
                val pi: Int; val pj: Int
                when (turn) {
                    0 -> { pi = mx / 32; pj = mz / 32 }
                    1 -> { pi = (kind.d - 1 - mz) / 32; pj = mx / 32 }
                    2 -> { pi = (kind.w - 1 - mx) / 32; pj = (kind.d - 1 - mz) / 32 }
                    else -> { pi = mz / 32; pj = (kind.w - 1 - mx) / 32 }
                }
                val oi = roomCell.nwI + pi; val oj = roomCell.nwJ + pj
                val owner = if (oi in 0..5 && oj in 0..5) Rooms.cell(oi * 6 + oj) else null
                val g = if (owner != null) gridFor(owner) else null
                if (g == null) {
                    Rooms.stats?.merge("chunks no grid", 1, Int::plus)
                    return -1L
                }
                colGrid[col] = g
                colPal[col] = g.rotPal[turn]
                colMinY[col] = g.minY
                val yMax = g.minY + g.height - 1
                colMaxY[col] = yMax
                colCanon[col] = ((canZ and 31) shl 5) or (canX and 31)
                if (g.minY < chunkMinY) chunkMinY = g.minY
                if (yMax > chunkMaxY) chunkMaxY = yMax
            }
        }
        bindDoors(cx, cz)
        if (hasDoorOv) {
            if (66 < chunkMinY) chunkMinY = 66
            if (75 > chunkMaxY) chunkMaxY = 75
        }
        val pRange = bindPuzzles(cx, cz)
        if (pRange != 0L) {
            val pMin = (pRange shr 32).toInt(); val pMax = pRange.toInt()
            if (pMin < chunkMinY) chunkMinY = pMin
            if (pMax > chunkMaxY) chunkMaxY = pMax
        }
        return (chunkMinY.toLong() shl 32) or (chunkMaxY.toLong() and 0xffffffffL)
    }

    private inline fun expectedOverlay(col: Int, y: Int, pos16: Int, ovMap: Int2IntOpenHashMap?, secPuz: Int2IntOpenHashMap?, doorHere: Boolean): Int {
        if (ovMap != null) {
            val k = ovMap.get(pos16)
            if (k >= 0) return k
        }
        if (secPuz != null) {
            val p = secPuz.get(pos16)
            if (p >= 0) return p
        }
        if (doorHere && y in 66..75) {
            val d = doorOv[((y - 66) shl 8) or col]
            if (d >= 0) return d
        }
        val g = colGrid[col]
        return if (g == null || y < colMinY[col] || y > colMaxY[col]) airId
        else colPal[col]!![g.at(y, colCanon[col])]
    }

    // Verifies a non-clear chunk (F7 boss arena chunk from bossChunks, or all-air void chunk) with exact 65,536-block
    // verification, lossless biome recording, and live edit overlay.
    fun verifyStatic(cx: Int, cz: Int, sections: ByteArray, out: (Line) -> Unit): Boolean {
        if (!enabled) return true
        load()
        val cKey = chunkKey(cx, cz)
        hasDoorOv = false
        if (puzMask != 0) { puzOv.clear(); puzMask = 0 }
        val boss = bossChunks[cKey]
        val chunkMinY: Int
        val chunkMaxY: Int
        if (boss == null) {
            colGrid.fill(null)
            chunkMinY = Int.MAX_VALUE
            chunkMaxY = Int.MIN_VALUE
        } else {
            val pal = boss.rotPal[0]
            val yMin = boss.minY
            val yMax = yMin + boss.height - 1
            for (col in 0 until 256) {
                colGrid[col] = boss
                colPal[col] = pal
                colMinY[col] = yMin
                colMaxY[col] = yMax
                colCanon[col] = col
            }
            chunkMinY = yMin
            chunkMaxY = yMax
        }
        return verifyBound(cx, cz, sections, chunkMinY, chunkMaxY, out)
    }

    // Verifies all 16 x 16 x (sections*16) blocks of chunk (cx, cz) against matched cell grids + variants + puzzles +
    // door stamps + live chunk overlay. Returns true if 0..MAX_DIFFS new blocks differ; false -> RawPacket.
    fun verify(cx: Int, cz: Int, sections: ByteArray, out: (Line) -> Unit): Boolean {
        if (!enabled) return true
        load()
        pickVariants(cx, cz, sections, out)
        val yRange = bindColumns(cx, cz)
        if (yRange == -1L) return false
        return verifyBound(cx, cz, sections, (yRange shr 32).toInt(), yRange.toInt(), out)
    }

    private fun verifyBound(cx: Int, cz: Int, sections: ByteArray, chunkMinY: Int, chunkMaxY: Int, out: (Line) -> Unit): Boolean {
        val cKey = chunkKey(cx, cz)
        val ov = known[cKey]
        val ovMask = ov?.secMask ?: 0

        val minY = Rooms.Wire.minY
        val stateBits = Rooms.Wire.stateBits
        val biomeBits = Rooms.Wire.biomeBits
        var pos = 0
        var s = 0
        var diffCount = 0
        var biomeLen = 0

        fun varint(): Int {
            var v = 0
            var k = 0
            while (true) {
                val c = sections[pos++].toInt()
                v = v or ((c and 127) shl k)
                if (c and 128 == 0) return v
                k += 7
            }
        }

        while (pos < sections.size) {
            val y0 = minY + (s shl 4)
            val y1 = y0 + 15
            val sBit = 1 shl s
            val secOv = if ((ovMask and sBit) != 0) ov!!.map else null
            val secPuz = if ((puzMask and sBit) != 0) puzOv else null
            val doorHere = hasDoorOv && y1 >= 66 && y0 <= 75
            val hasAnyOv = secOv != null || secPuz != null || doorHere
            pos += 4 // blockCount + fluidCount
            var n = sections[pos++].toInt() and 0xff
            if (n == 0) {
                val single = varint()
                if (!hasAnyOv && (y1 < chunkMinY || y0 > chunkMaxY)) {
                    if (single != airId) {
                        Rooms.stats?.merge("chunks overflow", 1, Int::plus)
                        return false
                    }
                } else {
                    val sOff = s shl 12
                    if (!hasAnyOv) {
                        for (i in 0 until 4096) {
                            val col = i and 255
                            val y = y0 + (i ushr 8)
                            val g = colGrid[col]
                            val exp = if (g == null || y < colMinY[col] || y > colMaxY[col]) airId
                                else colPal[col]!![g.at(y, colCanon[col])]
                            if (single != exp) {
                                if (diffCount >= MAX_DIFFS) {
                                    Rooms.stats?.merge("chunks overflow", 1, Int::plus)
                                    return false
                                }
                                diffs[diffCount * 2] = sOff or i
                                diffs[diffCount * 2 + 1] = single
                                diffCount++
                            }
                        }
                    } else {
                        for (i in 0 until 4096) {
                            val pos16 = sOff or i
                            val exp = expectedOverlay(i and 255, y0 + (i ushr 8), pos16, secOv, secPuz, doorHere)
                            if (single != exp) {
                                if (diffCount >= MAX_DIFFS) {
                                    Rooms.stats?.merge("chunks overflow", 1, Int::plus)
                                    return false
                                }
                                diffs[diffCount * 2] = pos16
                                diffs[diffCount * 2 + 1] = single
                                diffCount++
                            }
                        }
                    }
                }
            } else {
                val direct = n > 8
                if (!direct) {
                    if (n < 4) n = 4
                    val palLen = varint()
                    for (k in 0 until palLen) secPal[k] = varint()
                } else {
                    n = stateBits
                }
                val per = 64 / n
                val mask = (1L shl n) - 1L
                val numLongs = (4096 + per - 1) / per
                val sOff = s shl 12
                var i = 0
                if (!hasAnyOv) {
                    // Clean-section fast path (~85% of non-air sections): zero overlay lookups.
                    for (li in 0 until numLongs) {
                        var v = ((sections[pos].toLong() and 255) shl 56) or
                            ((sections[pos + 1].toLong() and 255) shl 48) or
                            ((sections[pos + 2].toLong() and 255) shl 40) or
                            ((sections[pos + 3].toLong() and 255) shl 32) or
                            ((sections[pos + 4].toLong() and 255) shl 24) or
                            ((sections[pos + 5].toLong() and 255) shl 16) or
                            ((sections[pos + 6].toLong() and 255) shl 8) or
                            (sections[pos + 7].toLong() and 255)
                        pos += 8
                        val end = minOf(i + per, 4096)
                        while (i < end) {
                            val e = (v and mask).toInt()
                            v = v ushr n
                            val got = if (direct) e else secPal[e]
                            val col = i and 255
                            val y = y0 + (i ushr 8)
                            val g = colGrid[col]
                            val exp = if (g == null || y < colMinY[col] || y > colMaxY[col]) airId
                                else colPal[col]!![g.at(y, colCanon[col])]
                            if (got != exp) {
                                if (diffCount >= MAX_DIFFS) {
                                    Rooms.stats?.merge("chunks overflow", 1, Int::plus)
                                    return false
                                }
                                diffs[diffCount * 2] = sOff or i
                                diffs[diffCount * 2 + 1] = got
                                diffCount++
                            }
                            i++
                        }
                    }
                } else {
                    for (li in 0 until numLongs) {
                        var v = ((sections[pos].toLong() and 255) shl 56) or
                            ((sections[pos + 1].toLong() and 255) shl 48) or
                            ((sections[pos + 2].toLong() and 255) shl 40) or
                            ((sections[pos + 3].toLong() and 255) shl 32) or
                            ((sections[pos + 4].toLong() and 255) shl 24) or
                            ((sections[pos + 5].toLong() and 255) shl 16) or
                            ((sections[pos + 6].toLong() and 255) shl 8) or
                            (sections[pos + 7].toLong() and 255)
                        pos += 8
                        val end = minOf(i + per, 4096)
                        while (i < end) {
                            val e = (v and mask).toInt()
                            v = v ushr n
                            val got = if (direct) e else secPal[e]
                            val pos16 = sOff or i
                            val exp = expectedOverlay(i and 255, y0 + (i ushr 8), pos16, secOv, secPuz, doorHere)
                            if (got != exp) {
                                if (diffCount >= MAX_DIFFS) {
                                    Rooms.stats?.merge("chunks overflow", 1, Int::plus)
                                    return false
                                }
                                diffs[diffCount * 2] = pos16
                                diffs[diffCount * 2 + 1] = got
                                diffCount++
                            }
                            i++
                        }
                    }
                }
            }
            val bStart = pos
            val m = sections[pos++].toInt() and 0xff
            when {
                m == 0 -> varint()
                m <= 3 -> {
                    val palLen = varint()
                    repeat(palLen) { varint() }
                    val per = 64 / m
                    pos += ((64 + per - 1) / per) * 8
                }
                else -> {
                    if (biomeBits <= 0) return false
                    val per = 64 / biomeBits
                    pos += ((64 + per - 1) / per) * 8
                }
            }
            val bSpan = pos - bStart
            if (biomeLen + bSpan > biomeBuf.size) {
                var cap = biomeBuf.size * 2
                while (cap < biomeLen + bSpan) cap *= 2
                biomeBuf = biomeBuf.copyOf(cap)
            }
            System.arraycopy(sections, bStart, biomeBuf, biomeLen, bSpan)
            biomeLen += bSpan
            s++
        }

        val probeKey = BiomeKey(biomeBuf, biomeLen)
        var bId = biomeDefIds[probeKey]
        if (bId == null) {
            val copy = biomeBuf.copyOf(biomeLen)
            bId = biomeDefIds.size
            biomeDefIds[BiomeKey(copy)] = bId
            out(RoomBiomedef(copy))
        }
        val prevBiome = lastChunkBiome[cKey]
        if (prevBiome == null) {
            lastChunkBiome[cKey] = bId
            if (bId != 0) out(RoomBiome(cx, cz, bId))
        } else if (prevBiome != bId) {
            lastChunkBiome[cKey] = bId
            out(RoomBiome(cx, cz, bId))
        }

        verified += cKey
        if (diffCount > 0) {
            val outArr = diffs.copyOf(diffCount * 2)
            val entry = known.getOrPut(cKey) { Overlay() }
            for (k in outArr.indices step 2) entry.put(outArr[k], outArr[k + 1])
            out(RoomDiff(cx, cz, outArr))
            Rooms.stats?.merge("chunks diff", 1, Int::plus)
            Rooms.stats?.merge("diff blocks", diffCount, Int::plus)
        } else {
            Rooms.stats?.merge("chunks exact", 1, Int::plus)
        }
        return true
    }

    // Reconstructs every block state of chunk (cx, cz) from matched cells + variants + puzzles + doors + boss/void + live overlay.
    fun reconstruct(cx: Int, cz: Int, numSections: Int): IntArray {
        load()
        val cKey = chunkKey(cx, cz)
        val inClear = cx in -13..-1 && cz in -13..-1
        if (!inClear && !touchesEntrance(cx, cz)) {
            hasDoorOv = false
            if (puzMask != 0) { puzOv.clear(); puzMask = 0 }
            val boss = bossChunks[cKey]
            if (boss == null) {
                colGrid.fill(null)
            } else {
                val pal = boss.rotPal[0]
                val yMin = boss.minY; val yMax = yMin + boss.height - 1
                for (col in 0 until 256) {
                    colGrid[col] = boss; colPal[col] = pal; colMinY[col] = yMin; colMaxY[col] = yMax; colCanon[col] = col
                }
            }
        } else {
            bindColumns(cx, cz)
        }
        val minY = Rooms.Wire.minY
        val ov = known[cKey]
        val out = IntArray(numSections * 4096) { airId }
        for (col in 0 until 256) {
            val g = colGrid[col]
            if (g != null) {
                val pal = colPal[col]!!
                val p = colCanon[col]
                val yEnd = minOf(colMaxY[col], minY + numSections * 16 - 1)
                for (y in maxOf(colMinY[col], minY)..yEnd) {
                    val s = (y - minY) ushr 4
                    val dy = (y - minY) and 15
                    out[(s shl 12) or (dy shl 8) or col] = pal[g.at(y, p)]
                }
            }
            if (hasDoorOv) {
                for (y in 66..75) {
                    val st = doorOv[((y - 66) shl 8) or col]
                    if (st >= 0 && y in minY until minY + numSections * 16) {
                        val s = (y - minY) ushr 4
                        val dy = (y - minY) and 15
                        out[(s shl 12) or (dy shl 8) or col] = st
                    }
                }
            }
        }
        if (puzMask != 0) {
            puzOv.int2IntEntrySet().fastForEach { e -> if (e.intKey in out.indices) out[e.intKey] = e.intValue }
        }
        if (ov != null) {
            ov.map.int2IntEntrySet().fastForEach { e -> if (e.intKey in out.indices) out[e.intKey] = e.intValue }
        }
        return out
    }
}
