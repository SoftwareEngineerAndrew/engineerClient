package com.engineerclient.culling

import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.DungeonFrame
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import org.joml.Matrix4f
import org.joml.Vector4f

// Sampled ray-cast check of the cull result against the real client world (debug, off by default). Every CullTunables.raySampleFrames
// frames, CullTunables.rayCount rays leave the camera through random points of the rendered view (inverse of CullView's
// clip matrix) and step block by block (Amanatides-Woo) for up to CullTunables.rayMaxDist blocks:
//   - a non-air block in a chunk column the mask culls = FALSE CULL (vanilla draws that block at that pixel): counted, logged
//     "[CULL][FALSE_CULL]" (budget CullTunables.rayLogBudget per world), ray ends;
//   - a non-air block in a culled TILE but a kept column = tile false cull (an entity / chest / particle there would be hidden);
//   - a solid-render block ends the ray (occluded); every other non-air block (glass, stairs, slabs, leaves, water...) is
//     treated as see-through, so partial blocks over-report rather than hide a false cull.
// Over-keep: kept tiles (outside the camera's own room) that no ray of the sample reached; approximate (few rays).
object CullTripwire {
    @JvmField var enabled = false

    // session totals (never reset): Culling HUD
    @JvmField var samples = 0L
    @JvmField var rays = 0L
    @JvmField var steps = 0L
    @JvmField var falseCulls = 0L
    @JvmField var falseCullSamples = 0L
    @JvmField var tileFalseCulls = 0L
    @JvmField var overKeepTiles = 0L
    @JvmField var keptTiles = 0L
    @JvmField var sampleNanos = 0L
    @JvmField var lastFalseCull = ""

    private var countdown = 0
    private var logged = 0
    private var seed = 0x9E3779B97F4A7C15uL.toLong()
    private val inv = Matrix4f()
    private val v = Vector4f()
    private var chunk: LevelChunk? = null
    private var chunkX = Int.MIN_VALUE
    private var chunkZ = Int.MIN_VALUE

    fun resetWorld() {
        logged = 0
        chunk = null
        chunkX = Int.MIN_VALUE; chunkZ = Int.MIN_VALUE
    }

    // Render thread, after a solve validated the mask this frame.
    @JvmStatic
    fun maybeSample(level: ClientLevel, mask: CullMask?, tiles: Long, startTiles: Long) {
        if (!enabled || (mask == null && tiles == 0L) || !CullView.current.valid) return
        if (--countdown > 0) return
        countdown = Math.max(1, CullTunables.raySampleFrames)
        val t0 = System.nanoTime()
        chunk = null; chunkX = Int.MIN_VALUE; chunkZ = Int.MIN_VALUE
        sample(level, mask, tiles, startTiles)
        sampleNanos += System.nanoTime() - t0
    }

    private fun sample(level: ClientLevel, mask: CullMask?, tiles: Long, startTiles: Long) {
        val view = CullView.current
        CullView.clipMatrix().invert(inv)
        samples++
        var seen = 0L
        var anyFalse = false
        val n = Math.max(1, CullTunables.rayCount)
        for (r in 0 until n) {
            val u = nextUnit() * 2.0 - 1.0
            val w = nextUnit() * 2.0 - 1.0
            // two points on the pixel's ray (NDC z 0.2 / 0.9: inside the frustum in both depth conventions)
            if (!unproject(u, w, 0.2)) continue
            val ax = v.x.toDouble(); val ay = v.y.toDouble(); val az = v.z.toDouble()
            if (!unproject(u, w, 0.9)) continue
            var dx = v.x - ax; var dy = v.y - ay; var dz = v.z - az
            val len = Math.sqrt(dx * dx + dy * dy + dz * dz)
            if (len < 1e-9) continue
            dx /= len; dy /= len; dz /= len
            rays++
            val hit = cast(level, view.camX + ax, view.camY + ay, view.camZ + az, dx, dy, dz, mask, tiles)
            seen = seen or seenTiles
            if (hit) anyFalse = true
        }
        if (anyFalse) falseCullSamples++
        val keptOutside = tiles and startTiles.inv()
        keptTiles += java.lang.Long.bitCount(keptOutside)
        overKeepTiles += java.lang.Long.bitCount(keptOutside and seen.inv())
    }

    private var seenTiles = 0L

    private fun unproject(x: Double, y: Double, z: Double): Boolean {
        v.set(x.toFloat(), y.toFloat(), z.toFloat(), 1f)
        inv.transform(v)
        if (v.w == 0f || !v.w.isFinite()) return false
        v.div(v.w)
        return true
    }

