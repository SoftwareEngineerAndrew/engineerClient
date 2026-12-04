package com.engineerclient.dungeon

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.MessageEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.InvincibilityTimer
import com.adm.features.impl.skyblock.PetDisplay
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.misc.Witherborn
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** Maxor and Storm take damage with their shield down, Goldor once the core opens, Necron with his shield always up. */
internal fun takesDamage(phase: M7Phases, shield: Boolean, coreOpen: Boolean) = when (phase) {
    M7Phases.P1, M7Phases.P2 -> !shield
    M7Phases.P3 -> coreOpen
    M7Phases.P4 -> true
    else -> false
}

private val ABILITY_HIT = Regex("^Your (.+) hit \\d+ enem(?:y|ies) for ([\\d,.]+) damage\\.$")

/** A line for damage you dealt yourself: not your Witherborn's, and not a hit for nothing. */
internal fun abilityHit(line: String): Boolean {
    if (!line.startsWith("Your ")) return false
    val (ability, damage) = ABILITY_HIT.matchEntire(line)?.destructured ?: return false
    return ability != "Witherborn" && damage.any { it in '1'..'9' }
}

/** [look] from [eye] passes within [spread] blocks per block of distance of [box]. */
internal fun aimedAt(eye: Vec3, look: Vec3, box: AABB, range: Double, spread: Double): Boolean {
    val wide = box.inflate(eye.distanceTo(box.center) * spread)
    return wide.contains(eye) || wide.clip(eye, eye.add(look.scale(range))).isPresent
}

private const val BEAM_RANGE = 40.0

/** How far your beam goes before a wall. */
internal fun beamReach(p: LocalPlayer): Double {
    val eye = p.eyePosition
    val end = eye.add(p.lookAngle.scale(BEAM_RANGE))
    return eye.distanceTo(p.level().clip(ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).location)
}

object MaskWarning : Module(
    name = "Mask Warning",
    category = Category.DUNGEON,
    description = "Warns you when you hit a wither in a DPS phase with a mask or Phoenix on. Not during terminals.",
    key = null,
) {
    private val masks by BooleanSetting("Masks", true, desc = "Bonzo's Mask and Spirit Mask.")
    private val phoenix by BooleanSetting("Phoenix", true, desc = "The Phoenix pet.")
    private val title by BooleanSetting("Title", true, desc = "A title naming what to take off.")
    private val repeat by NumberSetting("Repeat", 1f, 0.2..5.0, 0.1f, desc = "Shortest time between warnings.", unit = "s")
    private val sound = SoundOption(this, "block.note_block.pling", 0.5f)

    private const val ARROW_RANGE = 100.0
    /** An arrow lands after you may have turned, and a Terminator's fly apart. */
    private const val ARROW_SPREAD = 0.2
    /** Past an Implosion's reach: a boss is wide and moves. */
    private const val ABILITY_REACH = 12.0

    private var warnedAt = 0L

    init {
        onSend<ServerboundAttackPacket> {
            val id = entityId
            hit { it.id == id }
        }

        // A Mage's left click is a beam when nothing is in reach to hit.
        onSend<ServerboundPunchPacket> {
            val p = mc.player ?: return@onSend
            if (DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.MAGE || !p.mainHandItem.`is`(ItemTags.SWORDS)) return@onSend
            hit { beamHits(it) }
        }

        onReceive<ClientboundSoundPacket> {
            if (sound.value() == SoundEvents.ARROW_HIT_PLAYER) mc.execute { hit { aimed(it, ARROW_RANGE, ARROW_SPREAD) } }
        }

        on<MessageEvent.Chat> {
            if (abilityHit(message)) mc.execute {
                hit { it.boundingBox.distanceToSqr(mc.player!!.position()) <= ABILITY_REACH * ABILITY_REACH || aimed(it, ARROW_RANGE, ARROW_SPREAD) }
            }
        }
    }

    private fun aimed(wither: WitherBoss, range: Double, spread: Double): Boolean {
        val p = mc.player ?: return false
        return aimedAt(p.eyePosition, p.lookAngle, wither.boundingBox, range, spread)
    }

    private fun beamHits(wither: WitherBoss): Boolean {
        val p = mc.player ?: return false
        return aimedAt(p.eyePosition, p.lookAngle, wither.boundingBox, beamReach(p), 0.0)
    }

    private inline fun hit(byYou: (WitherBoss) -> Boolean) {
        val now = System.currentTimeMillis()
        if (now - warnedAt < repeat * 1000) return
        val phase = DungeonUtils.getF7Phase()
        if (phase == M7Phases.Unknown || mc.player == null) return
        val mask = masks && InvincibilityTimer.wearingMask()
        val pet = phoenix && PetDisplay.current?.contains("Phoenix") == true
        if (!mask && !pet) return
        val level = mc.level ?: return
        if (level.entitiesForRendering().none { it is WitherBoss && it.isAlive && Witherborn.isBoss(it) && takesDamage(phase, it.isPowered, F7Boss.coreOpen) && byYou(it) }) return
        warnedAt = now
        if (title) showTitle(if (mask && pet) "&cMask and Phoenix on!" else if (mask) "&cMask on!" else "&cPhoenix on!", 1.0)
        sound.play()
    }
}
