package com.engineerclient.culling

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.entity.Entity

// Particles are culled at draw time only, from each frame's mask. A spawn-time cull decides from the rooms hidden at that
// moment, but a particle lives on: turning, a door opening or a leap within its lifetime shows it in vanilla. The spawn
// skip (and Aeterna's animateTick room skip, via spawnCullActive) is kept as an off-by-default A/B path.
object ParticleCulling : Module(
    name = "Particle Culling",
    category = Category.custom("Performance", 10, 230),
    description = "Skips drawing particles inside dungeon rooms you can't see.",
    key = null,
    toggled = true,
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
    // render checks refused because the mask was not validated this frame (CullHealth); session total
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

    @JvmStatic
    fun cullsRender(x: Double, y: Double, z: Double): Boolean {
        if (!renderCullActive || CullState.visibleTiles == 0L) return false
        if (!CullHealth.fresh()) { staleRenderRefusals++; return false }
        CullState.frameParticlesRenderChecked++
        CullState.totalParticlesRenderChecked++
        if (CullState.keepsBlock(Math.floor(x).toInt(), Math.floor(z).toInt())) return false
        if (nearCheckActive) {
            val dx = playerX - x; val dy = playerY - y; val dz = playerZ - z
            if (dx * dx + dy * dy + dz * dz <= keepNearSq) return false
        }
        CullState.frameParticlesRenderCulled++
        CullState.totalParticlesRenderCulled++
        return true
    }
}
