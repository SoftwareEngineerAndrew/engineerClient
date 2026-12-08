package com.engineerclient.pov

import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.dungeonpack.pack.rooms.RoomVolume
import com.engineerclient.dungeonpack.rooms.BlockStates
import com.engineerclient.p3sim.Arena
import com.mojang.blaze3d.vertex.*
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.model.geom.builders.UVPair
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.client.resources.model.geometry.BakedQuad
import net.minecraft.core.*
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.PalettedContainer
import java.nio.*
import java.nio.file.Files
import java.util.*
import java.util.concurrent.*

object BlockMesh {
    class Mesh(val res: PiecePool.Resident, val ox: Int, val oz: Int) { val buffer get() = res.buffer; val first get() = res.first; val counts get() = res.counts }

    private const val BUNDLE_FORMAT = 2; const val ARENA = "arena"
    private const val DIRTY_DELAY_MS = 50L; private const val LOAD_BUDGET_NS = 3_000_000L; private const val IN_FLIGHT = 32
    private val DX = intArrayOf(0, 0, 0, 0, -1, 1); private val DY = intArrayOf(-1, 1, 0, 0, 0, 0); private val DZ = intArrayOf(0, 0, -1, 1, 0, 0)
    private val MID = intArrayOf(0); private val LOW = intArrayOf(0, -1); private val HIGH = intArrayOf(0, 1); private val NEAR_ROOMS = intArrayOf(0, -2, 2); private val DIRS = Direction.entries.toTypedArray()

