package adm.line

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.level.block.Block
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

// Raw section-blocks event plus lossless block-change templating (static F7 boss/room/door patches,
// Storm pillar tick bursts, player block breaks, uniform cuboids/fills, and raw fallbacks).
class Blocks(val xyz: IntArray, val states: IntArray) : Event {
    class Reader {
        private class RoomInfo(val kind: Catalogue.Kind, val turn: Int, val nwI: Int, val nwJ: Int)
        private val cells = arrayOfNulls<RoomInfo>(36)

        fun reset() {
            cells.fill(null)
        }

        fun track(l: Line) {
            if (l is RoomPlaced) {
                val kind = Catalogue.kinds[l.room]
                val turn = l.turn
                val i = l.cell / 6
                val j = l.cell % 6
                val (oi, oj) = kind.placed(turn, kind.tiles[2 * l.tile], kind.tiles[2 * l.tile + 1])
                val nwI = i - oi
                val nwJ = j - oj
                val info = RoomInfo(kind, turn, nwI, nwJ)
                for (n in 0 until kind.tiles.size / 2) {
                    val (pi, pj) = kind.placed(turn, kind.tiles[2 * n], kind.tiles[2 * n + 1])
                    val ci = nwI + pi
                    val cj = nwJ + pj
                    if (ci in 0..5 && cj in 0..5) cells[ci * 6 + cj] = info
                }
            }
        }

        fun expand(l: Line, to: (Int, Int, Int, Int) -> Unit): Boolean {
            load()
            when (l) {
                is BlockBreak -> to(l.x, l.y, l.z, 0)
                is BlockSet -> to(l.x, l.y, l.z, l.state)
                is BlockSets -> {
                    val bx = l.sx shl 4; val by = l.sy shl 4; val bz = l.sz shl 4
                    val b = l.blocks
                    var k = 0
                    while (k < b.size) {
                        val p = b[k]
                        to(bx or (p and 15), by or (p ushr 8), bz or ((p ushr 4) and 15), b[k + 1])
                        k += 2
                    }
                }
                is BlockBox -> {
                    val bx = l.sx shl 4; val by = l.sy shl 4; val bz = l.sz shl 4
                    val v = l.bounds
                    val x0 = v and 15; val y0 = (v ushr 4) and 15; val z0 = (v ushr 8) and 15
                    val x1 = x0 + ((v ushr 12) and 15); val y1 = y0 + ((v ushr 16) and 15); val z1 = z0 + ((v ushr 20) and 15)
                    val st = l.state
                    for (ly in y0..y1) for (lz in z0..z1) for (lx in x0..x1) to(bx or lx, by or ly, bz or lz, st)
                }
                is BlockFill -> {
                    val off = l.offsets
                    if (off.isEmpty()) return true
                    val bx = l.sx shl 4; val by = l.sy shl 4; val bz = l.sz shl 4
                    val st = l.state
                    var p = off[0]
                    to(bx or (p and 15), by or (p ushr 8), bz or ((p ushr 4) and 15), st)
                    for (k in 1 until off.size) {
                        p += off[k] + 1
                        to(bx or (p and 15), by or (p ushr 8), bz or ((p ushr 4) and 15), st)
                    }
                }
                is BlockPatch -> {
                    val t = bossPatches[l.id]
                    val bx = t.sx shl 4; val by = t.sy shl 4; val bz = t.sz shl 4
                    val pos = t.pos; val st = t.states
                    for (k in pos.indices) {
                        val p = pos[k].toInt() and 0xffff
                        to(bx or (p and 15), by or (p ushr 8), bz or ((p ushr 4) and 15), st[k])
                    }
                }
                is RoomPatch -> {
                    val r = cells[l.cell] ?: error("room.patch for unknown cell ${l.cell}")
                    val t = roomPatches[l.id]
                    val kind = r.kind
                    val turn = r.turn
                    val baseX = -200 + 32 * r.nwI
                    val baseZ = -200 + 32 * r.nwJ
                    val st = t.rotStates[turn]
                    val cp = t.canPos
                    for (k in cp.indices) {
                        val v = cp[k]
                        val canX = v and 127
                        val canZ = (v ushr 7) and 127
                        val y = v ushr 14
                        val ox: Int; val oz: Int
                        when (turn) {
                            0 -> { ox = canX; oz = canZ }
                            1 -> { ox = kind.d - 1 - canZ; oz = canX }
                            2 -> { ox = kind.w - 1 - canX; oz = kind.d - 1 - canZ }
                            else -> { ox = canZ; oz = kind.w - 1 - canX }
                        }
                        to(baseX + ox, y, baseZ + oz, st[k])
                    }
                }
                is DoorPatch -> {
                    val t = doorPatches[l.id]
                    val cell = l.edge / 2
                    val i = cell / 6; val j = cell % 6; val side = l.edge and 1
                    val ex = -200 + 32 * i + (if (side == 0) 0 else 31)
                    val ez = -200 + 32 * j + (if (side == 0) 31 else 30)
                    val st = if (side == 0) t.rotStates0 else t.rotStates3
                    val cp = t.canPos
                    for (k in cp.indices) {
                        val v = cp[k]
                        val d = (v and 63) - 32
                        val a = ((v ushr 6) and 63) - 16
                        val y = v ushr 12
                        val wx = if (side == 0) ex + a else ex + d
                        val wz = if (side == 0) ez + d else ez - a
                        to(wx, y, wz, st[k])
                    }
                }
                is BossPillar -> {
                    val t = pillarTpls[l.id]
                    val x0 = PILLAR_X0[t.pillarIdx]
                    val z0 = PILLAR_Z0[t.pillarIdx]
                    val li = t.localIdx; val st = t.states
                    for (k in li.indices) {
                        val idx = li[k].toInt() and 0xffff
                        val dy = idx / 81
                        val rem = idx - dy * 81
                        val dz = rem / 9
                        val dx = rem - dz * 9
                        to(x0 + dx, PILLAR_Y_MIN + dy, z0 + dz, st[k])
                    }
                }
                else -> return false
            }
            return true
        }
    }

