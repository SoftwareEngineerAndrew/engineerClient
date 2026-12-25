package com.engineerclient.culling

import adm.ec.events.core.SubscribeWhile
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.skyblock.DungeonUtils
import com.mojang.blaze3d.platform.InputConstants
import io.github.aeterna.Aeterna
import io.github.aeterna.culling.EntityCullPredicate
import io.github.aeterna.culling.SpatialVisibilityCache
import io.github.aeterna.culling.VisWave
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.entity.BlockEntity

object EntityCulling : Module(
    name = "Entity Culling",
    category = Category.PERFORMANCE,
    description = "Skips mobs, stands, and items vanilla would not draw, and those in unseen dungeon rooms.",
    key = InputConstants.UNKNOWN,
    defaultEnabled = true,
) {
    private val dungeonDropdown by DropdownSetting("Dungeon Rooms", desc = "Hides mobs and items in unseen dungeon rooms.")
    private val dungeonEntityCulling by BooleanSetting("Hide Unseen Rooms", true, desc = "Skips unnamed mobs, armor stands, and items inside dungeon rooms you can't see yet. Name tags and mobs in doorways stay.").withDependency { dungeonDropdown }
    private val keepStarred by BooleanSetting("Keep Starred Mobs", true, desc = "Never hides starred (✯) dungeon mobs or their nametags.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val keepTeammates by BooleanSetting("Keep Teammates", true, desc = "Never hides your dungeon teammates.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val keepGlowing by BooleanSetting("Keep Highlighted", true, desc = "Never hides glowing or highlighted mobs.").withDependency { dungeonDropdown && dungeonEntityCulling }

    private val everywhereDropdown by DropdownSetting("Everywhere", desc = "Wall culling outside dungeons too.")
    private val wallRays by BooleanSetting("Behind-Wall Mob Rays", false, desc = "Visible change: also hides unnamed mobs that block rays prove fully behind walls, which Sodium alone would still draw.").withDependency { everywhereDropdown }

    private val hideDropdown by DropdownSetting("Hide Rules", desc = "When Engineer's entity hide rules run.")
    private val hidePerTick by BooleanSetting("Hide Rules Per Tick", true, desc = "Re-run once per tick, packet and setting change instead of every frame. Off = every frame.").withDependency { hideDropdown }
    private val cullBeforeHide by BooleanSetting("Skip Off-Screen", true, desc = "Not run for entities vanilla draws nothing for this frame. Off = run first.").withDependency { hideDropdown }

    private val debugDropdown by DropdownSetting("Diagnostics", desc = "Checks for the culling itself.")
    private val shadowVerify by BooleanSetting("Shadow Verify", false, desc = "Re-checks every skipped entity against vanilla and logs mismatches. Costs FPS.").withDependency { debugDropdown }

    @JvmField var dungeonCullActive = false
    @JvmField var keepStarredCached = true
    @JvmField var keepTeammatesCached = true
    @JvmField var keepGlowingCached = true
    @JvmField var framePlayer: Entity? = null
    @JvmField var frameCameraEntity: Entity? = null
    private var lastSettingsTick = Long.MIN_VALUE

    init {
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
    /** EngineerClient init (after the config load): the engine copy follows every SubscribeWhile.changed(), never polled per tick. */
    fun installEngineSync() {
        syncToEngine()
        SubscribeWhile.onChanged { syncToEngine() }
    }

    fun syncToEngine() {
        Aeterna.spatialCulling = enabled
        Aeterna.wallRayCulling = enabled && wallRays
        VisWave.shadow = enabled && shadowVerify
        // master off = every switch off (the A/B harness randomizes a module's settings only while it is on; the hide rules
        // themselves belong to other modules and run either way, every frame with this off). Skip Off-Screen also needs the
        // spatial skip, which its use site checks.
        SpatialVisibilityCache.ecHidePerTick = enabled && hidePerTick
        SpatialVisibilityCache.cullBeforeHide = enabled && cullBeforeHide
    }

    @JvmStatic
    fun isDungeonActive(): Boolean = enabled && dungeonEntityCulling && DungeonUtils.inDungeons && !DungeonUtils.inBoss

    @JvmStatic
    fun cullsBlockEntity(blockEntity: BlockEntity): Boolean {
        if (!dungeonCullActive || CullState.visibleTiles == 0L) return false
        val pos = blockEntity.blockPos
        if (CullState.keepsBlock(pos.x, pos.z)) return false
        CullState.frameEntitiesCulled++
        return true
    }

    private const val ROOM_SHOWN = 0
    private const val ROOM_HIDDEN = 1
    private const val ROOM_UNKNOWN = 2

    // Every dungeon tile the drawn culling box touches (a mob in a doorway is in both rooms). Off the grid or a box we can't
    // replicate = unknown.
    private fun room(tiles: Long, entity: Entity): Int {
        if (EntityCullPredicate.box(entity) != EntityCullPredicate.VISIBLE) return ROOM_UNKNOWN
        val sx = TileRule.boxSpan(Math.floor(EntityCullPredicate.cMinX).toInt(), Math.floor(EntityCullPredicate.cMaxX).toInt())
        val sz = TileRule.boxSpan(Math.floor(EntityCullPredicate.cMinZ).toInt(), Math.floor(EntityCullPredicate.cMaxZ).toInt())
        if (sx < 0 || sz < 0) return ROOM_UNKNOWN
        return if (CullState.hiddenTableFor(tiles)[sx * CullState.SPANS + sz]) ROOM_HIDDEN else ROOM_SHOWN
    }

    private fun kept(entity: Entity): Boolean {
        if (keepGlowingCached && !EntityVisibilityBridge.disableGlowingCached && entity.isCurrentlyGlowing) return true
        if (keepTeammatesCached && entity is Player && EntityVisibilityBridge.isDungeonTeammate(entity)) return true
        return keepStarredCached && EntityVisibilityBridge.isStarredOrHighlighted(entity)
    }

    // Prefilter, before frustum and render work. Never culls what vanilla draws a name tag for (tags show through walls).
    @JvmStatic
    fun cullsEntity(entity: Entity): Boolean {
        val tiles = CullState.visibleTiles
        if (!dungeonCullActive || tiles == 0L) return false
        if (entity === framePlayer || entity === frameCameraEntity || entity.shouldShowName()) return false
        val room = room(tiles, entity)
        if (room != ROOM_HIDDEN) {
            if (room == ROOM_UNKNOWN) VisWave.inc(VisWave.ROOM_KEPT)
            return false
        }
        if (kept(entity)) return false
        CullState.frameEntitiesCulled++
        return true
    }

    // Chunk Culling prunes hidden rooms from Sodium's graph, so Sodium's entity cull hides everything there: the keep rules
    // win over that (SodiumEntityVisibleMixin, EntityCullPredicate).
    @JvmStatic
    fun keepsInHiddenRoom(entity: Entity): Boolean {
        val tiles = CullState.visibleTiles
        if (tiles == 0L || room(tiles, entity) == ROOM_SHOWN) return false
        return kept(entity)
    }
}