    private val world = HashMap<Long, Mesh?>(); private val roomOwn = HashMap<String, Mesh?>()
    private val touchedRoom = HashSet<String>(); private val touchedRooms = HashSet<String>(); private val touchedArena = HashSet<Long>()
    private val dirtyAt = ConcurrentHashMap<Long, Long>(); private val dirtyRoom = HashMap<String, Long>()
    private val chunkOnly = ConcurrentHashMap.newKeySet<Long>(); private val builtFrom = HashMap<Long, Int>()
    private val grids = ConcurrentHashMap<String, PieceGrid>(); private val sectionCopies = HashMap<Long, PalettedContainer<BlockState>?>()
    private val builder = Executors.newFixedThreadPool(2) { r -> Thread(r, "pose pov build").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val meshers = ThreadLocal.withInitial { Mesher() }; private val packQuads = ThreadLocal.withInitial { CompactMesh.Quads(1024) }
    private val built = ConcurrentLinkedQueue<Built>(); private val worldPending = HashMap<Long, Int>(); private val ownPending = HashMap<String, Int>()
    private val bundlesPending = HashSet<String>(); private val bundlesFailed = HashSet<String>(); private val stale = HashSet<Long>(); private val staleOwn = HashSet<String>()

    private var ownMost = 0; var changes = 0L; private set; val mostIndices: Int get() = maxOf(ownMost, PiecePool.mostIndices)
    private var nearDone: List<Long>? = null; private var allDone = false; private var prebuiltAt = 0L
    private var building = 0; private var tokens = 0; private var pumpStart = 0L; private var pumpBudget = 0L
    @Volatile private var worldKeys: LongArray? = null; var prepared = false; private set

    private class Built(val world: Long, val own: String?, val bundle: String?, val token: Int, val packed: CompactMesh.Packed?, val bytes: ByteArray?, val ox: Int, val oz: Int, val hash: Int = 0, val unchanged: Boolean = false)

    private fun mc() = Minecraft.getInstance()
    private fun inArena(sx: Int, sz: Int) = sx in KnownWorld.ARENA_SX && sz in KnownWorld.ARENA_SZ && KnownWorld.bossFloor()
    fun cluster(sectionKey: Long) = SectionPos.asLong(SectionPos.x(sectionKey) shr 1, SectionPos.y(sectionKey) shr 1, SectionPos.z(sectionKey) shr 1)
    fun grid(r: KnownWorld.Room): PieceGrid = r.inst.design.let { d -> grids.getOrPut(d.id) { PieceGrid(d.w, d.d, d.y0, d.h) } }
    fun bundleNames(r: KnownWorld.Room) = r.variant?.let { arrayOf(r.inst.design.id, "${r.inst.design.id}@$it") } ?: arrayOf(r.inst.design.id)
    private fun edge(v: Int) = when (v and 15) { 0 -> LOW; 15 -> HIGH; else -> MID }
    fun roomChanged() { changes++ }
    private fun overBudget() = System.nanoTime() - pumpStart > pumpBudget

    fun pieceBox(r: KnownWorld.Room, g: PieceGrid, lx: Int, ly: Int, lz: Int, out: IntArray) {
        val a0 = lx shl 4; val a1 = minOf(a0 + 15, g.w - 1); val b0 = lz shl 4; val b1 = minOf(b0 + 15, g.d - 1)
        out[1] = maxOf(ly shl 4, g.y0); out[4] = minOf((ly shl 4) + 15, g.y0 + g.h - 1); val w = g.w; val d = g.d
        when (r.p.rot) {
            Rot.SOUTH -> { out[0] = a0; out[3] = a1; out[2] = b0; out[5] = b1 }
            Rot.NORTH -> { out[0] = w - 1 - a1; out[3] = w - 1 - a0; out[2] = d - 1 - b1; out[5] = d - 1 - b0 }
            Rot.WEST -> { out[0] = d - 1 - b1; out[3] = d - 1 - b0; out[2] = a0; out[5] = a1 }
            Rot.EAST -> { out[0] = b0; out[3] = b1; out[2] = w - 1 - a1; out[5] = w - 1 - a0 }
        }
    }

    fun dirty(x: Int, y: Int, z: Int) {
        val now = System.currentTimeMillis(); val sx = x shr 4; val sy = y shr 4; val sz = z shr 4
        for (dx in edge(x)) for (dy in edge(y)) for (dz in edge(z)) SectionPos.asLong(sx + dx, sy + dy, sz + dz).let { dirtyAt.putIfAbsent(it, now); chunkOnly.remove(it) }
    }

    fun dirtyColumn(cx: Int, cz: Int, minSy: Int, maxSy: Int, check: Boolean = false) {
        val now = System.currentTimeMillis()
        for (sy in minSy..maxSy) SectionPos.asLong(cx, sy, cz).let { k -> if (check) { if (!dirtyAt.containsKey(k)) chunkOnly += k } else chunkOnly.remove(k); dirtyAt.putIfAbsent(k, now) }
    }

    private fun sectionHash(states: PalettedContainer<BlockState>?): Int {
        if (states == null) return 1
        var h = 17; for (y in 0..15) for (z in 0..15) for (x in 0..15) h = h * 31 + System.identityHashCode(states.get(x, y, z)); return h
    }

    private fun drainTouched() {
        val now = System.currentTimeMillis()
        while (true) {
            val k = KnownWorld.touchedCells.poll() ?: break
            val x = BlockPos.getX(k); val y = BlockPos.getY(k); val z = BlockPos.getZ(k)
            dirty(x, y, z); if (inArena(x shr 4, z shr 4)) touchedArena += SectionPos.asLong(x shr 4, y shr 4, z shr 4)
            var seen: KnownWorld.Room? = null
            for (dx in NEAR_ROOMS) for (dz in NEAR_ROOMS) {
                val r = KnownWorld.roomAt(x + dx, z + dz) ?: continue
                if (r === seen || ((dx != 0 || dz != 0) && r === KnownWorld.roomAt(x, z))) continue
                seen = r
                r.p.toCanonical(x + dx, z + dz)?.let { (cx, cz) ->
                    for (ex in edge(cx)) for (ey in edge(y)) for (ez in edge(cz)) r.pieceKey((cx shr 4) + ex, (y shr 4) + ey, (cz shr 4) + ez).let { pk -> touchedRoom += pk; dirtyRoom.putIfAbsent(pk, now) }
                    touchedRooms += r.key
                }
                if (r.cutPockets && dx == 0 && dz == 0) for (f in 0..6) {
                    if (r.inPocket(x + (if (f < 6) DX[f] else 0), y + (if (f < 6) DY[f] else 0), z + (if (f < 6) DZ[f] else 0))) { r.cutPockets = false; changes++; break }
                }
            }
        }
    }

    fun pump(level: ClientLevel, budgetNs: Long, near: List<Long>, everything: Boolean) {
        pumpStart = System.nanoTime(); pumpBudget = budgetNs
        if (MeshDisk.check()) dropShared()
        KnownWorld.roomPack?.let { MeshBundles.version = "$BUNDLE_FORMAT-${it.version}" }
        PiecePool.load(minOf(budgetNs, LOAD_BUDGET_NS)); if (!CompactMesh.SpriteTable.ready) return
        drainBuilt(); drainTouched(); val now = System.currentTimeMillis()
        for ((key, at) in dirtyRoom.entries.toList()) if (now - at >= DIRTY_DELAY_MS) { dirtyRoom.remove(key); if (key in roomOwn) staleOwn += key; ownPending.remove(key); changes++ }
        sectionCopies.clear()
        for ((key, at) in dirtyAt.entries.toList()) {
            if (now - at < DIRTY_DELAY_MS) continue
            if (chunkOnly.contains(key) && key in world && key !in worldPending && key !in stale) {
                if (building >= IN_FLIGHT) break
                dirtyAt.remove(key); chunkOnly.remove(key); buildWorld(level, SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), key, builtFrom[key]); continue
            }
            dirtyAt.remove(key); chunkOnly.remove(key); nearDone = null; allDone = false; if (key in world) stale += key; worldPending.remove(key); changes++
        }
        if (!MeshDisk.ready) return
        for (r in KnownWorld.rooms) {
            for (name in bundleNames(r)) if (MeshBundles.get(name) == null && MeshBundles.needsBuild(name)) makeLater(level, name)
            if (r.key in touchedRooms) {
                val g = grid(r)
                for (i in 0 until g.size) {
                    val own = r.pieceKey(g.lx(i), g.ly(i), g.lz(i))
                    if (own in touchedRoom && (own !in roomOwn || own in staleOwn) && own !in ownPending && dirtyRoom[own] == null) {
                        if (building >= IN_FLIGHT) return; buildOwn(level, r, g, g.lx(i), g.ly(i), g.lz(i), own); if (overBudget()) return
                    }
                }
            }
            if (overBudget()) return
        }
        if (KnownWorld.bossFloor() && MeshBundles.get(ARENA) == null && MeshBundles.needsBuild(ARENA)) makeLater(level, ARENA)
        if (near !== nearDone) { for (key in near) if (!want(level, key)) return; nearDone = near }
        if (!everything) return
        if (now - prebuiltAt >= 1000 && PiecePool.usedBytes <= PiecePool.CAP_BYTES * 7 / 10) {
            prebuiltAt = now
            mc().player?.let { me -> for (r in KnownWorld.rooms) {
                val names = bundleNames(r); val base = MeshBundles.get(names[0]) ?: continue; val variant = if (names.size > 1) MeshBundles.get(names[1]) else null
                val g = grid(r); val dx = me.x - (r.x0 + r.x1) / 2.0; val dz = me.z - (r.z0 + r.z1) / 2.0; val away = dx * dx + dz * dz
                for (i in 0 until g.size) {
                    val vi = variant?.find(g.lx(i), g.ly(i), g.lz(i)) ?: -1; val b = if (vi >= 0) variant!! else base; val pi = if (vi >= 0) vi else base.find(g.lx(i), g.ly(i), g.lz(i))
                    if (pi >= 0) PiecePool.get(b, pi, r.p.rot, g.w, g.d, r, 1e10 + away)
                }
            } }
        }
        val minSy = level.minSectionY; val maxSy = level.maxSectionY; val d0 = DungeonFrame.ORIGIN shr 4; val d1 = DungeonFrame.DUNGEON_MAX shr 4
        if (!allDone) {
            for (sx in d0..d1) for (sz in d0..d1) for (sy in minSy..maxSy) if (!want(level, SectionPos.asLong(sx, sy, sz))) return
            if (KnownWorld.bossFloor()) for (sx in KnownWorld.ARENA_SX) for (sz in KnownWorld.ARENA_SZ) for (sy in minSy..maxSy) if (!want(level, SectionPos.asLong(sx, sy, sz))) return
            allDone = true
        }
    }

