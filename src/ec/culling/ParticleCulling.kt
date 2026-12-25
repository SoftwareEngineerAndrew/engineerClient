package com.engineerclient.culling

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.skyblock.DungeonUtils
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.world.entity.Entity

// Particles are culled at draw time only, from each frame's mask. A spawn-time cull decides from the rooms hidden at that
// moment, but a particle lives on: turning, a door opening or a leap within its lifetime shows it in vanilla. The spawn
// skip (and Aeterna's animateTick room skip, via spawnCullActive) is kept as an off-by-default A/B path.
object ParticleCulling : Module(
    name = "Particle Culling",
    category = Category.PERFORMANCE,
    description = "Skips drawing particles inside dungeon rooms you can't see.",
    key = InputConstants.UNKNOWN,
    defaultEnabled = true,
) {
    // renamed from "Skip Room Spawns" so an old saved true does not keep it on
    private val cullSpawns by BooleanSetting("Legacy Spawn Skip", false, desc = "Old A/B path: no spawns in rooms hidden at that moment, so some go missing when you turn or a door opens.")
    private val cullRender by BooleanSetting("Hide Room Particles", true, desc = "Skips drawing particles inside dungeon rooms you can't see.")
    private val keepNearPlayer by BooleanSetting("Keep Nearby", true, desc = "Always keeps particles close to you visible (radius below).")
    private val keepNearRadius by NumberSetting("Keep Nearby Radius", CullTunables.DEF_PARTICLE_KEEP_NEAR, 0.0..32.0, 0.5, desc = "Particles this close to the camera are never culled. Guessed.", unit = " blocks").withDependency { keepNearPlayer }

    // Hook Engine > Lazy Particle Cull: render check only for particles the frustum kept (QuadParticleGroupMixin).
    @JvmField var lazyRenderCheck = true
    @JvmField var spawnCullActive = false
    @JvmField var renderCullActive = false
    @JvmField var nearCheckActive = false
    @JvmField var playerX = 0.0
    @JvmField var playerY = 0.0
    @JvmField var playerZ = 0.0
    // squared keep-near radius (CullTunables.particleKeepNear, synced per tick)
    @JvmField var keepNearSq = CullTunables.DEF_PARTICLE_KEEP_NEAR * CullTunables.DEF_PARTICLE_KEEP_NEAR
    // frames whose render cull was refused because the mask was not validated (CullHealth); session total
    @JvmField var staleRenderRefusals = 0L
    private var lastSettingsTick = Long.MIN_VALUE
    private var keepNearCached = true

    @JvmStatic
    fun beginFrame(
        player: Entity?,
        camX: Double = Double.NaN,
        camY: Double = Double.NaN,
        camZ: Double = Double.NaN,
        tick: Long = -1L,
        guiOpen: Boolean = true,
    ) {
        if (tick < 0L || tick != lastSettingsTick || guiOpen || lastSettingsTick == Long.MIN_VALUE) {
            lastSettingsTick = tick
            val dungeon = enabled && DungeonUtils.inDungeons && !DungeonUtils.inBoss
            spawnCullActive = dungeon && cullSpawns
            renderCullActive = dungeon && cullRender
            keepNearCached = keepNearPlayer
            CullTunables.particleKeepNear = keepNearRadius
            keepNearSq = keepNearRadius * keepNearRadius
        }
        if (keepNearCached) {
            if (!camX.isNaN() && !camY.isNaN() && !camZ.isNaN()) {
                nearCheckActive = true
                playerX = camX
                playerY = camY
                playerZ = camZ
            } else if (player != null) {
                nearCheckActive = true
                playerX = player.x
                playerY = player.y
                playerZ = player.z
            } else {
                nearCheckActive = false
            }
        } else {
            nearCheckActive = false
        }
    }

    @JvmStatic
    fun isDungeonActive(): Boolean = enabled && (cullSpawns || cullRender) && DungeonUtils.inDungeons && !DungeonUtils.inBoss

    // Legacy Spawn Skip: Aeterna's animateTick block read for ambient particles at (x, z), keep-near included.
    @JvmStatic
    fun cullsAmbient(x: Int, y: Int, z: Int): Boolean {
        if (!spawnCullActive || CullState.visibleTiles == 0L || CullState.keepsBlock(x, z)) return false
        if (nearCheckActive) {
            val dx = playerX - (x + 0.5); val dy = playerY - (y + 0.5); val dz = playerZ - (z + 0.5)
            if (dx * dx + dy * dy + dz * dz <= keepNearSq) return false
        }
        return true
    }

    // Legacy Spawn Skip only: decides from the rooms visible at spawn time.
    @JvmStatic
    fun cullsSpawn(x: Double, y: Double, z: Double): Boolean {
        if (!spawnCullActive || CullState.visibleTiles == 0L) return false
        CullState.frameParticlesSpawnChecked++
        CullState.totalParticlesSpawnChecked++
        if (CullState.keepsBlock(Math.floor(x).toInt(), Math.floor(z).toInt())) return false
        if (nearCheckActive) {
            val dx = playerX - x; val dy = playerY - y; val dz = playerZ - z
            if (dx * dx + dy * dy + dz * dz <= keepNearSq) return false
        }
        CullState.frameParticlesSpawnCulled++
        CullState.totalParticlesSpawnCulled++
        return true
    }

    // Render cull of this frame: the fresh view tiles (0 = nothing culled; reset at each extract so a frame no solve
    // validated culls nothing), per-span-pair hidden table, and whether the counters have a reader.
    @JvmField var renderTiles = 0L
    @JvmField var counting = false
    // Culling HUD / Hook Engine HUD shown (client tick)
    @JvmField var cullHudOn = false
    @JvmField var hookHudOn = false
    private val hidden = BooleanArray(CullState.SPANS * CullState.SPANS)
    private var hiddenTiles = 0L

    @JvmStatic
    fun newFrame() {
        renderTiles = 0L
    }

    // After each solve of the frame (render thread), before particles extract.
    @JvmStatic
    fun prepareRender() {
        var t = 0L
        val v = CullState.visibleTiles
        if (renderCullActive && v != 0L) {
            if (CullHealth.fresh()) t = v else staleRenderRefusals++
        }
        if (t != 0L && t != hiddenTiles) {
            hiddenTiles = t
            CullState.hiddenSpans(t, hidden)
        }
        renderTiles = t
        counting = cullHudOn || hookHudOn || io.github.aeterna.prof.AeternaProfiler.active
    }

    // renderTiles != 0 only. Hidden = every tile the particle's last-tick..this-tick box touches is hidden: the quad draws
    // between the two positions, so it is never dropped while any part of its path is in a shown tile.
    @JvmStatic
    fun cullsRender(p: ParticleRoom): Boolean {
        val sx = p.`ec$spanX`()
        val sz = p.`ec$spanZ`()
        val count = counting
        if (count) {
            CullState.frameParticlesRenderChecked++
            CullState.totalParticlesRenderChecked++
        }
        if (sx < 0 || sz < 0 || !hidden[sx * CullState.SPANS + sz]) return false
        if (nearCheckActive) {
            val dx = playerX - p.`ec$x`(); val dy = playerY - p.`ec$y`(); val dz = playerZ - p.`ec$z`()
            if (dx * dx + dy * dy + dz * dz <= keepNearSq) return false
        }
        if (count) {
            CullState.frameParticlesRenderCulled++
            CullState.totalParticlesRenderCulled++
        }
        return true
    }
}
