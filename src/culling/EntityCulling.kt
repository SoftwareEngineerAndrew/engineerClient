package com.engineerclient.culling

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.skyblock.dungeon.DungeonUtils
import io.github.aeterna.Aeterna
import net.minecraft.client.Minecraft
import net.minecraft.core.SectionPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.entity.BlockEntity

object EntityCulling : Module(
    name = "Entity Culling",
    category = Category.custom("Performance", 10, 230),
    description = "Hides mobs, stands, and items in unseen dungeon rooms and behind solid walls.",
    key = null,
    toggled = true,
) {
    private val dungeonDropdown by DropdownSetting("Dungeon Rooms", desc = "Hides mobs and items in unseen dungeon rooms.")
    private val dungeonEntityCulling by BooleanSetting("Hide Unseen Rooms", true, desc = "Skips mobs, armor stands, and items inside dungeon rooms you can't see yet.").withDependency { dungeonDropdown }
    private val keepStarred by BooleanSetting("Keep Starred Mobs", true, desc = "Never hides starred (✯) dungeon mobs or their nametags.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val keepTeammates by BooleanSetting("Keep Teammates", true, desc = "Never hides your dungeon teammates.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val keepGlowing by BooleanSetting("Keep Highlighted", true, desc = "Never hides glowing or highlighted mobs.").withDependency { dungeonDropdown && dungeonEntityCulling }

    private val everywhereDropdown by DropdownSetting("Everywhere", desc = "Wall culling outside dungeons too.")
    private val wallCulling by BooleanSetting("Behind-Wall Mobs", true, desc = "Hides mobs and props blocked by solid walls everywhere, even outside dungeons.").withDependency { everywhereDropdown }

    @JvmField var dungeonCullActive = false
    @JvmField var keepStarredCached = true
    @JvmField var keepTeammatesCached = true
    @JvmField var keepGlowingCached = true
    @JvmField var framePlayer: Entity? = null
    @JvmField var frameCameraEntity: Entity? = null
    private var lastSettingsTick = Long.MIN_VALUE

    init {
        on<TickEvent.End> { syncToEngine() }
    }

    @JvmStatic
    fun beginFrame(player: Entity?, cameraEntity: Entity?, tick: Long = -1L, guiOpen: Boolean = true) {
        framePlayer = player
        frameCameraEntity = cameraEntity
        if (tick >= 0L && tick == lastSettingsTick && !guiOpen && lastSettingsTick != Long.MIN_VALUE) {
            return
        }
        lastSettingsTick = tick
        dungeonCullActive = enabled && dungeonEntityCulling && DungeonUtils.inDungeons && !DungeonUtils.inBoss
        keepStarredCached = keepStarred
        keepTeammatesCached = keepTeammates
        keepGlowingCached = keepGlowing
    }

    override fun onEnable() {
        super.onEnable()
        syncToEngine()
    }

    override fun onDisable() {
        super.onDisable()
        syncToEngine()
    }

    @JvmStatic
    fun syncToEngine() {
        Aeterna.spatialCulling = enabled && wallCulling
    }

    @JvmStatic
    fun isDungeonActive(): Boolean = enabled && dungeonEntityCulling && DungeonUtils.inDungeons && !DungeonUtils.inBoss

    @JvmStatic
    // Aeterna 16^3 static GPU batches.
    fun cullsCell(sectionKey: Long, hasNamedOrGlowing: Boolean): Boolean {
        if (hasNamedOrGlowing || !dungeonCullActive) return false
        if (CullState.cullsChunkColumn(SectionPos.x(sectionKey), SectionPos.z(sectionKey))) {
            CullState.frameEntitiesCulled++
            return true
        }
        return false
    }

    @JvmStatic
    fun cullsBlockEntity(blockEntity: BlockEntity): Boolean {
        if (!dungeonCullActive || CullState.visibleTiles == 0L) return false
        val pos = blockEntity.blockPos
        if (CullState.keepsBlock(pos.x, pos.z)) return false
        CullState.frameEntitiesCulled++
        return true
    }

    @JvmStatic
    // Called from LevelExtractor before frustum/render work.
    fun cullsEntity(entity: Entity): Boolean {
        val tiles = CullState.visibleTiles
        if (!dungeonCullActive || tiles == 0L) return false
        if (entity === framePlayer || entity === frameCameraEntity) return false
        val holder = entity as? io.github.aeterna.CacheHolder
        if (holder == null) return cullsEntityUncached(entity)
        // Tile span + keep-flags are tick/position-stable (EntityVisState); per frame only bit tests and glowing remain.
        val vis = io.github.aeterna.culling.EntityVisState.of(
            entity, holder, entity.level().gameTime, holder.`aeterna$customNameVisible`()
        )
        if (CullState.keepsSpan(tiles, vis.spanX, vis.spanZ)) return false
        if (keepGlowingCached && !EntityVisibilityBridge.disableGlowingCached && entity.isCurrentlyGlowing) return false
        if (!vis.keepFlagsValid) {
            vis.keepTeammate = entity is Player && EntityVisibilityBridge.isDungeonTeammate(entity)
            vis.keepStarred = EntityVisibilityBridge.isStarredOrHighlighted(entity)
            vis.keepFlagsValid = true
        }
        if (keepTeammatesCached && vis.keepTeammate) return false
        if (keepStarredCached && vis.keepStarred) return false
        CullState.frameEntitiesCulled++
        return true
    }

    private fun cullsEntityUncached(entity: Entity): Boolean {
        if (CullState.keepsBlock(entity.blockX, entity.blockZ)) return false
        if (keepGlowingCached && !EntityVisibilityBridge.disableGlowingCached && entity.isCurrentlyGlowing) return false
        if (keepTeammatesCached && entity is Player && EntityVisibilityBridge.isDungeonTeammate(entity)) return false
        if (keepStarredCached && EntityVisibilityBridge.isStarredOrHighlighted(entity)) return false
        CullState.frameEntitiesCulled++
        return true
    }
}