    private fun want(level: ClientLevel, key: Long): Boolean {
        val sx = SectionPos.x(key); val sy = SectionPos.y(key); val sz = SectionPos.z(key)
        if (inArena(sx, sz) && key !in touchedArena) return true
        if ((key in world && key !in stale) || dirtyAt[key]?.let { System.currentTimeMillis() - it < DIRTY_DELAY_MS } == true) return true
        allDone = false; if (key in worldPending) return true; if (building >= IN_FLIGHT) return false
        buildWorld(level, sx, sy, sz, key); return !overBudget()
    }

    private class Snapshot(val sx0: Int, val sy0: Int, val sz0: Int, val nx: Int, val ny: Int, val nz: Int, val sections: Array<PalettedContainer<BlockState>?>) {
        fun section(sx: Int, sy: Int, sz: Int) = if (sx - sx0 in 0 until nx && sy - sy0 in 0 until ny && sz - sz0 in 0 until nz) sections[((sy - sy0) * nz + (sz - sz0)) * nx + (sx - sx0)] else null
        fun get(x: Int, y: Int, z: Int) = KnownWorld.known(x, y, z) ?: section(x shr 4, y shr 4, z shr 4)?.get(x and 15, y and 15, z and 15) ?: KnownWorld.AIR
    }

    private fun snapshot(level: ClientLevel, xs: IntRange, ys: IntRange, zs: IntRange): Snapshot {
        val sx0 = xs.first shr 4; val sy0 = ys.first shr 4; val sz0 = zs.first shr 4
        val nx = (xs.last shr 4) - sx0 + 1; val ny = (ys.last shr 4) - sy0 + 1; val nz = (zs.last shr 4) - sz0 + 1
        val out = arrayOfNulls<PalettedContainer<BlockState>>(nx * ny * nz)
        for (j in 0 until ny) for (k in 0 until nz) for (i in 0 until nx) {
            val sx = sx0 + i; val sy = sy0 + j; val sz = sz0 + k
            out[(j * nz + k) * nx + i] = sectionCopies.getOrPut(SectionPos.asLong(sx, sy, sz)) {
                if (sy < level.minSectionY || sy > level.maxSectionY || !level.hasChunk(sx, sz)) null
                else level.getChunk(sx, sz).sections[level.getSectionIndexFromSectionY(sy)].takeIf { !it.hasOnlyAir() }?.states?.copy()
            }
        }
        return Snapshot(sx0, sy0, sz0, nx, ny, nz, out)
    }

