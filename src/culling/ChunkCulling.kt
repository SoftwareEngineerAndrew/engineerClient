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

    private var lastStatsKey = Long.MIN_VALUE
    private var cachedStatsLine: String? = null
    private var cachedStatsWidth = 0

    private val hud by HUD(
        "Culling HUD",
        "Shows sections, dungeon chunks, entities, and particles culled in the current frame.",
        true,
        10,
        120,
        1f,
    ) { example ->
        val line: String
        val w: Int
        if (example) {
            line = "Culling: 142/641 sections, 24/169 chunks | 38 ents, 64 ptcs"
            w = mc.font.width(line)
        } else {
            line = snapshotStatsLine() ?: return@HUD 0 to 0
            w = cachedStatsWidth
        }
        text(line, 0, 0, Colors.WHITE, shadow = true)
        w to mc.font.lineHeight
    }.withStateHash {
        if (CullState.mask == null && CullState.visibleTiles == 0L) 0L
        else ((EngineerHudCache.tickToken() / 10L) shl 1) + (if (CullState.mask != null) 2L else 1L)
    }

    init {
        on<LevelEvent.Load> { resetHudSnapshot(); DungeonCullEngine.reset() }
        on<LevelEvent.Unload> { resetHudSnapshot(); DungeonCullEngine.reset() }
    }

    override fun onDisable() {
        super.onDisable()
        resetHudSnapshot()
        CullState.mask = null
        CullState.vanillaDirty = true
    }

    private fun resetHudSnapshot() {
        lastStatsKey = Long.MIN_VALUE
        cachedStatsLine = null
        cachedStatsWidth = 0
    }

    // Called by Sodium RenderSectionManager.prepareFrame (render thread); also vanilla SectionOcclusionGraph path.
    @JvmStatic
    fun frame(x: Double, y: Double, z: Double): Boolean {
        CullState.newFrame()
        val mc = Minecraft.getInstance()
        val cam = mc.gameRenderer.mainCamera()
        val fov = mc.options.fov().get().toFloat()
        val aspect = mc.window.let { w -> if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 16f / 9f }
        return DungeonCullEngine.update(mc.level, x, y, z, cam.yRot(), cam.xRot(), fov, aspect)
    }

    // Snapshots once per 10-tick window (2 Hz) so neighbor HUD rebuilds cannot leak per-frame cull numbers or re-scan chunks.
    private fun snapshotStatsLine(): String? {
        val m = CullState.mask
        val tiles = CullState.visibleTiles
        if (m == null && tiles == 0L) {
            resetHudSnapshot()
            return null
        }
        val key = ((EngineerHudCache.tickToken() / 10L) shl 1) or (if (m != null) 1L else 0L)
        if (key == lastStatsKey && cachedStatsLine != null) {
            return cachedStatsLine
        }
        val line = buildStatsLine(m, tiles)
        lastStatsKey = key
        cachedStatsLine = line
        cachedStatsWidth = mc.font.width(line)
        return line
    }

    private fun buildStatsLine(m: CullMask?, tiles: Long): String {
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