    // true = this ray found a false cull. seenTiles = tiles of the non-air blocks it met.
    private fun cast(level: ClientLevel, ox: Double, oy: Double, oz: Double, dx: Double, dy: Double, dz: Double, mask: CullMask?, tiles: Long): Boolean {
        seenTiles = 0L
        var bx = Math.floor(ox).toInt(); var by = Math.floor(oy).toInt(); var bz = Math.floor(oz).toInt()
        val stepX = if (dx > 0) 1 else -1; val stepY = if (dy > 0) 1 else -1; val stepZ = if (dz > 0) 1 else -1
        val tdx = if (dx != 0.0) Math.abs(1.0 / dx) else Double.MAX_VALUE
        val tdy = if (dy != 0.0) Math.abs(1.0 / dy) else Double.MAX_VALUE
        val tdz = if (dz != 0.0) Math.abs(1.0 / dz) else Double.MAX_VALUE
        var tmx = if (dx != 0.0) ((if (dx > 0) bx + 1 - ox else ox - bx) * tdx) else Double.MAX_VALUE
        var tmy = if (dy != 0.0) ((if (dy > 0) by + 1 - oy else oy - by) * tdy) else Double.MAX_VALUE
        var tmz = if (dz != 0.0) ((if (dz > 0) bz + 1 - oz else oz - bz) * tdz) else Double.MAX_VALUE
        val maxT = CullTunables.rayMaxDist
        var t = 0.0
        var tileCounted = false
        val minY = level.minY
        val maxY = level.maxY
        while (t <= maxT) {
            steps++
            if (by < minY || by > maxY) {
                if ((by < minY && stepY < 0) || (by > maxY && stepY > 0)) return false
            } else {
                val state = blockAt(level, bx, by, bz)
                if (state != null && !state.isAir) {
                    val sx = TileRule.span(bx); val sz = TileRule.span(bz)
                    seenTiles = seenTiles or spanBits(sx, sz)
                    if (mask != null && !mask.keeps(bx shr 4, bz shr 4)) {
                        falseCull(bx, by, bz, state, t, mask, tiles)
                        return true
                    }
                    if (!tileCounted && tiles != 0L && !CullState.keepsSpan(tiles, sx, sz)) {
                        tileCounted = true
                        tileFalseCulls++
                    }
                    if (state.isSolidRender) return false
                }
            }
            if (tmx < tmy && tmx < tmz) { bx += stepX; t = tmx; tmx += tdx }
            else if (tmy < tmz) { by += stepY; t = tmy; tmy += tdy }
            else { bz += stepZ; t = tmz; tmz += tdz }
        }
        return false
    }

    private fun spanBits(sx: Int, sz: Int): Long {
        if (sx < 0 || sz < 0) return 0L
        var m = 0L
        for (tz in sz / 6..sz % 6) for (tx in sx / 6..sx % 6) m = m or (1L shl (tz * DungeonFrame.TILES + tx))
        return m
    }

    private fun blockAt(level: ClientLevel, x: Int, y: Int, z: Int): BlockState? {
        val cx = x shr 4; val cz = z shr 4
        if (cx != chunkX || cz != chunkZ) {
            chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false)
            chunkX = cx; chunkZ = cz
        }
        val c = chunk ?: return null
        val idx = level.getSectionIndex(y)
        val sections = c.sections
        if (idx < 0 || idx >= sections.size) return null
        val s = sections[idx]
        if (s.hasOnlyAir()) return null
        return s.getBlockState(x and 15, y and 15, z and 15)
    }

    private fun falseCull(x: Int, y: Int, z: Int, state: BlockState, dist: Double, mask: CullMask, tiles: Long) {
        falseCulls++
        val view = CullView.current
        val line = String.format(java.util.Locale.ROOT,
            "block=(%d,%d,%d) state=%s chunk=(%d,%d) tile=(%d,%d) dist=%.1f cam=(%.2f,%.2f,%.2f) fov=%.1f aspect=%.3f bob=%s tilt=%s nausea=%s exact=%s pvs=%s tiles=0x%s bfs=0x%s pvsMask=0x%s",
            x, y, z, state, x shr 4, z shr 4,
            Math.floorDiv(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH), Math.floorDiv(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH),
            dist, view.camX, view.camY, view.camZ, CullView.fovDeg, CullView.aspect, CullView.bobbing, CullView.hurtTilt, CullView.nausea,
            DungeonCullEngine.exactView, DungeonCullEngine.usePvs, java.lang.Long.toHexString(tiles),
            java.lang.Long.toHexString(DungeonCullEngine.lastBfsMask), java.lang.Long.toHexString(DungeonCullEngine.lastPvsMask))
        lastFalseCull = line
        if (logged < CullTunables.rayLogBudget) {
            logged++
            EngineerClient.logger.warn("[CULL][FALSE_CULL] {}", line)
        }
    }

    // xorshift64*: deterministic, zero-alloc
    private fun nextUnit(): Double {
        var x = seed
        x = x xor (x ushr 12); x = x xor (x shl 25); x = x xor (x ushr 27)
        seed = x
        return ((x * 0x2545F4914F6CDD1DL) ushr 11).toDouble() / (1L shl 53).toDouble()
    }
}