    private class Cells(val x0: Int, val y0: Int, val z0: Int, val w: Int, val h: Int, val d: Int) {
        val states = arrayOfNulls<BlockState>(w * h * d)
        fun get(x: Int, y: Int, z: Int) = if (x - x0 in 0 until w && y - y0 in 0 until h && z - z0 in 0 until d) states[((y - y0) * d + (z - z0)) * w + (x - x0)] ?: KnownWorld.AIR else KnownWorld.AIR
    }
    private inline fun cells(xs: IntRange, ys: IntRange, zs: IntRange, at: (Int, Int, Int) -> BlockState) =
        Cells(xs.first - 2, ys.first - 2, zs.first - 2, xs.last - xs.first + 5, ys.last - ys.first + 5, zs.last - zs.first + 5).also { c ->
            var n = 0; for (y in c.y0 until c.y0 + c.h) for (z in c.z0 until c.z0 + c.d) for (x in c.x0 until c.x0 + c.w) c.states[n++] = at(x, y, z)
        }

    private fun pack(vertices: ByteBuffer, px: Int, pz: Int): CompactMesh.Packed? {
        val q = packQuads.get(); q.clear(); if (!CompactMesh.fromVertices(vertices, q)) return null
        return CompactMesh.pack(q, px.toFloat(), pz.toFloat()).takeIf { it.quads > 0 }
    }

    private fun drainBuilt() {
        while (true) {
            val b = built.poll() ?: break; building--
            if (b.bundle != null) { bundlesPending.remove(b.bundle); if (b.bytes != null) { MeshBundles.built(b.bundle, b.bytes); changes++ } else bundlesFailed += b.bundle; continue }
            val own = b.own
            if (own != null) {
                if (ownPending[own] != b.token) continue; ownPending.remove(own); staleOwn.remove(own)
                roomOwn.remove(own)?.let { PiecePool.release(it.res) }; roomOwn[own] = put(b)
            } else {
                if (worldPending[b.world] != b.token) continue; worldPending.remove(b.world); stale.remove(b.world)
                builtFrom[b.world] = b.hash; if (b.unchanged) continue
                world.remove(b.world)?.let { PiecePool.release(it.res) }; world[b.world] = put(b); worldKeys = null
            }
            changes++
        }
    }

    private fun put(b: Built) = b.packed?.let { p -> if (p.quads * 6 > ownMost) ownMost = p.quads * 6; PiecePool.putOwn(p)?.let { Mesh(it, b.ox, b.oz) } }
    private fun submit(failed: Built, job: () -> Built) { building++; builder.execute { built += runCatching(job).onFailure { EngineerClient.logger.warn("[pose pov] a build failed", it) }.getOrNull() ?: failed } }

    private fun makeLater(level: ClientLevel, name: String) {
        if (name in bundlesPending || name in bundlesFailed || building >= IN_FLIGHT) return; bundlesPending += name
        submit(Built(0, null, name, 0, null, null, 0, 0)) {
            Built(0, null, name, 0, null, spec(level, name, meshers.get())?.let { mk -> for (i in mk.parts.indices) mk.step(i); mk.serialize() }, 0, 0)
        }
    }

    private class Making(val places: IntArray, val sight: ((Int) -> ByteArray)? = null, val piece: (Int, MutableMap<String, Int>) -> ByteArray) {
        val parts = arrayOfNulls<ByteArray>(places.size); val sights = arrayOfNulls<ByteArray>(places.size); val names = LinkedHashMap<String, Int>()
        fun step(i: Int) { parts[i] = piece(i, names); sight?.let { sights[i] = it(i) } }
        fun serialize() = MeshBundles.serialize(names, places, Array(parts.size) { parts[it]!! }, sight?.let { Array(sights.size) { sights[it]!! } })
    }
    private val making = HashMap<String, Making>()