    companion object {
        var stats: HashMap<String, Int>? = null
        var enabled = true

        private const val PILLAR_Y_MIN = 160
        private const val PILLAR_Y_MAX = 199
        private val PILLAR_X0 = intArrayOf(42, 42, 96)
        private val PILLAR_Z0 = intArrayOf(37, 61, 61)

        private class BossTpl(val id: Int, val sx: Int, val sy: Int, val sz: Int, val pos: ShortArray, val states: IntArray)
        private class RoomTpl(val id: Int, val kindIdx: Int, val canPos: IntArray, val rotStates: Array<IntArray>)
        private class DoorTpl(val id: Int, val canPos: IntArray, val rotStates0: IntArray, val rotStates3: IntArray)
        private class PillarTpl(val id: Int, val pillarIdx: Int, val localIdx: ShortArray, val states: IntArray)

        private var loaded = false
        private var bossPatches = emptyArray<BossTpl>()
        private var roomPatches = emptyArray<RoomTpl>()
        private var doorPatches = emptyArray<DoorTpl>()
        private var pillarTpls = emptyArray<PillarTpl>()

        // Hash -> Tpl or Array<Tpl> for zero-allocation lookup on hit and miss.
        private val bossByHash = Int2ObjectOpenHashMap<Any>()
        private val roomByHash = Int2ObjectOpenHashMap<Any>()
        private val doorByHash = Int2ObjectOpenHashMap<Any>()
        private val pillarByHash = Int2ObjectOpenHashMap<Any>()

        private var unrotCache = Array(4) { IntArray(0) }
        private var rotCache = Array(4) { IntArray(0) }

        // Per-tick Storm pillar buffers (3 disjoint 9x40x9 boxes, localIdx = dy*81 + dz*9 + dx in 0..3239).
        private val pillarBuf = Array(3) { IntArray(40 * 81) { -1 } }
        private val pillarDirty = Array(3) { IntArray(40 * 81) }
        private val pillarCnt = IntArray(3)
        private val pillarStates = IntArray(40 * 81)
        private val pillarYCnt = IntArray(40)
        private val pillarKeepIdx = IntArray(40 * 81)
        private val pillarKeepSt = IntArray(40 * 81)
        private val pillarExtraIdx = IntArray(8)
        private val pillarSecPack = LongArray(40 * 81)

        // Reusable scratch buffers for sectionUpdate (single-threaded on client/encoder thread).
        private val tmpPack = LongArray(4096)
        private val tmpPos = IntArray(4096)
        private val tmpSt = IntArray(4096)
        private val tmpX = IntArray(4096)
        private val tmpY = IntArray(4096)
        private val tmpZ = IntArray(4096)
        private val tmpCanPos = IntArray(4096)
        private val tmpCanSt = IntArray(4096)

        @Suppress("UNCHECKED_CAST")
        private fun putBucket(map: Int2ObjectOpenHashMap<Any>, h: Int, v: Any) {
            val prev = map.get(h)
            if (prev == null) {
                map.put(h, v)
            } else if (prev is Array<*>) {
                val arr = (prev as Array<Any?>).copyOf(prev.size + 1)
                arr[prev.size] = v
                map.put(h, arr)
            } else {
                map.put(h, arrayOf(prev, v))
            }
        }

        fun warmUp() = load()

        private fun load() {
            if (loaded) return
            loaded = true
            val nStates = Block.BLOCK_STATE_REGISTRY.size()
            unrotCache = Array(4) { IntArray(nStates) { -1 } }
            rotCache = Array(4) { IntArray(nStates) { -1 } }

            val raw = Catalogue.res("patches.bin")
            DataInputStream(GZIPInputStream(ByteArrayInputStream(raw))).use { s ->
                val m0 = s.readUnsignedByte(); val m1 = s.readUnsignedByte(); val m2 = s.readUnsignedByte(); val m3 = s.readUnsignedByte()
                require(m0 == 'A'.code && m1 == 'D'.code && m2 == 'M'.code && m3 == 'P'.code) { "bad patches.bin magic" }
                val ver = s.readUnsignedByte()
                require(ver == 1) { "unsupported patches.bin version $ver" }

                val palLen = s.readUnsignedShort()
                val rotPal = Array(4) { IntArray(palLen) }
                for (k in 0 until palLen) {
                    val st = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, s.readUTF(), false).blockState
                    rotPal[0][k] = Block.getId(st)
                    rotPal[1][k] = Block.getId(Grids.hypixelRotate(st, 1))
                    rotPal[2][k] = Block.getId(Grids.hypixelRotate(st, 2))
                    rotPal[3][k] = Block.getId(Grids.hypixelRotate(st, 3))
                }

                val nBoss = s.readInt()
                bossPatches = Array(nBoss) { id ->
                    val sx = s.readShort().toInt()
                    val sy = s.readShort().toInt()
                    val sz = s.readShort().toInt()
                    val cnt = s.readUnsignedShort()
                    val pos = ShortArray(cnt)
                    val st = IntArray(cnt)
                    var h = (sx * 31 + sy) * 31 + sz
                    for (k in 0 until cnt) {
                        val p = s.readUnsignedShort()
                        val si = rotPal[0][s.readUnsignedShort()]
                        pos[k] = p.toShort()
                        st[k] = si
                        h = (h * 31 + p) * 31 + si
                    }
                    BossTpl(id, sx, sy, sz, pos, st).also { putBucket(bossByHash, h, it) }
                }

                val nRoom = s.readInt()
                roomPatches = Array(nRoom) { id ->
                    val kindIdx = s.readUnsignedShort()
                    val cnt = s.readUnsignedShort()
                    val canPos = IntArray(cnt)
                    val rs = Array(4) { IntArray(cnt) }
                    var h = kindIdx
                    for (k in 0 until cnt) {
                        val canX = s.readUnsignedByte()
                        val y = s.readUnsignedByte()
                        val canZ = s.readUnsignedByte()
                        val pIdx = s.readUnsignedShort()
                        val cp = (y shl 14) or (canZ shl 7) or canX
                        canPos[k] = cp
                        rs[0][k] = rotPal[0][pIdx]
                        rs[1][k] = rotPal[1][pIdx]
                        rs[2][k] = rotPal[2][pIdx]
                        rs[3][k] = rotPal[3][pIdx]
                        h = (h * 31 + cp) * 31 + rs[0][k]
                    }
                    RoomTpl(id, kindIdx, canPos, rs).also { putBucket(roomByHash, h, it) }
                }

                val nDoor = s.readInt()
                doorPatches = Array(nDoor) { id ->
                    val cnt = s.readUnsignedShort()
                    val canPos = IntArray(cnt)
                    val rs0 = IntArray(cnt)
                    val rs3 = IntArray(cnt)
                    var h = 1
                    for (k in 0 until cnt) {
                        val a = s.readByte().toInt()
                        val y = s.readUnsignedByte()
                        val d = s.readByte().toInt()
                        val pIdx = s.readUnsignedShort()
                        val cp = (y shl 12) or ((a + 16) shl 6) or (d + 32)
                        canPos[k] = cp
                        rs0[k] = rotPal[0][pIdx]
                        rs3[k] = rotPal[3][pIdx]
                        h = (h * 31 + cp) * 31 + rs0[k]
                    }
                    DoorTpl(id, canPos, rs0, rs3).also { putBucket(doorByHash, h, it) }
                }

                val nPillar = s.readInt()
                pillarTpls = Array(nPillar) { id ->
                    val pIdx = s.readUnsignedByte()
                    val cnt = s.readUnsignedShort()
                    val li = ShortArray(cnt)
                    val st = IntArray(cnt)
                    var h = pIdx
                    for (k in 0 until cnt) {
                        val idx = s.readUnsignedShort()
                        val si = rotPal[0][s.readUnsignedShort()]
                        li[k] = idx.toShort()
                        st[k] = si
                        h = (h * 31 + idx) * 31 + si
                    }
                    PillarTpl(id, pIdx, li, st).also { putBucket(pillarByHash, h, it) }
                }
            }
        }

