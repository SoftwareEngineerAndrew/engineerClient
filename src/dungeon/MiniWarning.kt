package com.engineerclient.dungeon

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onSend
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.NameMemo
import com.adm.utils.customData
import com.adm.utils.noControlCodes
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor
import com.engineerclient.adr.ADR
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB
import kotlin.math.abs

private val MINI_TAG = Regex("(?:Lost Adventurer|Frozen Adventurer|Angry Archaeologist|King Midas) ([\\d,.]+)([kMB]?)❤")
private val NUMBER = Regex("[^\\p{L}\\d]*(\\d[\\d,]*)[^\\p{L}\\d]*")

internal fun miniHealth(tag: String): Double? {
    val (number, unit) = MINI_TAG.find(tag)?.destructured ?: return null
    val scale = when (unit) { "k" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
    return number.replace(",", "").toDoubleOrNull()?.times(scale)
}

internal enum class Damage { HIT, FIRE, VENOM }

/** A floating damage number with its § codes: fire is gold, Venomous dark green. */
internal fun damageNumber(text: String): Pair<Damage, Double>? {
    val amount = NUMBER.matchEntire(text.noControlCodes)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: return null
    val kind = when {
        text.startsWith("§6") -> Damage.FIRE
        text.startsWith("§2") -> Damage.VENOM
        else -> Damage.HIT
    }
    return kind to amount
}

/**
 * What fire and Venomous will still do to one miniboss. Both tick every second: fire for 4 s at what its first number
 * said, Venomous for 5 s at a number that only comes up to a second after the beam.
 */
internal class Burn {
    private var beamAt = 0
    private var fire = 0.0
    private var fireAt = -SECOND * 2
    private var venom = 0.0
    private var venomAt = -SECOND * 2

    fun beam(tick: Int, damage: Double, fireAspect: Int, venomous: Boolean) {
        if (late(fireAt, tick)) fire(tick, damage * FIRE_PER_LEVEL * fireAspect)
        if (late(venomAt, tick)) venom = 0.0
        beamAt = tick
        venomAt = tick
        if (venomous) venom += damage * VENOM_PER_BEAM
    }

    fun fire(tick: Int, damage: Double) { fire = damage; fireAt = tick }

    fun venom(tick: Int, damage: Double) { venom = damage; venomAt = tick }

    fun left(tick: Int): Double = left(tick, fire, fireAt, FIRE_TICKS - SECOND / 2) + left(tick, venom, venomAt, VENOM_TICKS)

    private fun left(tick: Int, damage: Double, last: Int, lasts: Int): Double =
        if (late(last, tick)) 0.0 else damage * ((beamAt + lasts - last) / SECOND).coerceAtLeast(0)

    private fun late(last: Int, tick: Int) = tick - last > SECOND + 5

    private companion object {
        const val SECOND = 20
        const val FIRE_TICKS = 80
        const val VENOM_TICKS = 100
        const val FIRE_PER_LEVEL = 0.03
        /** The least a beam added to a Venomous number in recorded F7 runs, until the real one shows. */
        const val VENOM_PER_BEAM = 0.06
    }
}

/** The health a beam left: the tag's own once it has changed, which can be a tick or two after the damage shows. */
internal fun healthAfter(before: Double, tag: Double, dealt: Double) = if (tag != before) tag else before - dealt

object MiniWarning : Module(
    name = "LCM Mini Warning",
    category = Category.DUNGEON,
    description = "As Mage in F7: warns when fire and Venomous won't finish the miniboss you beamed.",
    key = null,
) {
    private val title by BooleanSetting("Title", true, desc = "A title telling you to beam it again.")
    private val sound = SoundOption(this, "block.note_block.pling", 1.5f)

    /** Longest a beam takes to show its damage. */
    private const val BEAM_TICKS = 15
    private const val WATCH_TICKS = 100
    /** Clicks that aren't a beam hit for less. */
    private const val LEAST_BEAM = 100_000.0

    private class Watch(val tag: ArmorStand, var health: Double) {
        val burn = Burn()
        var clickedAt = 0
        var fireAspect = 0
        var venomous = false
        var beamed = false
        var dealt = 0.0
    }

    private val healths = NameMemo { miniHealth(it.string) }
    private val watched = HashMap<Int, Watch>()
    private val counted = IntOpenHashSet()
    private var ticks = 0

    init {
        onSend<ServerboundPunchPacket> { clicked() }

        on<EntityEvent.SetData> {
            val stand = entity as? ArmorStand ?: return@on
            if (watched.isEmpty() || counted.contains(stand.id)) return@on
            val name = stand.customName ?: return@on
            if ('❤' in name.string) return@on
            val watch = watched.values.firstOrNull { near(stand, it.tag) } ?: return@on
            val (kind, damage) = damageNumber(ADR.legacyText(name)) ?: return@on
            counted.add(stand.id)
            watch.dealt += damage
            when (kind) {
                Damage.FIRE -> watch.burn.fire(ticks, damage)
                Damage.VENOM -> watch.burn.venom(ticks, damage)
                Damage.HIT -> if (damage >= LEAST_BEAM && ticks - watch.clickedAt <= BEAM_TICKS) {
                    watch.burn.beam(ticks, damage, watch.fireAspect, watch.venomous)
                    watch.beamed = true
                }
            }
        }

        on<TickEvent.End> {
            if (watched.isNotEmpty()) {
                watched.values.removeIf { done(it) }
                if (watched.isEmpty()) counted.clear()
            }
            ticks++
        }

        on<LevelEvent.Load> { forget() }
    }

    override fun onDisable() {
        super.onDisable()
        forget()
    }

    private fun forget() {
        watched.clear()
        counted.clear()
    }

    private fun clicked() {
        val p = mc.player ?: return
        val level = mc.level ?: return
        if (DungeonUtils.floor != Floor.F7 || !DungeonUtils.inClear || DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.MAGE) return
        val held = p.mainHandItem
        if (!held.`is`(ItemTags.SWORDS)) return
        val reach = beamReach(p)
        for (e in level.entitiesForRendering()) {
            if (e !is ArmorStand) continue
            val name = e.customName ?: continue
            val health = healths[e, name] ?: continue
            // A little wide: it has moved on by the time the beam goes off.
            val body = AABB(e.x - 0.6, e.y - 2.4, e.z - 0.6, e.x + 0.6, e.y, e.z + 0.6)
            if (!aimedAt(p.eyePosition, p.lookAngle, body, reach, 0.0)) continue
            val watch = watched.getOrPut(e.id) { Watch(e, health) }
            val enchants = held.customData.getCompoundOrEmpty("enchantments")
            watch.clickedAt = ticks
            watch.fireAspect = enchants.getIntOr("fire_aspect", 0)
            watch.venomous = enchants.contains("venomous")
        }
    }

    private fun near(number: ArmorStand, tag: ArmorStand) =
        abs(number.x - tag.x) < 2.0 && abs(number.z - tag.z) < 2.0 && number.y - tag.y in -3.5..1.5

    /** Judges a beam on the tick it hits. True once there's nothing more to watch. */
    private fun done(watch: Watch): Boolean {
        val tag = watch.tag
        val health = tag.customName?.let { healths[tag, it] } ?: return true
        if (tag.isRemoved || health <= 0.0 || ticks - watch.clickedAt > WATCH_TICKS) return true
        if (watch.beamed) {
            val after = healthAfter(watch.health, health, watch.dealt)
            if (after > 0.0 && after > watch.burn.left(ticks)) warn()
        }
        watch.health = health
        watch.beamed = false
        watch.dealt = 0.0
        return false
    }

    private fun warn() {
        if (title) showTitle("&cLCM Again!", 1.0)
        sound.play()
    }
}