    private fun make(level: ClientLevel, name: String): Boolean {
        val m = making.getOrPut(name) { spec(level, name, gameMesher) ?: return true }
        for (i in m.parts.indices) if (m.parts[i] == null) { m.step(i); if (overBudget()) return false }
        making.remove(name); val bytes = m.serialize(); MeshBundles.built(name, bytes); exported(name, bytes); return !overBudget()
    }

    private fun spec(level: ClientLevel, name: String, mesher: Mesher): Making? {
        if (name == ARENA) {
            val a = Arena.data; val places = ArrayList<Int>()
            for (sx in maxOf(KnownWorld.ARENA_SX.first, a.x0 shr 4)..minOf(KnownWorld.ARENA_SX.last, (a.x0 + a.w - 1) shr 4))
                for (sz in maxOf(KnownWorld.ARENA_SZ.first, a.z0 shr 4)..minOf(KnownWorld.ARENA_SZ.last, (a.z0 + a.d - 1) shr 4))
                    for (sy in (a.y0 shr 4)..((a.y0 + a.h - 1) shr 4)) places += MeshBundles.place(sx, sy, sz)
            return Making(places.toIntArray()) { i, names ->
                val p = places[i]; val x0 = MeshBundles.placeX(p) shl 4; val y0 = MeshBundles.placeY(p) shl 4; val z0 = MeshBundles.placeZ(p) shl 4
                mesher.encode(level, x0..x0 + 15, y0..y0 + 15, z0..z0 + 15, 0, 0, { x, y, z -> a.get(x, y, z) }, { _, _, _ -> false }, names)
            }
        }
        val pack = KnownWorld.roomPack ?: return null; val at = name.indexOf('@')
        val design = pack.design(if (at < 0) name else name.substring(0, at)) ?: return null; val base = pack.volume(design) ?: return null
        val v = if (at < 0) base else design.variants.firstOrNull { it.id == name.substring(at + 1) }?.let { pack.variantVolume(design, it) } ?: return null
        val g = PieceGrid(design.w, design.d, design.y0, design.h)
        val places = (if (at < 0) IntArray(g.size) { it } else changedPieces(base, v, g)).map { MeshBundles.place(g.lx(it), g.ly(it), g.lz(it)) }.toIntArray()
        val states = Array(v.palette.size) { i -> val s = v.palette[i]; if (i == 0 || s == "minecraft:air") KnownWorld.AIR else BlockStates.rotated(s, 0) }
        val cell: (Int, Int, Int) -> BlockState = { x, y, z -> if (v.contains(x, y, z)) states[v.paletteIndexAt(x, y, z)] else KnownWorld.AIR }
        val sight: ((Int) -> ByteArray)? = if (at >= 0) null else run {
            val solid = BitSet(v.w * v.d * v.h)
            for (y in 0 until v.h) for (z in 0 until v.d) for (x in 0 until v.w) if (states[v.paletteIndexAt(x, y + v.y0, z)].isSolidRender) solid.set((y * v.d + z) * v.w + x)
            val opaque: (Int, Int, Int) -> Boolean = { x, y, z -> solid.get(((y - v.y0) * v.d + z) * v.w + x) }
            ({ i: Int -> RoomSight.from(g, i, opaque, name.hashCode() * 31L + i) })
        }
        return Making(places, sight) { i, names ->
            val p = places[i]; val x0 = MeshBundles.placeX(p) shl 4; val z0 = MeshBundles.placeZ(p) shl 4; val ly = MeshBundles.placeY(p)
            mesher.encode(level, x0..minOf(x0 + 15, g.w - 1), maxOf(ly shl 4, g.y0)..minOf((ly shl 4) + 15, g.y0 + g.h - 1), z0..minOf(z0 + 15, g.d - 1), DungeonFrame.ORIGIN, DungeonFrame.ORIGIN, cell, { _, _, _ -> false }, names)
        }
    }

    private fun changedPieces(base: RoomVolume, v: RoomVolume, g: PieceGrid): IntArray {
        val same = IntArray(v.palette.size) { base.palette.indexOf(v.palette[it]) }; val hit = BooleanArray(g.size)
        for (y in v.y0 until v.y0 + v.h) for (z in 0 until v.d) for (x in 0 until v.w) if (same[v.paletteIndexAt(x, y, z)] != base.paletteIndexAt(x, y, z)) {
            for (px in ((x - 2) shr 4)..((x + 2) shr 4)) for (py in ((y - 2) shr 4)..((y + 2) shr 4)) for (pz in ((z - 2) shr 4)..((z + 2) shr 4)) g.index(px, py, pz).takeIf { it >= 0 }?.let { hit[it] = true }
        }
        return hit.indices.filter { hit[it] }.toIntArray()
    }