        private fun unrotState(turn: Int, st: Int): Int {
            if (turn == 0 || st !in unrotCache[turn].indices) return st
            var v = unrotCache[turn][st]
            if (v < 0) {
                v = Block.getId(Grids.hypixelUnrotate(Block.stateById(st), turn))
                unrotCache[turn][st] = v
            }
            return v
        }

        private fun rotState(turn: Int, st: Int): Int {
            if (turn == 0 || st !in rotCache[turn].indices) return st
            var v = rotCache[turn][st]
            if (v < 0) {
                v = Block.getId(Grids.hypixelRotate(Block.stateById(st), turn))
                rotCache[turn][st] = v
            }
            return v
        }

        private fun pillarIndex(x: Int, y: Int, z: Int): Int {
            if (y !in PILLAR_Y_MIN..PILLAR_Y_MAX) return -1
            if (x in 42..50) {
                if (z in 37..45) return 0
                if (z in 61..69) return 1
            } else if (x in 96..104 && z in 61..69) {
                return 2
            }
            return -1
        }

        private fun inClearGrid(x: Int, z: Int) = x in -200..-10 && z in -200..-10

        private fun doorEdgeAt(wx: Int, wy: Int, wz: Int): Int {
            if (wy !in 66..78 || wx !in -200..-10 || wz !in -200..-10) return -1
            val i = Math.floorDiv(wx + 200, 32)
            val lx = wx + 200 - 32 * i
            if (i in 0..5 && lx in 10..20) {
                val j = Math.floorDiv(wz + 169 + 4, 32)
                if (j in 0..4) {
                    val d = wz - (-169 + 32 * j)
                    if (d in -4..4) return (i * 6 + j) * 2
                }
            }
            val j = Math.floorDiv(wz + 200, 32)
            val a = (-200 + 32 * j + 30) - wz
            if (j in 0..5 && a in 10..20) {
                val ei = Math.floorDiv(wx + 169 + 4, 32)
                if (ei in 0..4) {
                    val d = wx - (-169 + 32 * ei)
                    if (d in -4..4) return (ei * 6 + j) * 2 + 1
                }
            }
            return -1
        }

