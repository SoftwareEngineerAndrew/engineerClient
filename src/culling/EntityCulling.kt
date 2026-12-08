package com.engineerclient.culling

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.*
import com.adm.features.impl.boss.LividSolver
import com.adm.features.impl.boss.M4
import com.adm.features.impl.dungeon.Highlight
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.misc.HighlightLook
import com.engineerclient.misc.ItemHighlight
import com.engineerclient.mixin.ArrowInGroundInvoker
import com.engineerclient.render.ScoreboardNametags
import com.engineerclient.render.Visibility
import com.engineerclient.skyblock.Arrows
import io.github.aeterna.Aeterna
import io.github.aeterna.culling.NameTagVisibility
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.SectionPos
import net.minecraft.world.entity.*
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.block.entity.BlockEntity

object EntityCulling : Module(
    name = "Entity Culling", category = Category.custom("Performance", 10, 230),
    description = "Hides mobs, stands, and items in unseen dungeon rooms and behind solid walls.", key = null, toggled = true,
) {
    private val dungeonDropdown by DropdownSetting("Dungeon Rooms", desc = "Hides mobs and items in unseen dungeon rooms.")
    private val dungeonEntityCulling by BooleanSetting("Hide Unseen Rooms", true, desc = "Skips mobs, armor stands, and items inside dungeon rooms you can't see yet.").withDependency { dungeonDropdown }
    private val keepStarred by BooleanSetting("Keep Starred Mobs", true, desc = "Never hides starred (✯) dungeon mobs or their nametags.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val keepTeammates by BooleanSetting("Keep Teammates", true, desc = "Never hides your dungeon teammates.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val keepGlowing by BooleanSetting("Keep Highlighted", true, desc = "Never hides glowing or highlighted mobs.").withDependency { dungeonDropdown && dungeonEntityCulling }
    private val everywhereDropdown by DropdownSetting("Everywhere", desc = "Wall culling outside dungeons too.")
    private val wallCulling by BooleanSetting("Behind-Wall Mobs", true, desc = "Hides mobs and props blocked by solid walls everywhere, even outside dungeons.").withDependency { everywhereDropdown }

    @JvmField var dungeonCullActive = false; @JvmField var keepStarredCached = true; @JvmField var keepTeammatesCached = true
    @JvmField var keepGlowingCached = true; @JvmField var framePlayer: Entity? = null; @JvmField var frameCameraEntity: Entity? = null
    private var lastSettingsTick = Long.MIN_VALUE

    init { on<TickEvent.End> { syncToEngine() } }
    override fun onEnable() { super.onEnable(); syncToEngine() }
    override fun onDisable() { super.onDisable(); syncToEngine() }
    @JvmStatic fun syncToEngine() { Aeterna.spatialCulling = enabled && wallCulling }
    @JvmStatic fun isDungeonActive(): Boolean = enabled && dungeonEntityCulling && DungeonUtils.inDungeons && !DungeonUtils.inBoss

    @JvmStatic fun beginFrame(player: Entity?, cameraEntity: Entity?, tick: Long = -1L, guiOpen: Boolean = true) {
        framePlayer = player; frameCameraEntity = cameraEntity
        if (tick >= 0L && tick == lastSettingsTick && !guiOpen && lastSettingsTick != Long.MIN_VALUE) return
        lastSettingsTick = tick
        dungeonCullActive = isDungeonActive()
        keepStarredCached = keepStarred; keepTeammatesCached = keepTeammates; keepGlowingCached = keepGlowing
    }

    @JvmStatic fun cullsCell(sectionKey: Long, hasNamedOrGlowing: Boolean): Boolean =
        !hasNamedOrGlowing && dungeonCullActive && CullState.cullsChunkColumn(SectionPos.x(sectionKey), SectionPos.z(sectionKey)).also { if (it) CullState.frameEntitiesCulled++ }

    @JvmStatic fun cullsBlockEntity(blockEntity: BlockEntity): Boolean =
        dungeonCullActive && CullState.visibleTiles != 0L && !CullState.keepsBlock(blockEntity.blockPos.x, blockEntity.blockPos.z).also { if (it) CullState.frameEntitiesCulled++ }

    @JvmStatic fun cullsEntity(entity: Entity): Boolean {
        if (!dungeonCullActive || CullState.visibleTiles == 0L || entity === framePlayer || entity === frameCameraEntity) return false
        if (CullState.keepsBlock(entity.blockX, entity.blockZ)) return false
        if (keepGlowingCached && !EntityVisibilityBridge.disableGlowingCached && entity.isCurrentlyGlowing) return false
        if (keepTeammatesCached && entity is Player && EntityVisibilityBridge.isDungeonTeammate(entity)) return false
        if (keepStarredCached && EntityVisibilityBridge.isStarredOrHighlighted(entity)) return false
        CullState.frameEntitiesCulled++; return true
    }
}

object EntityVisibilityBridge {
    private const val FLAG_DEATH_ANIM = 1 shl 0; private const val FLAG_BLAZE = 1 shl 1; private const val FLAG_LIVID = 1 shl 2
    private const val FLAG_HIGHLIGHT_TAG = 1 shl 3; private const val FLAG_DIALOGUE = 1 shl 4; private const val FLAG_DAMAGE_TAG = 1 shl 5
    private const val FLAG_HIDE_PLAYERS = 1 shl 6; private const val FLAG_DYING_STAND = 1 shl 7; private const val FLAG_SHEEP = 1 shl 8
    private const val FLAG_ARROWS = 1 shl 9; private const val FLAG_ITEM_HIDE = 1 shl 10; private const val FLAG_M4 = 1 shl 11

    @JvmField var activeHideMask = 0; @JvmField var disableGlowingCached = false
    @JvmField var hideEntityFireCached = false; @JvmField var visualHashCached = 0
    private var lastSettingsTick = Long.MIN_VALUE
    private var frameSeq = 0; private var lastCheckedFrame = -1; private var lastCheckedEntity: Entity? = null; private var lastCheckedResult = false

    @JvmStatic fun beginFrame(level: ClientLevel?, player: Entity?, cameraEntity: Entity?) = beginFrame(level, player, cameraEntity, -1L, true)
    @JvmStatic fun beginFrame(level: ClientLevel?, player: Entity?, cameraEntity: Entity?, tick: Long, guiOpen: Boolean) {
        if (tick >= 0L && tick == lastSettingsTick && !guiOpen && lastSettingsTick != Long.MIN_VALUE) return
        lastSettingsTick = tick
        val inBoss = DungeonUtils.inBoss
        var mask = 0
        if (Visibility.hidesDeathAnimation()) mask = mask or FLAG_DEATH_ANIM
        if (DungeonUtils.inClear && PuzzleSolvers.enabled) mask = mask or FLAG_BLAZE
        if (inBoss && LividSolver.enabled) mask = mask or FLAG_LIVID
        if (Highlight.enabled) mask = mask or FLAG_HIGHLIGHT_TAG
        if (DungeonUtils.inDungeons && Visibility.enabled && Visibility.hideMobDialogue) mask = mask or FLAG_DIALOGUE
        if (Visibility.hasAnyTagHideActive()) mask = mask or FLAG_DAMAGE_TAG
        if (Visibility.hidesPlayers()) mask = mask or FLAG_HIDE_PLAYERS
        if (Visibility.hidesDyingArmorStands()) mask = mask or FLAG_DYING_STAND
        if (Visibility.hidesSheep()) mask = mask or FLAG_SHEEP
        if (Arrows.hidesGroundedArrows() || Arrows.hidesOwnArrowsEnabled()) mask = mask or FLAG_ARROWS
        if (ItemHighlight.isHideEnabled()) mask = mask or FLAG_ITEM_HIDE
        if (inBoss && M4.hidesActive()) mask = mask or FLAG_M4
        activeHideMask = mask
        val disGlow = Visibility.disablesGlowing(); val hideFire = Visibility.hidesEntityFire()
        disableGlowingCached = disGlow; hideEntityFireCached = hideFire
        var vh = 31 * 17 + mask
        fun mix(b: Boolean) { vh = 31 * vh + if (b) 1 else 0 }
        fun mixInt(v: Int) { vh = 31 * vh + v }
        mix(Visibility.compactsDamage()); mix(hideFire); mix(disGlow); mix(Visibility.fullbright()); mix(Visibility.hidesHurt())
        mixInt(Visibility.armorHideOrdinal()); mix(Visibility.noTextShadow()); mix(Visibility.hidesSheep())
        mix(ScoreboardNametags.tagBackdrop()); mix(ScoreboardNametags.tagShadow()); mix(ScoreboardNametags.namesOn())
        mix(Visibility.enabled && Visibility.hideDinnerbone); mix(Highlight.enabled); mix(Highlight.hidesNonStarred())
        mix(HighlightLook.isMobHighlightEnabled()); mixInt(HighlightLook.tagsModeOrdinal()); mixInt(ScoreboardNametags.fakeName.hashCode())
        visualHashCached = if (vh == 0) 1 else vh
        frameSeq++; lastCheckedEntity = null
    }

    @JvmStatic fun isDisableGlowing(): Boolean = disableGlowingCached
    @JvmStatic fun isHideEntityFire(): Boolean = hideEntityFireCached
    @JvmStatic fun isHidePlayersActive(): Boolean = (activeHideMask and FLAG_HIDE_PLAYERS) != 0
    @JvmStatic fun visualConfigHash(): Int = visualHashCached

    @JvmStatic fun shouldHideForRenderer(entity: Entity): Boolean {
        if (lastCheckedFrame == frameSeq && lastCheckedEntity === entity) return lastCheckedResult
        return shouldHideByEngineerClient(entity)
    }

    @JvmStatic fun shouldHideByEngineerClient(entity: Entity): Boolean {
        val result = computeShouldHideByEngineerClient(entity)
        lastCheckedFrame = frameSeq; lastCheckedEntity = entity; lastCheckedResult = result
        return result
    }

    private fun computeShouldHideByEngineerClient(entity: Entity): Boolean {
        val m = activeHideMask; if (m == 0) return false
        return when (entity) {
            is ArmorStand -> ((m and FLAG_M4) != 0 && M4.hidesTag(entity)) ||
                ((m and FLAG_HIGHLIGHT_TAG) != 0 && Highlight.hidesTag(entity)) ||
                ((m and FLAG_DIALOGUE) != 0 && ScoreboardNametags.hidesMobDialogue(entity)) ||
                ((m and FLAG_DAMAGE_TAG) != 0 && Visibility.hidesDamageNumber(entity)) ||
                ((m and FLAG_BLAZE) != 0 && PuzzleSolvers.shouldHideBlaze(entity)) ||
                ((m and FLAG_DYING_STAND) != 0 && entity.isInvisible && entity.hasCustomName() && (entity.level().getEntity(entity.id - 1) as? LivingEntity)?.isDeadOrDying == true)
            is Player -> ((m and FLAG_HIDE_PLAYERS) != 0 && !Visibility.shouldRenderPlayer(entity)) ||
                ((m and FLAG_DEATH_ANIM) != 0 && entity.isDeadOrDying) ||
                ((m and FLAG_LIVID) != 0 && LividSolver.hidesWrong(entity)) ||
                ((m and FLAG_M4) != 0 && M4.hidesMob(entity))
            is LivingEntity -> ((m and FLAG_M4) != 0 && M4.hidesMob(entity)) ||
                (entity is Sheep && (m and FLAG_SHEEP) != 0) ||
                ((m and FLAG_DEATH_ANIM) != 0 && entity.isDeadOrDying) ||
                ((m and FLAG_BLAZE) != 0 && PuzzleSolvers.shouldHideBlaze(entity)) ||
                ((m and FLAG_LIVID) != 0 && LividSolver.hidesWrong(entity))
            is AbstractArrow -> (m and FLAG_ARROWS) != 0 && (entity as ArrowInGroundInvoker).`ec$isInGround`().let { (Arrows.hidesGroundedArrows() && it) || Arrows.hidesOwnArrow(entity, it) }
            is ItemEntity -> (m and FLAG_ITEM_HIDE) != 0 && ItemHighlight.hides(entity)
            else -> false
        }
    }

    @JvmStatic fun isStarredOrHighlighted(entity: Entity): Boolean {
        if (!disableGlowingCached && entity.isCurrentlyGlowing) return true
        if ((activeHideMask and FLAG_HIGHLIGHT_TAG) != 0 && HighlightLook.hidesTag(entity)) return false
        return NameTagVisibility.isStarredEntity(entity, entity.customName)
    }

    @JvmStatic fun isDungeonTeammate(entity: Entity): Boolean =
        entity is Player && entity.uuid.version() == 4 && DungeonUtils.dungeonTeammates.any { it.name == entity.gameProfile.name }
}