    private var exportQueue: ArrayDeque<String>? = null; private var exportTotal = 0
    val exportFolder get() = FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("pov-export").resolve(MeshBundles.version)
    private fun exported(name: String, bytes: ByteArray) { if (exportQueue != null) runCatching { Files.createDirectories(exportFolder); Files.write(exportFolder.resolve(name), bytes) } }

    fun prepare() {
        val pack = KnownWorld.roomPack ?: return; if (!MeshDisk.ready) { MeshDisk.check(); return }
        MeshBundles.version = "$BUNDLE_FORMAT-${pack.version}"; MeshDisk.compact("b/${MeshBundles.version}/")
        val designs = pack.designs.sortedBy { it.w.toLong() * it.d * it.h }
        MeshBundles.prefetch(buildList { for (d in designs) add(d.id); for (d in designs) for (v in d.variants) add("${d.id}@${v.id}"); add(ARENA) }); prepared = true
    }

    fun startExport(): Int {
        val pack = KnownWorld.roomPack ?: return -1; MeshBundles.version = "$BUNDLE_FORMAT-${pack.version}"; MeshBundles.offline = true
        val q = ArrayDeque<String>().apply { add(ARENA); for (d in pack.designs) { add(d.id); for (v in d.variants) add("${d.id}@${v.id}") } }
        exportQueue = q; exportTotal = q.size; return q.size
    }

    fun exportStep(level: ClientLevel, budgetNs: Long): Pair<Int, Int>? {
        val q = exportQueue ?: return null; pumpStart = System.nanoTime(); pumpBudget = budgetNs; MeshDisk.check()
        while (q.isNotEmpty() && !overBudget()) {
            val name = q.first(); val b = MeshBundles.get(name); if (b != null) { exported(name, b.data); q.removeFirst(); continue }
            if (!MeshBundles.needsBuild(name) || !make(level, name)) break; q.removeFirst()
        }
        if (q.isEmpty()) { exportQueue = null; MeshBundles.offline = false; return exportTotal to exportTotal }
        return (exportTotal - q.size) to exportTotal
    }

    private fun buildOwn(level: ClientLevel, r: KnownWorld.Room, g: PieceGrid, lx: Int, ly: Int, lz: Int, own: String) {
        val b = IntArray(6); pieceBox(r, g, lx, ly, lz, b); val xs = b[0]..b[3]; val ys = b[1]..b[4]; val zs = b[2]..b[5]; val x0 = r.x0; val z0 = r.z0
        val snap = snapshot(level, x0 + xs.first - 2..x0 + xs.last + 2, ys.first - 2..ys.last + 2, z0 + zs.first - 2..z0 + zs.last + 2)
        val token = ++tokens; ownPending[own] = token
        submit(Built(0, own, null, token, null, null, 0, 0)) {
            val cells = cells(xs, ys, zs) { x, y, z -> snap.get(x0 + x, y, z0 + z) }; val w = xs.last - xs.first + 1
            val others = BooleanArray(w * (zs.last - zs.first + 1)) { KnownWorld.roomAt(x0 + xs.first + it % w, z0 + zs.first + it / w) !== r }
            Built(0, own, null, token, meshers.get().mesh(level, xs, ys, zs, x0, z0, cells::get, { x, _, z -> others[(z - zs.first) * w + (x - xs.first)] }) { buf -> pack(buf, -x0, -z0) }, null, 0, 0)
        }
    }

    private fun buildWorld(level: ClientLevel, sx: Int, sy: Int, sz: Int, key: Long, expect: Int? = null) {
        val x0 = sx shl 4; val y0 = sy shl 4; val z0 = sz shl 4
        if (sy < level.minSectionY || sy > level.maxSectionY || !KnownWorld.mayHaveBlocks(level, sx, sy, sz)) {
            stale.remove(key); worldPending.remove(key); val had = world.containsKey(key); builtFrom[key] = 1
            if (expect == 1 && had) return; world.remove(key)?.let { PiecePool.release(it.res) }; world[key] = null; worldKeys = null; changes++; return
        }
        val snap = snapshot(level, x0 - 2..x0 + 17, y0 - 2..y0 + 17, z0 - 2..z0 + 17)
        val shared = x0 in -256..736 && z0 in -256..736; val ox = if (shared) 0 else x0; val oz = if (shared) 0 else z0; val token = ++tokens; worldPending[key] = token
        submit(Built(key, null, null, token, null, null, ox, oz)) {
            val hash = sectionHash(snap.section(sx, sy, sz))
            if (expect != null && hash == expect) return@submit Built(key, null, null, token, null, null, ox, oz, hash, unchanged = true)
            val covered = BooleanArray(256) { KnownWorld.coveredByRoom(x0 + (it and 15), z0 + (it shr 4)) }
            if (covered.all { it }) return@submit Built(key, null, null, token, null, null, ox, oz, hash)
            val cells = cells(x0..x0 + 15, y0..y0 + 15, z0..z0 + 15) { x, y, z -> snap.get(x, y, z) }
            Built(key, null, null, token, meshers.get().mesh(level, x0..x0 + 15, y0..y0 + 15, z0..z0 + 15, 0, 0, cells::get, { x, _, z -> covered[((z - z0) shl 4) or (x - x0)] }) { buf -> pack(buf, ox, oz) }, null, ox, oz, hash)
        }
    }

