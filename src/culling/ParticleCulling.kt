package com.engineerclient.culling

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.entity.Entity

object ParticleCulling : Module(
    name = "Particle Culling",
    category = Category.custom("Performance", 10, 230),
    description = "Skips spawning and drawing particles inside unseen dungeon rooms.",
    key = null,
    toggled = true,
) {
    private val cullSpawns by BooleanSetting("Skip Room Spawns", true, desc = "Stops new particles from spawning inside dungeon rooms you can't see.")
    private val cullRender by BooleanSetting("Hide Room Particles", true, desc = "Skips drawing particles inside dungeon rooms you can't see.")
    private val keepNearPlayer by BooleanSetting("Keep Nearby", true, desc = "Always keeps particles within 4 blocks of you visible.")

    // Hook Engine > Lazy Particle Cull: render check only for particles the frustum kept (QuadParticleGroupMixin).
    @JvmField var lazyRenderCheck = true
    @JvmField var spawnCullActive = false
    @JvmField var renderCullActive = false
    @JvmField var nearCheckActive = false
    @JvmField var playerX = 0.0
    @JvmField var playerY = 0.0
    @JvmField var playerZ = 0.0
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

    @JvmStatic
    fun cullsSpawn(x: Double, y: Double, z: Double): Boolean {
        if (!spawnCullActive || CullState.visibleTiles == 0L) return false
        CullState.frameParticlesSpawnChecked++
        CullState.totalParticlesSpawnChecked++
        if (CullState.keepsBlock(Math.floor(x).toInt(), Math.floor(z).toInt())) return false
        if (nearCheckActive) {
            val dx = playerX - x; val dy = playerY - y; val dz = playerZ - z
            if (dx * dx + dy * dy + dz * dz <= 16.0) return false
        }
        CullState.frameParticlesSpawnCulled++
        CullState.totalParticlesSpawnCulled++
        return true
    }

    @JvmStatic
    fun cullsRender(x: Double, y: Double, z: Double): Boolean {
        if (!renderCullActive || CullState.visibleTiles == 0L) return false
        CullState.frameParticlesRenderChecked++
        CullState.totalParticlesRenderChecked++
        if (CullState.keepsBlock(Math.floor(x).toInt(), Math.floor(z).toInt())) return false
        if (nearCheckActive) {
            val dx = playerX - x; val dy = playerY - y; val dz = playerZ - z
            if (dx * dx + dy * dy + dz * dz <= 16.0) return false
        }
        CullState.frameParticlesRenderCulled++
        CullState.totalParticlesRenderCulled++
        return true
    }
}