        private fun roomCellAt(wx: Int, wz: Int): Int {
            val i = Math.floorDiv(wx + 200, 32)
            val j = Math.floorDiv(wz + 200, 32)
            val cxLocal = wx + 200 - 32 * i
            val czLocal = wz + 200 - 32 * j
            return when {
                i in 0..5 && j in 0..5 && cxLocal <= 30 && czLocal <= 30 -> {
                    val idx = i * 6 + j
                    if (Rooms.cell(idx) != null) idx else -1
                }
                cxLocal == 31 && czLocal <= 30 && i in 0..4 && j in 0..5 -> {
                    val idx = i * 6 + j
                    val a = Rooms.cell(idx); val b = Rooms.cell((i + 1) * 6 + j)
                    if (a != null && b != null && a.match == b.match) idx else -1
                }
                czLocal == 31 && cxLocal <= 30 && i in 0..5 && j in 0..4 -> {
                    val idx = i * 6 + j
                    val a = Rooms.cell(idx); val b = Rooms.cell(i * 6 + j + 1)
                    if (a != null && b != null && a.match == b.match) idx else -1
                }
                cxLocal == 31 && czLocal == 31 && i in 0..4 && j in 0..4 -> {
                    val idx = i * 6 + j
                    val a = Rooms.cell(idx); val b = Rooms.cell((i + 1) * 6 + j)
                    val c = Rooms.cell(i * 6 + j + 1); val d = Rooms.cell((i + 1) * 6 + j + 1)
                    if (a != null && b != null && c != null && d != null && a.match == b.match && a.match == c.match && a.match == d.match) idx else -1
                }
                else -> -1
            }
        }

        private fun emit(line: Line, out: (Line) -> Unit) {
            out(line)
            val st = stats ?: return
            val b = Log.bytes
            st.merge("blocks: bytes", b, Int::plus)
            st.merge("blocks: bytes ${line.formName}", b, Int::plus)
            st.merge("blocks: lines ${line.formName}", 1, Int::plus)
        }

        fun reset() {
            for (p in 0..2) {
                val buf = pillarBuf[p]
                val dirty = pillarDirty[p]
                for (k in 0 until pillarCnt[p]) buf[dirty[k]] = -1
                pillarCnt[p] = 0
            }
        }

        fun away(out: (Line) -> Unit) {
            if (Rooms.on) flushTick(out) else reset()
        }