    private val gameMesher = Mesher()

    private class Mesher {
        private var shades = ByteArray(4096); private var shadeCount = 0
        private val hidden = BooleanArray(6); private val parts = ArrayList<BlockStateModelPart>(); private val random = RandomSource.create()
        private var cellAt: (Int, Int, Int) -> BlockState = { _, _, _ -> KnownWorld.AIR }
        private fun shaded(d: Int) { if (shadeCount == shades.size) shades = shades.copyOf(shades.size * 2); shades[shadeCount++] = d.toByte() }

        fun encode(level: ClientLevel, xs: IntRange, ys: IntRange, zs: IntRange, ox: Int, oz: Int, at: (Int, Int, Int) -> BlockState, skip: (Int, Int, Int) -> Boolean, names: MutableMap<String, Int>) =
            mesh(level, xs, ys, zs, ox, oz, at, skip) { buf -> MeshCodec.encode(buf, shades, shadeCount, names) } ?: ByteArray(0)

        inline fun <T> mesh(level: ClientLevel, xs: IntRange, ys: IntRange, zs: IntRange, ox: Int, oz: Int, noinline at: (Int, Int, Int) -> BlockState, skip: (Int, Int, Int) -> Boolean, use: (ByteBuffer) -> T?): T? {
            shadeCount = 0; if (xs.isEmpty() || ys.isEmpty() || zs.isEmpty()) return null; cellAt = at
            val format = DefaultVertexFormat.POSITION_TEX_COLOR; val world = BlockPos.MutableBlockPos()
            ByteBufferBuilder(format.vertexSize * 4 * 1024).use { bytes ->
                val bb = BufferBuilder(bytes, PrimitiveTopology.QUADS, format)
                for (y in ys) for (z in zs) for (x in xs) {
                    if (skip(x, y, z)) continue; val state = at(x, y, z); if (state.isAir) continue
                    world.set(x + ox, y, z + oz); for (f in 0..5) hidden[f] = at(x + DX[f], y + DY[f], z + DZ[f]).isSolidRender
                    block(bb, level, state, world, x, y, z)
                }
                return bb.build()?.use { use(it.vertexBuffer()) }
            }
        }

        private fun block(bb: BufferBuilder, level: ClientLevel, state: BlockState, world: BlockPos, x: Int, y: Int, z: Int) {
            if (state.block is LiquidBlock) {
                val s = mc().modelManager.blockStateModelSet.getParticleMaterial(state).sprite(); val tint = tint(level, state, world, 0)
                for (f in 0..5) if (!hidden[f]) { cube(bb, f, x.toFloat(), y.toFloat(), z.toFloat(), s, mul(tint, MeshCodec.SHADE[f])); shaded(f) }; return
            }
            if (state.renderShape == RenderShape.INVISIBLE) return
            parts.clear(); random.setSeed(state.getSeed(world)); mc().modelManager.blockStateModelSet.get(state).collectParts(random, parts)
            for (part in parts) { for (d in DIRS) if (!hidden[d.ordinal]) for (q in part.getQuads(d)) quad(bb, level, state, world, q, x, y, z); for (q in part.getQuads(null)) quad(bb, level, state, world, q, x, y, z) }
        }

        private fun quad(bb: BufferBuilder, level: ClientLevel, state: BlockState, world: BlockPos, q: BakedQuad, x: Int, y: Int, z: Int) {
            val info = q.materialInfo(); val tint = if (info.isTinted) tint(level, state, world, info.tintIndex()) else -1
            val d = q.direction(); val base = MeshCodec.SHADE[d.ordinal]; shaded(d.ordinal)
            for (k in 0..3) {
                val p = q.position(k); val uv = q.packedUV(k)
                bb.addVertex(x + p.x(), y + p.y(), z + p.z()).setUv(UVPair.unpackU(uv), UVPair.unpackV(uv)).setColor(mul(tint, base * corner(d, x, y, z, p.x(), p.y(), p.z())))
            }
        }

