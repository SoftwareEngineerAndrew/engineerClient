package com.engineerclient.culling

import com.adm.features.impl.boss.LividSolver
import com.adm.features.impl.m4.M4
import com.adm.features.impl.dungeon.Highlight
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.misc.HighlightLook
import com.engineerclient.misc.ItemHighlight
import com.engineerclient.mixin.ArrowInGroundInvoker
import com.engineerclient.render.ScoreboardNametags
import com.engineerclient.render.Visibility
import com.engineerclient.render.VisHide
import com.engineerclient.skyblock.Arrows
import io.github.aeterna.CacheHolder
import io.github.aeterna.culling.NameTagVisibility
import io.github.aeterna.culling.SpatialVisibilityCache
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import kotlin.math.abs

// Zero-alloc bridge: our visibility rules -> Aeterna hologram/entity fast paths (hidden damage nums, 0HP tags, dying stands, mob dialogue never leak; starred mobs/teammates kept)
object EntityVisibilityBridge {
    private const val FLAG_DEATH_ANIM = 1 shl 0
    private const val FLAG_BLAZE = 1 shl 1
    private const val FLAG_LIVID = 1 shl 2
    private const val FLAG_HIGHLIGHT_TAG = 1 shl 3
    private const val FLAG_DIALOGUE = 1 shl 4
    private const val FLAG_DAMAGE_TAG = 1 shl 5
    private const val FLAG_HIDE_PLAYERS = 1 shl 6
    private const val FLAG_DYING_STAND = 1 shl 7
    private const val FLAG_SHEEP = 1 shl 8
    private const val FLAG_ARROWS = 1 shl 9
    private const val FLAG_ITEM_HIDE = 1 shl 10
    private const val FLAG_M4 = 1 shl 11
    private const val FLAG_GHOST = 1 shl 12

    @JvmField var activeHideMask = 0
    @JvmField var visHideMaskCached = 0
    @JvmField var disableGlowingCached = false
    @JvmField var hideEntityFireCached = false
    @JvmField var visualHashCached = 0
    private var lastSettingsTick = Long.MIN_VALUE

    @JvmStatic
    fun beginFrame(level: ClientLevel?, player: Entity?, cameraEntity: Entity?) {
        beginFrame(level, player, cameraEntity, -1L, true)
    }