        fun blockUpdate(x: Int, y: Int, z: Int, state: Int, out: (Line) -> Unit) {
            Grids.blockChanged(x, y, z, state)
            if (!enabled) {
                emit(BlockSet(x, y, z, state), out)
                return
            }
            val pi = pillarIndex(x, y, z)
            if (pi >= 0) {
                val idx = (y - PILLAR_Y_MIN) * 81 + (z - PILLAR_Z0[pi]) * 9 + (x - PILLAR_X0[pi])
                val buf = pillarBuf[pi]
                if (buf[idx] < 0) pillarDirty[pi][pillarCnt[pi]++] = idx
                buf[idx] = state
                return
            }
            emit(if (state == 0) BlockBreak(x, y, z) else BlockSet(x, y, z, state), out)
        }

        private fun findPillar(p: Int, idxArr: IntArray, stArr: IntArray, n: Int): PillarTpl? {
            var h = p
            for (k in 0 until n) h = (h * 31 + idxArr[k]) * 31 + stArr[k]
            val hit = pillarByHash.get(h) ?: return null
            fun eq(t: PillarTpl): Boolean {
                if (t.pillarIdx != p || t.localIdx.size != n) return false
                for (k in 0 until n) {
                    if ((t.localIdx[k].toInt() and 0xffff) != idxArr[k] || t.states[k] != stArr[k]) return false
                }
                return true
            }
            if (hit is PillarTpl) return if (eq(hit)) hit else null
            val arr = hit as Array<*>
            for (e in arr) {
                val t = e as PillarTpl
                if (eq(t)) return t
            }
            return null
        }