        private fun corner(d: Direction, x: Int, y: Int, z: Int, px: Float, py: Float, pz: Float): Float {
            val along = when (d.axis) { Direction.Axis.X -> px; Direction.Axis.Y -> py; else -> pz }
            val onEdge = if (d.axisDirection == Direction.AxisDirection.POSITIVE) along > 0.999f else along < 0.001f
            val lx = if (onEdge) x + d.stepX else x; val ly = if (onEdge) y + d.stepY else y; val lz = if (onEdge) z + d.stepZ else z
            val ax = if (d.axis == Direction.Axis.X) 0 else if (px < 0.5f) -1 else 1; val az = if (d.axis == Direction.Axis.X) (if (pz < 0.5f) -1 else 1) else 0
            val by = if (d.axis == Direction.Axis.Y) 0 else if (py < 0.5f) -1 else 1; val bz = if (d.axis == Direction.Axis.Y) (if (pz < 0.5f) -1 else 1) else 0
            val face = if (cellAt(lx, ly, lz).isSolidRender) 0.2f else 1f; val sA = cellAt(lx + ax, ly, lz + az).isSolidRender; val sB = cellAt(lx, ly + by, lz + bz).isSolidRender
            val diag = (sA && sB) || cellAt(lx + ax, ly + by, lz + az + bz).isSolidRender
            return (face + (if (sA) 0.2f else 1f) + (if (sB) 0.2f else 1f) + (if (diag) 0.2f else 1f)) / 4f
        }

        private fun tint(level: ClientLevel, state: BlockState, world: BlockPos, index: Int) = mc().blockColors.getTintSource(state, index)?.colorInWorld(state, level, world) ?: -1
    }

    fun own(r: KnownWorld.Room, lx: Int, ly: Int, lz: Int) = if (r.key in touchedRooms) r.pieceKey(lx, ly, lz).let { if (it in touchedRoom) roomOwn[it] else null } else null
    fun arenaTouched(s: Long) = s in touchedArena; fun worldMesh(s: Long) = world[s]
    fun worldSections(): LongArray = worldKeys ?: world.entries.filter { it.value != null }.map { it.key }.toLongArray().also { worldKeys = it }

    fun newRun() {
        changes++; world.values.forEach { it?.let { m -> PiecePool.release(m.res) } }; world.clear(); worldKeys = null
        roomOwn.values.forEach { it?.let { m -> PiecePool.release(m.res) } }; roomOwn.clear()
        touchedRoom.clear(); touchedRooms.clear(); touchedArena.clear(); dirtyAt.clear(); dirtyRoom.clear()
        worldPending.clear(); ownPending.clear(); chunkOnly.clear(); builtFrom.clear(); stale.clear(); staleOwn.clear(); nearDone = null; allDone = false
    }

    fun clear() { newRun(); dropShared() }
    private fun dropShared() {
        world.clear(); worldKeys = null; roomOwn.clear(); worldPending.clear(); ownPending.clear(); builtFrom.clear(); stale.clear(); staleOwn.clear()
        changes++; PiecePool.clear(); CompactMesh.SpriteTable.clear(); nearDone = null; allDone = false
    }

    private fun mul(rgb: Int, k: Float) = (0xFF shl 24) or (((rgb shr 16 and 255) * k).toInt() shl 16) or (((rgb shr 8 and 255) * k).toInt() shl 8) or ((rgb and 255) * k).toInt()

    private fun cube(bb: BufferBuilder, f: Int, x: Float, y: Float, z: Float, s: TextureAtlasSprite, c: Int) {
        val X = x + 1; val Y = y + 1; val Z = z + 1; val u0 = s.u0; val u1 = s.u1; val v0 = s.v0; val v1 = s.v1
        fun v(px: Float, py: Float, pz: Float, u: Float, v: Float) { bb.addVertex(px, py, pz).setUv(u, v).setColor(c) }
        when (f) {
            0 -> { v(x, y, z, u0, v0); v(X, y, z, u1, v0); v(X, y, Z, u1, v1); v(x, y, Z, u0, v1) }
            1 -> { v(x, Y, z, u0, v0); v(x, Y, Z, u0, v1); v(X, Y, Z, u1, v1); v(X, Y, z, u1, v0) }
            2 -> { v(x, y, z, u1, v1); v(x, Y, z, u1, v0); v(X, Y, z, u0, v0); v(X, y, z, u0, v1) }
            3 -> { v(x, y, Z, u0, v1); v(X, y, Z, u1, v1); v(X, Y, Z, u1, v0); v(x, Y, Z, u0, v0) }
            4 -> { v(x, y, z, u0, v1); v(x, y, Z, u1, v1); v(x, Y, Z, u1, v0); v(x, Y, z, u0, v0) }
            else -> { v(X, y, z, u1, v1); v(X, Y, z, u1, v0); v(X, Y, Z, u0, v0); v(X, y, Z, u0, v1) }
        }
    }
}