    @JvmStatic
    fun beginFrame(level: ClientLevel?, player: Entity?, cameraEntity: Entity?, tick: Long, guiOpen: Boolean) {
        if (tick >= 0L && tick == lastSettingsTick && !guiOpen && lastSettingsTick != Long.MIN_VALUE) {
            return
        }
        lastSettingsTick = tick

        val inDungeons = DungeonUtils.inDungeons
        val inClear = DungeonUtils.inClear
        val inBoss = DungeonUtils.inBoss

        var mask = 0
        if (Visibility.hidesDeathAnimation()) mask = mask or FLAG_DEATH_ANIM
        if (inClear && PuzzleSolvers.enabled) mask = mask or FLAG_BLAZE
        if (inBoss && LividSolver.enabled) mask = mask or FLAG_LIVID
        if (Highlight.enabled) mask = mask or FLAG_HIGHLIGHT_TAG
        if (inDungeons && Visibility.enabled && Visibility.hideMobDialogue) mask = mask or FLAG_DIALOGUE
        if (Visibility.hasAnyTagHideActive()) mask = mask or FLAG_DAMAGE_TAG
        if (Visibility.hidesPlayers()) mask = mask or FLAG_HIDE_PLAYERS
        if (Visibility.hidesDyingArmorStands()) mask = mask or FLAG_DYING_STAND
        if (Visibility.hidesSheep()) mask = mask or FLAG_SHEEP
        if (Arrows.hidesGroundedArrows() || Arrows.hidesOwnArrowsEnabled()) mask = mask or FLAG_ARROWS
        if (ItemHighlight.isHideEnabled()) mask = mask or FLAG_ITEM_HIDE
        if (inBoss && M4.hidesActive()) mask = mask or FLAG_M4
        if (inDungeons && com.engineerclient.dungeon.GhostMobs.hideActive()) mask = mask or FLAG_GHOST
        activeHideMask = mask
        visHideMaskCached = Visibility.entityHideMask()

        val disGlow = Visibility.disablesGlowing()
        val hideFire = Visibility.hidesEntityFire()
        disableGlowingCached = disGlow
        hideEntityFireCached = hideFire

        var vh = 17
        vh = 31 * vh + mask
        vh = 31 * vh + visHideMaskCached
        vh = 31 * vh + (if (Visibility.compactsDamage()) 1 else 0)
        vh = 31 * vh + (if (hideFire) 1 else 0)
        vh = 31 * vh + (if (disGlow) 1 else 0)
        vh = 31 * vh + (if (Visibility.fullbright()) 1 else 0)
        vh = 31 * vh + (if (Visibility.hidesHurt()) 1 else 0)
        vh = 31 * vh + Visibility.armorHideOrdinal()
        vh = 31 * vh + (if (Visibility.noTextShadow()) 1 else 0)
        vh = 31 * vh + (if (Visibility.hidesSheep()) 1 else 0)
        vh = 31 * vh + (if (ScoreboardNametags.tagBackdrop()) 1 else 0)
        vh = 31 * vh + (if (ScoreboardNametags.tagShadow()) 1 else 0)
        vh = 31 * vh + (if (ScoreboardNametags.namesOn()) 1 else 0)
        vh = 31 * vh + (if (Visibility.enabled && Visibility.hideDinnerbone) 1 else 0)
        vh = 31 * vh + (if (Highlight.enabled) 1 else 0)
        vh = 31 * vh + (if (Highlight.hidesNonStarred()) 1 else 0)
        vh = 31 * vh + (if (HighlightLook.isMobHighlightEnabled()) 1 else 0)
        vh = 31 * vh + HighlightLook.tagsModeOrdinal()
        vh = 31 * vh + ScoreboardNametags.fakeName.hashCode()
        if (vh == 0) vh = 1
        visualHashCached = vh
    }

    @JvmStatic fun isDisableGlowing(): Boolean = disableGlowingCached
    @JvmStatic fun isHideEntityFire(): Boolean = hideEntityFireCached
    @JvmStatic fun isHidePlayersActive(): Boolean = (activeHideMask and FLAG_HIDE_PLAYERS) != 0
    @JvmStatic fun visualConfigHash(): Int = visualHashCached

    // vanilla's shouldRender for a prefilter survivor: the prefilter's answer for this epoch, not a second run of the rules
    @JvmStatic
    fun shouldHideForRenderer(entity: Entity): Boolean {
        if (SpatialVisibilityCache.ecHideDecidedThisFrame(entity)) return (entity as CacheHolder).`aeterna$ecHidden`()
        return shouldHideByEngineerClient(entity)
    }

