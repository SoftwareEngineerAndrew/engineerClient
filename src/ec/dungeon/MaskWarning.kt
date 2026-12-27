package com.engineerclient.dungeon

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.events.core.onSend
import adm.ec.features.impl.dungeon.InvincibilityTimer
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import com.engineerclient.EngineerClient.mc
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

// Damageable: Maxor/Storm shield down; Goldor once core open; Necron always (shield up).
internal fun takesDamage(phase: M7Phases, shield: Boolean, coreOpen: Boolean) = when (phase) {
    M7Phases.P1, M7Phases.P2 -> !shield
    M7Phases.P3 -> coreOpen
    M7Phases.P4 -> true
    else -> false
}

private val ABILITY_HIT = Regex("^Your (.+) hit \\d+ enem(?:y|ies) for ([\\d,.]+) damage\\.$")

// Damage line for your own hit: not your Witherborn's, not a zero hit.
internal fun abilityHit(line: String): Boolean {
    if (!line.startsWith("Your ")) return false
    val (ability, damage) = ABILITY_HIT.matchEntire(line)?.destructured ?: return false
    return ability != "Witherborn" && damage.any { it in '1'..'9' }
}

// look from eye passes within spread blocks per block of distance of box.
internal fun aimedAt(eye: Vec3, look: Vec3, box: AABB, range: Double, spread: Double): Boolean {
    val wide = box.inflate(eye.distanceTo(box.center) * spread)
    return wide.contains(eye) || wide.clip(eye, eye.add(look.scale(range))).isPresent
}

private const val BEAM_RANGE = 40.0

// Beam length before a wall.
internal fun beamReach(p: LocalPlayer): Double {
    val eye = p.eyePosition
    val end = eye.add(p.lookAngle.scale(BEAM_RANGE))
    return eye.distanceTo(p.level().clip(ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).location)
}

object MaskWarning {
    private val dropdown = DropdownSetting("DPS Mask Warning", false, desc = "Warns you when you hit an F7/M7 wither during DPS while wearing a mask or Phoenix pet. Not during terminals.")
    private val warnOn = BooleanSetting("Warn On Wither DPS", false, desc = "Turns on DPS Mask/Phoenix warnings inside Invincibility Timer.").withDependency { dropdown.value }
    private val masks = BooleanSetting("Warn Masks", true, desc = "Warn when Bonzo's Mask or Spirit Mask is equipped.").withDependency { dropdown.value && warnOn.value }
    private val phoenix = BooleanSetting("Warn Phoenix", true, desc = "Warn when Phoenix pet is equipped.").withDependency { dropdown.value && warnOn.value }
    private val title = BooleanSetting("Warn Title", true, desc = "Show a title naming what to take off.").withDependency { dropdown.value && warnOn.value }
    private val repeat = NumberSetting("Warn Repeat", 1f, 0.2..5.0, 0.1f, desc = "Shortest time between warnings.", unit = "s").withDependency { dropdown.value && warnOn.value }
    private var sound: SoundOption? = null

    private const val ARROW_RANGE = 100.0
    // Arrow lands after you may have turned; Terminator arrows spread.
    private const val ARROW_SPREAD = 0.2
    // Beyond Implosion reach: boss wide + moving.
    private const val ABILITY_REACH = 12.0

    private var warnedAt = 0L
    private var installed = false

    fun install() {
        if (installed) return
        installed = true
        val target = adm.ec.features.dungeon.InvincibilityTimer
        target.registerSetting(dropdown)
        target.registerSetting(warnOn)
        target.registerSetting(masks)
        target.registerSetting(phoenix)
        target.registerSetting(title)
        target.registerSetting(repeat)
        sound = SoundOption(target::registerSetting, "block.note_block.pling", 0.5f, prefix = "DPS Mask ", shown = { dropdown.value && warnOn.value })

        onSend<ServerboundAttackPacket> {
            val id = entityId
            hit { it.id == id }
        }

        // Mage left click w/ sword = beam when nothing in reach.
        onSend<ServerboundPunchPacket> {
            val p = mc.player ?: return@onSend
            if (DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.MAGE || !p.mainHandItem.`is`(ItemTags.SWORDS)) return@onSend
            hit { beamHits(it) }
        }

        onReceive<ClientboundSoundPacket> {
            if (sound.value() == SoundEvents.ARROW_HIT_PLAYER) mc.execute { hit { aimed(it, ARROW_RANGE, ARROW_SPREAD) } }
        }

        on<MessageEvent.Chat> {
            if (abilityHit(text)) mc.execute {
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
        if (!adm.ec.features.dungeon.InvincibilityTimer.enabled || !warnOn.value) return
        val now = System.currentTimeMillis()
        if (now - warnedAt < repeat.value * 1000) return
        val phase = F7Boss.phase.takeIf { it != M7Phases.Unknown } ?: DungeonUtils.getF7Phase()
        if (phase == M7Phases.Unknown || mc.player == null) return
        val mask = masks.value && adm.ec.features.dungeon.InvincibilityTimer.wearingMask()
        val pet = phoenix.value && adm.ec.features.player.PetDisplay.lastPetSetting.value.contains("Phoenix", ignoreCase = true)
        if (!mask && !pet) return
        val level = mc.level ?: return
        if (level.entitiesForRendering().none { it is WitherBoss && it.isAlive && Witherborn.isBoss(it) && takesDamage(phase, it.isPowered, F7Boss.coreOpen) && byYou(it) }) return
        warnedAt = now
        if (title.value) showTitle(if (mask && pet) "&cMask and Phoenix on!" else if (mask) "&cMask on!" else "&cPhoenix on!", 1.0)
        sound?.play()
    }
}