        private fun flushPillar(p: Int, out: (Line) -> Unit) {
            val n = pillarCnt[p]
            if (n == 0) return
            load()
            val dirty = pillarDirty[p]
            dirty.sort(0, n)
            val buf = pillarBuf[p]
            for (k in 0 until n) {
                val idx = dirty[k]
                pillarStates[k] = buf[idx]
                buf[idx] = -1
            }
            pillarCnt[p] = 0

            val exact = findPillar(p, dirty, pillarStates, n)
            if (exact != null) {
                emit(BossPillar(exact.id), out)
                return
            }

            // Partial-match rescue: 1..4 extra player breaks (state == 0) on sparse y-layers inside the pillar box.
            if (n >= 20) {
                pillarYCnt.fill(0)
                for (k in 0 until n) pillarYCnt[dirty[k] / 81]++
                var extra = 0
                var keep = 0
                for (k in 0 until n) {
                    val idx = dirty[k]
                    val st = pillarStates[k]
                    if (st == 0 && pillarYCnt[idx / 81] <= 2 && extra < 4) {
                        pillarExtraIdx[extra++] = idx
                    } else {
                        pillarKeepIdx[keep] = idx
                        pillarKeepSt[keep] = st
                        keep++
                    }
                }
                if (extra in 1..4 && keep >= 16) {
                    val partial = findPillar(p, pillarKeepIdx, pillarKeepSt, keep)
                    if (partial != null) {
                        emit(BossPillar(partial.id), out)
                        val x0 = PILLAR_X0[p]; val z0 = PILLAR_Z0[p]
                        for (k in 0 until extra) {
                            val idx = pillarExtraIdx[k]
                            val dy = idx / 81; val rem = idx - dy * 81; val dz = rem / 9; val dx = rem - dz * 9
                            emit(BlockBreak(x0 + dx, PILLAR_Y_MIN + dy, z0 + dz), out)
                        }
                        return
                    }
                }
            }

            val x0 = PILLAR_X0[p]; val z0 = PILLAR_Z0[p]
            if (n == 1) {
                val idx = dirty[0]
                val dy = idx / 81; val rem = idx - dy * 81; val dz = rem / 9; val dx = rem - dz * 9
                val st = pillarStates[0]
                emit(if (st == 0) BlockBreak(x0 + dx, PILLAR_Y_MIN + dy, z0 + dz) else BlockSet(x0 + dx, PILLAR_Y_MIN + dy, z0 + dz, st), out)
                return
            }
            for (k in 0 until n) {
                val idx = dirty[k]
                val dy = idx / 81; val rem = idx - dy * 81; val dz = rem / 9; val dx = rem - dz * 9
                val x = x0 + dx; val y = PILLAR_Y_MIN + dy; val z = z0 + dz
                val secIdx = (((y shr 4) - 10) shl 6) or (((z shr 4) - 2) shl 3) or ((x shr 4) - 2)
                val lpos = ((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)
                pillarSecPack[k] = (secIdx.toLong() shl 32) or (lpos.toLong() shl 20) or (pillarStates[k].toLong() and 0xfffffL)
            }
            pillarSecPack.sort(0, n)
            var start = 0
            while (start < n) {
                val secIdx = (pillarSecPack[start] ushr 32).toInt()
                var end = start + 1
                while (end < n && (pillarSecPack[end] ushr 32).toInt() == secIdx) end++
                val sx = (secIdx and 7) + 2
                val sz = ((secIdx ushr 3) and 7) + 2
                val sy = (secIdx ushr 6) + 10
                val cnt = end - start
                if (cnt == 1) {
                    val v = pillarSecPack[start]
                    val lpos = ((v ushr 20) and 0xfffL).toInt()
                    val st = (v and 0xfffffL).toInt()
                    val x = (sx shl 4) or (lpos and 15)
                    val y = (sy shl 4) or (lpos ushr 8)
                    val z = (sz shl 4) or ((lpos ushr 4) and 15)
                    emit(if (st == 0) BlockBreak(x, y, z) else BlockSet(x, y, z, st), out)
                } else {
                    val st0 = (pillarSecPack[start] and 0xfffffL).toInt()
                    var uniform = true
                    for (k in start + 1 until end) {
                        if ((pillarSecPack[k] and 0xfffffL).toInt() != st0) { uniform = false; break }
                    }
                    if (uniform) {
                        var minX = 15; var maxX = 0; var minY = 15; var maxY = 0; var minZ = 15; var maxZ = 0
                        for (k in start until end) {
                            val lpos = ((pillarSecPack[k] ushr 20) and 0xfffL).toInt()
                            val lx = lpos and 15; val lz = (lpos ushr 4) and 15; val ly = lpos ushr 8
                            if (lx < minX) minX = lx; if (lx > maxX) maxX = lx
                            if (ly < minY) minY = ly; if (ly > maxY) maxY = ly
                            if (lz < minZ) minZ = lz; if (lz > maxZ) maxZ = lz
                        }
                        val dx = maxX - minX + 1; val dy = maxY - minY + 1; val dz = maxZ - minZ + 1
                        if (cnt == dx * dy * dz) {
                            val bounds = minX or (minY shl 4) or (minZ shl 8) or ((dx - 1) shl 12) or ((dy - 1) shl 16) or ((dz - 1) shl 20)
                            emit(BlockBox(sx, sy, sz, st0, bounds), out)
                        } else {
                            val offsets = IntArray(cnt)
                            var prev = ((pillarSecPack[start] ushr 20) and 0xfffL).toInt()
                            offsets[0] = prev
                            for (k in 1 until cnt) {
                                val cur = ((pillarSecPack[start + k] ushr 20) and 0xfffL).toInt()
                                offsets[k] = cur - prev - 1
                                prev = cur
                            }
                            emit(BlockFill(sx, sy, sz, st0, offsets), out)
                        }
                    } else {
                        val flat = IntArray(cnt * 2)
                        for (k in 0 until cnt) {
                            val v = pillarSecPack[start + k]
                            flat[2 * k] = ((v ushr 20) and 0xfffL).toInt()
                            flat[2 * k + 1] = (v and 0xfffffL).toInt()
                        }
                        emit(BlockSets(sx, sy, sz, flat), out)
                    }
                }
                start = end
            }
        }

        fun flushTick(out: (Line) -> Unit) {
            for (p in 0..2) if (pillarCnt[p] > 0) flushPillar(p, out)
        }

        private fun findBoss(sx: Int, sy: Int, sz: Int, n: Int): BossTpl? {
            var h = (sx * 31 + sy) * 31 + sz
            for (k in 0 until n) h = (h * 31 + tmpPos[k]) * 31 + tmpSt[k]
            val hit = bossByHash.get(h) ?: return null
            fun eq(t: BossTpl): Boolean {
                if (t.sx != sx || t.sy != sy || t.sz != sz || t.pos.size != n) return false
                for (k in 0 until n) {
                    if ((t.pos[k].toInt() and 0xffff) != tmpPos[k] || t.states[k] != tmpSt[k]) return false
                }
                return true
            }
            if (hit is BossTpl) return if (eq(hit)) hit else null
            val arr = hit as Array<*>
            for (e in arr) {
                val t = e as BossTpl
                if (eq(t)) return t
            }
            return null
        }

        private fun findDoor(side: Int, n: Int): DoorTpl? {
            var h = 1
            for (k in 0 until n) h = (h * 31 + tmpCanPos[k]) * 31 + tmpCanSt[k]
            val hit = doorByHash.get(h) ?: return null
            fun eq(t: DoorTpl): Boolean {
                if (t.canPos.size != n) return false
                val rs0 = t.rotStates0
                val rsSide = if (side == 0) t.rotStates0 else t.rotStates3
                val turn = if (side == 0) 0 else 3
                for (k in 0 until n) {
                    if (t.canPos[k] != tmpCanPos[k] || rs0[k] != tmpCanSt[k]) return false
                    if (turn != 0 && rsSide[k] != rotState(turn, rs0[k])) return false
                }
                return true
            }
            if (hit is DoorTpl) return if (eq(hit)) hit else null
            val arr = hit as Array<*>
            for (e in arr) {
                val t = e as DoorTpl
                if (eq(t)) return t
            }
            return null
        }

        private fun findRoom(kindIdx: Int, turn: Int, n: Int): RoomTpl? {
            var h = kindIdx
            for (k in 0 until n) h = (h * 31 + tmpCanPos[k]) * 31 + tmpCanSt[k]
            val hit = roomByHash.get(h) ?: return null
            fun eq(t: RoomTpl): Boolean {
                if (t.kindIdx != kindIdx || t.canPos.size != n) return false
                val rs0 = t.rotStates[0]
                val rsT = t.rotStates[turn]
                for (k in 0 until n) {
                    if (t.canPos[k] != tmpCanPos[k] || rs0[k] != tmpCanSt[k]) return false
                    if (turn != 0 && rsT[k] != rotState(turn, rs0[k])) return false
                }
                return true
            }
            if (hit is RoomTpl) return if (eq(hit)) hit else null
            val arr = hit as Array<*>
            for (e in arr) {
                val t = e as RoomTpl
                if (eq(t)) return t
            }
            return null
        }

        fun sectionUpdate(p: ClientboundSectionBlocksUpdatePacket, out: (Line) -> Unit) {
            load()
            var n = 0
            var sx = 0; var sy = 0; var sz = 0
            var touchMask = 0
            p.runUpdates { b, s ->
                val x = b.x; val y = b.y; val z = b.z
                val st = Values.state(s)
                Grids.blockChanged(x, y, z, st)
                if (n == 0) { sx = x shr 4; sy = y shr 4; sz = z shr 4 }
                val lpos = ((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)
                tmpPack[n] = (lpos.toLong() shl 40) or (n.toLong() shl 20) or (st.toLong() and 0xfffffL)
                n++
                val pi = pillarIndex(x, y, z)
                if (pi >= 0 && pillarCnt[pi] > 0) touchMask = touchMask or (1 shl pi)
            }
            if (n == 0) return

            // Preserve exact within-tick overwrite ordering if a SectionBlocksUpdate overlaps a buffered pillar.
            if (touchMask != 0) {
                for (pi in 0..2) if ((touchMask and (1 shl pi)) != 0) flushPillar(pi, out)
            }

            tmpPack.sort(0, n)
            var m = 0
            for (k in 0 until n) {
                val v = tmpPack[k]
                val lpos = (v ushr 40).toInt()
                val st = (v and 0xfffffL).toInt()
                if (m > 0 && tmpPos[m - 1] == lpos) {
                    tmpSt[m - 1] = st
                } else {
                    tmpPos[m] = lpos
                    tmpSt[m] = st
                    tmpX[m] = (sx shl 4) or (lpos and 15)
                    tmpY[m] = (sy shl 4) or (lpos ushr 8)
                    tmpZ[m] = (sz shl 4) or ((lpos ushr 4) and 15)
                    m++
                }
            }

            if (!enabled) {
                val flat = IntArray(m * 2)
                for (k in 0 until m) { flat[2 * k] = tmpPos[k]; flat[2 * k + 1] = tmpSt[k] }
                emit(BlockSets(sx, sy, sz, flat), out)
                return
            }

            // 1. F7 boss static patch (outside clear grid, or any matching boss patch)
            var allClear = true
            for (k in 0 until m) {
                if (!inClearGrid(tmpX[k], tmpZ[k])) { allClear = false; break }
            }
            if (!allClear) {
                findBoss(sx, sy, sz, m)?.let {
                    emit(BlockPatch(it.id), out)
                    return
                }
            } else {
                // 2. Clear door static patch
                val e0 = doorEdgeAt(tmpX[0], tmpY[0], tmpZ[0])
                if (e0 >= 0 && Rooms.doorStamp(e0) >= 0) {
                    var allSameDoor = true
                    for (k in 1 until m) {
                        if (doorEdgeAt(tmpX[k], tmpY[k], tmpZ[k]) != e0) { allSameDoor = false; break }
                    }
                    if (allSameDoor) {
                        val cell = e0 / 2
                        val i = cell / 6; val j = cell % 6; val side = e0 and 1
                        val ex = -200 + 32 * i + (if (side == 0) 0 else 31)
                        val ez = -200 + 32 * j + (if (side == 0) 31 else 30)
                        val turn = if (side == 0) 0 else 3
                        var rotOk = true
                        for (k in 0 until m) {
                            val st = tmpSt[k]
                            val u = unrotState(turn, st)
                            if (rotState(turn, u) != st) { rotOk = false; break }
                            val a = if (side == 0) tmpX[k] - ex else ez - tmpZ[k]
                            val d = if (side == 0) tmpZ[k] - ez else tmpX[k] - ex
                            val cpos = (tmpY[k] shl 12) or ((a + 16) shl 6) or (d + 32)
                            tmpPack[k] = (cpos.toLong() shl 24) or (u.toLong() and 0xffffffL)
                        }
                        if (rotOk) {
                            tmpPack.sort(0, m)
                            for (k in 0 until m) {
                                tmpCanPos[k] = (tmpPack[k] ushr 24).toInt()
                                tmpCanSt[k] = (tmpPack[k] and 0xffffffL).toInt()
                            }
                            findDoor(side, m)?.let {
                                emit(DoorPatch(e0, it.id), out)
                                return
                            }
                        }
                    }
                }

                // 3. Clear room static patch
                val c0 = roomCellAt(tmpX[0], tmpZ[0])
                if (c0 >= 0) {
                    val cell0 = Rooms.cell(c0)!!
                    val match0 = cell0.match
                    var allSameRoom = tmpY[0] in 0..255
                    if (allSameRoom) {
                        for (k in 1 until m) {
                            val ck = roomCellAt(tmpX[k], tmpZ[k])
                            if (ck < 0 || Rooms.cell(ck)!!.match != match0 || tmpY[k] !in 0..255) { allSameRoom = false; break }
                        }
                    }
                    if (allSameRoom) {
                        val kind = cell0.kind
                        val kindIdx = Catalogue.number(kind)
                        val turn = cell0.turn
                        val baseX = -200 + 32 * cell0.nwI
                        val baseZ = -200 + 32 * cell0.nwJ
                        var rotOk = true
                        for (k in 0 until m) {
                            val st = tmpSt[k]
                            val u = unrotState(turn, st)
                            if (rotState(turn, u) != st) { rotOk = false; break }
                            val ox = tmpX[k] - baseX
                            val oz = tmpZ[k] - baseZ
                            val canX: Int; val canZ: Int
                            when (turn) {
                                0 -> { canX = ox; canZ = oz }
                                1 -> { canX = oz; canZ = kind.d - 1 - ox }
                                2 -> { canX = kind.w - 1 - ox; canZ = kind.d - 1 - oz }
                                else -> { canX = kind.w - 1 - oz; canZ = ox }
                            }
                            if (canX !in 0..127 || canZ !in 0..127) { rotOk = false; break }
                            val cpos = (tmpY[k] shl 14) or (canZ shl 7) or canX
                            tmpPack[k] = (cpos.toLong() shl 24) or (u.toLong() and 0xffffffL)
                        }
                        if (rotOk) {
                            tmpPack.sort(0, m)
                            for (k in 0 until m) {
                                tmpCanPos[k] = (tmpPack[k] ushr 24).toInt()
                                tmpCanSt[k] = (tmpPack[k] and 0xffffffL).toInt()
                            }
                            findRoom(kindIdx, turn, m)?.let {
                                emit(RoomPatch(c0, it.id), out)
                                return
                            }
                        }
                    }
                }
            }

            // 4. Uniform single-state cuboid (block.box) or non-box delta-coded fill (block.fill)
            val st0 = tmpSt[0]
            var uniform = true
            for (k in 1 until m) {
                if (tmpSt[k] != st0) { uniform = false; break }
            }
            if (uniform) {
                var minX = 15; var maxX = 0; var minY = 15; var maxY = 0; var minZ = 15; var maxZ = 0
                for (k in 0 until m) {
                    val lpos = tmpPos[k]
                    val lx = lpos and 15; val lz = (lpos ushr 4) and 15; val ly = lpos ushr 8
                    if (lx < minX) minX = lx; if (lx > maxX) maxX = lx
                    if (ly < minY) minY = ly; if (ly > maxY) maxY = ly
                    if (lz < minZ) minZ = lz; if (lz > maxZ) maxZ = lz
                }
                val dx = maxX - minX + 1; val dy = maxY - minY + 1; val dz = maxZ - minZ + 1
                if (m == dx * dy * dz) {
                    val bounds = minX or (minY shl 4) or (minZ shl 8) or ((dx - 1) shl 12) or ((dy - 1) shl 16) or ((dz - 1) shl 20)
                    emit(BlockBox(sx, sy, sz, st0, bounds), out)
                } else {
                    val offsets = IntArray(m)
                    offsets[0] = tmpPos[0]
                    for (k in 1 until m) offsets[k] = tmpPos[k] - tmpPos[k - 1] - 1
                    emit(BlockFill(sx, sy, sz, st0, offsets), out)
                }
                return
            }

            // 5. Minimal raw fallback
            val flat = IntArray(m * 2)
            for (k in 0 until m) {
                flat[2 * k] = tmpPos[k]
                flat[2 * k + 1] = tmpSt[k]
            }
            emit(BlockSets(sx, sy, sz, flat), out)
        }
    }
}
