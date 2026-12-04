package com.engineerclient.culling

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.events.LevelEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.Minecraft

/**
 * Dungeon Chunk Culling: during a dungeon clear, draws only the chunks belonging to your current room
 * and rooms reachable through open doorways or broken walls in your view frustum.
 * Works natively on both Sodium 0.9 and Vanilla's SectionOcclusionGraph.
 */
object ChunkCulling : Module(
    name = "Chunk Culling",
    key = null,
    category = Category.custom("Performance", 10, 230),
    description = "In a dungeon, culls out-of-sight rooms behind walls, closed doors, and outside your view. Works on Sodium and Vanilla.",
    toggled = true,
) {
    private val algorithmDropdown by DropdownSetting("Dungeon Rooms", desc = "Controls which dungeon rooms are drawn while clearing.")
    val portalFrustum by BooleanSetting("Sightline Culling", true, desc = "Only draws dungeon rooms you can actually see through doorways instead of rooms behind you.").withDependency { algorithmDropdown }
    val cullClosedDoors by BooleanSetting("Hide Closed Doors", true, desc = "Skips drawing rooms behind locked Wither, Blood, and Entrance doors until they open.").withDependency { algorithmDropdown }
    val trackBrokenWalls by BooleanSetting("Broken Walls", true, desc = "Instantly reveals rooms when you break through a wall with a Stonk or Dungeonbreaker.").withDependency { algorithmDropdown }

    private val hud by HUD(
        "Culling HUD",
        "Shows sections, dungeon chunks, entities, and particles culled in the current frame.",
        true,
        10,
        120,
        1f,
    ) { example ->
        val line = if (example) {
            "Culling: 142/641 sections, 24/169 chunks | 38 ents, 64 ptcs"
        } else {
            statsLine() ?: return@HUD 0 to 0
        }
        text(line, 0, 0, Colors.WHITE, shadow = true)
        mc.font.width(line) to mc.font.lineHeight
    }.withStateHash { EngineerHudCache.tickWhile(CullState.mask != null || CullState.visibleTiles != 0L) }

    init {
        on<LevelEvent.Load> { DungeonCullEngine.reset() }
        on<LevelEvent.Unload> { DungeonCullEngine.reset() }
    }

    override fun onDisable() {
        super.onDisable()
        CullState.mask = null
        CullState.vanillaDirty = true
    }

    /** Called by Sodium's RenderSectionManager.prepareFrame on the render thread. */
    @JvmStatic
    fun frame(x: Double, y: Double, z: Double): Boolean {
        CullState.newFrame()
        val mc = Minecraft.getInstance()
        val cam = mc.gameRenderer.mainCamera()
        val fov = mc.options.fov().get().toFloat()
        val aspect = mc.window.let { w -> if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 16f / 9f }
        return DungeonCullEngine.update(mc.level, x, y, z, cam.yRot(), cam.xRot(), fov, aspect)
    }

    private fun statsLine(): String? {
        val m = CullState.mask
        val tiles = CullState.visibleTiles
        if (m == null && tiles == 0L) return null
        val sb = StringBuilder("Culling: ")
        if (m != null) {
            val missing = DungeonCullEngine.loadedChunksMissing(m)
            sb.append(CullState.lastOffered - CullState.lastDropped)
                .append('/').append(CullState.lastOffered).append(" sections, ")
                .append(m.kept).append('/').append(CullMask.SPAN * CullMask.SPAN).append(" chunks")
            if (missing > 0) sb.append(" (").append(missing).append(" unloaded)")
        } else {
            sb.append(java.lang.Long.bitCount(tiles)).append("/36 tiles")
        }
        val ents = CullState.lastEntitiesCulled
        val ptcs = CullState.lastParticlesSpawnCulled + CullState.lastParticlesRenderCulled
        if (ents > 0 || ptcs > 0) {
            sb.append(" | ").append(ents).append(" ents, ").append(ptcs).append(" ptcs")
        }
        return sb.toString()
    }
}