    // Every input is tick-, packet- or setting-driven except Hide Players' range and Early Pickup (SpatialVisibilityCache
    // .bypassesHideCache): a rule reading the camera, partial tick or a clock must join that bypass (EntityVisibilityTest).
    @JvmStatic
    fun shouldHideByEngineerClient(entity: Entity): Boolean {
        // Early Pickup: an item already taken client-side (was a cancellable shouldRender HEAD inject per entity per frame)
        if (entity is ItemEntity && com.engineerclient.secretping.EarlyPickup.hides(entity)) return true
        // Visibility's entity hides (VisHide): a reason recorded at the packet event, hidden while its setting is on
        val vis = visHideMaskCached
        if (vis != 0 && (entity as VisHide.Holder).`ec$visHide`() and vis != 0) return true
        val mask = activeHideMask
        if (mask == 0) return false

        if (entity is ArmorStand) {
            if ((mask and FLAG_GHOST) != 0 && com.engineerclient.dungeon.GhostMobs.isGhostTag(entity)) return true
            if ((mask and FLAG_M4) != 0 && M4.hidesTag(entity)) return true
            if ((mask and FLAG_HIGHLIGHT_TAG) != 0 && Highlight.hidesTag(entity)) return true
            if ((mask and FLAG_DIALOGUE) != 0 && ScoreboardNametags.hidesMobDialogue(entity)) return true
            if ((mask and FLAG_DAMAGE_TAG) != 0 && Visibility.hidesDamageNumber(entity)) return true
            if ((mask and FLAG_BLAZE) != 0 && PuzzleSolvers.shouldHideBlaze(entity)) return true
            if ((mask and FLAG_DYING_STAND) != 0 && entity.isInvisible && entity.hasCustomName()) {
                val owner = entity.level().getEntity(entity.id - 1)
                if (owner is LivingEntity && owner.isDeadOrDying) return true
            }
            return false
        }

        if (entity is Player) {
            if ((mask and FLAG_HIDE_PLAYERS) != 0 && !Visibility.shouldRenderPlayer(entity)) return true
            if ((mask and FLAG_DEATH_ANIM) != 0 && entity.isDeadOrDying) return true
            if ((mask and FLAG_LIVID) != 0 && LividSolver.hidesWrong(entity)) return true
            if ((mask and FLAG_M4) != 0 && M4.hidesMob(entity)) return true
            return false
        }

        if (entity is LivingEntity) {
            if ((mask and FLAG_GHOST) != 0 && com.engineerclient.dungeon.GhostMobs.isGhost(entity)) return true
            if ((mask and FLAG_M4) != 0 && M4.hidesMob(entity)) return true
            if (entity is Sheep && (mask and FLAG_SHEEP) != 0) return true
            if ((mask and FLAG_DEATH_ANIM) != 0 && entity.isDeadOrDying) return true
            if ((mask and FLAG_BLAZE) != 0 && PuzzleSolvers.shouldHideBlaze(entity)) return true
            if ((mask and FLAG_LIVID) != 0 && LividSolver.hidesWrong(entity)) return true
            return false
        }

        if (entity is AbstractArrow && (mask and FLAG_ARROWS) != 0) {
            val inGround = (entity as ArrowInGroundInvoker).`ec$isInGround`()
            return (Arrows.hidesGroundedArrows() && inGround) || Arrows.hidesOwnArrow(entity, inGround)
        }

        if (entity is ItemEntity && (mask and FLAG_ITEM_HIDE) != 0 && ItemHighlight.hides(entity)) return true

        return false
    }

    // Hypixel draws a mob's name on its own armor stand: a starred mob is found through that tag.
    @JvmStatic
    fun isStarredOrHighlighted(entity: Entity): Boolean {
        if (com.engineerclient.dungeon.GhostMobs.hides(entity)) return false
        if (!disableGlowingCached && entity.isCurrentlyGlowing) return true
        if (entity is ArmorStand) {
            if ((activeHideMask and FLAG_HIGHLIGHT_TAG) != 0 && HighlightLook.hidesTag(entity)) return false
            return NameTagVisibility.isStarredEntity(entity, entity.customName)
        }
        if (NameTagVisibility.isStarredEntity(entity, entity.customName)) return true
        return entity is LivingEntity && (starredTagOf(entity, 1) || starredTagOf(entity, 3))
    }

    // Tag entity id = mob id + 1 (+ 3 for Withermancers), standing over the mob (HighlightLook pairs them the same way).
    private fun starredTagOf(mob: Entity, offset: Int): Boolean {
        val tag = mob.level().getEntity(mob.id + offset) as? ArmorStand ?: return false
        if (abs(tag.x - mob.x) >= 1.5 || abs(tag.z - mob.z) >= 1.5) return false
        val dy = tag.y - mob.y
        if (dy < -1.0 || dy > 4.5) return false
        return NameTagVisibility.isStarredEntity(tag, tag.customName)
    }

    @JvmStatic
    fun isDungeonTeammate(entity: Entity): Boolean {
        if (entity !is Player || entity.uuid.version() != 4) return false
        val mates = DungeonUtils.dungeonTeammates
        if (mates.isEmpty()) return false
        val playerName = entity.gameProfile.name
        for (i in mates.indices) {
            if (mates[i].name == playerName) return true
        }
        return false
    }
}
