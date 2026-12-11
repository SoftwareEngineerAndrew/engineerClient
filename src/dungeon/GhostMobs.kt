package com.engineerclient.dungeon

import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.render.Visibility
import io.github.aeterna.Aeterna
import io.github.aeterna.Tunables
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import it.unimi.dsi.fastutil.ints.IntList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet

/**
 * Ghost Mobs (glitched / dormant mobs). Validated on all 2,516 lossless runs (agent scan 2026-12-10, scripts
 * scratchpad/dormant): Hypixel spawns far mobs dormant (AddEntity + data / motion / equipment only, raw health, no attributes) and
 * activates them room by room by re-adding the SAME entity id with UpdateAttributes (p50 51 blocks away). A glitched mob is one
 * that is never activated although you stand next to it. Rule, all three:
 *  1. its entity id never received UpdateAttributes since the server first added it (per id: a repeat AddEntity makes a new
 *     object but keeps the memory; cleared only by RemoveEntities or a new level). Per object would have hidden 104k live mobs;
 *  2. this object has been silent since its AddEntity: no move / sync / teleport / head / event / hurt / damage / swing /
 *     attributes packet, no projectile fired by it, and no name stand bound to it (id + 1 / + 3);
 *  3. you have been within Tunables.ghostDwellBlocks for Tunables.ghostDwellTicks consecutive ticks.
 * At 10 blocks / 100 ticks: 12 mobs in 3 of 2,371 runs, 0 with any later activity (all in cleared rooms). Any speaking packet
 * clears the flag (counted as a false positive). Client thread only.
 */
object GhostMobs {
    private val mc: Minecraft get() = Minecraft.getInstance()
    private var tick = 0

    @JvmField var flagged = 0L
    @JvmField var cleared = 0L
    @JvmField var current = 0

    // entity ids that received UpdateAttributes since the server added them (rule 1)
    private val activated = IntOpenHashSet()

    fun install() {
        EventBus.subscribe(this)
        on<TickEvent.End> { tick++; if (judging()) judge() else if (current != 0) clearAll() }
        on<LevelEvent.Load> { current = 0; activated.clear() }
        on<EntityEvent.Remove> { if ((entity as GhostState).`ec$ghost`()) { (entity as GhostState).`ec$ghostSet`(false); current-- } }
    }

    private fun judging() = Visibility.enabled && Visibility.hideGhostMobs && DungeonUtils.inDungeons

    @JvmStatic fun hideActive(): Boolean = current != 0 && Visibility.enabled && Visibility.hideGhostMobs

    @JvmStatic fun isGhost(e: Entity): Boolean = current != 0 && (e as GhostState).`ec$ghost`()

    // Hypixel's name stand sits at mob id + 1 (+ 3 for Withermancers), the pairing HighlightLook uses
    @JvmStatic fun isGhostTag(stand: ArmorStand): Boolean {
        if (current == 0) return false
        val level = stand.level()
        val a = level.getEntity(stand.id - 1)
        if (a is LivingEntity && a !is ArmorStand && (a as GhostState).`ec$ghost`()) return true
        val b = level.getEntity(stand.id - 3)
        return b is LivingEntity && b !is ArmorStand && (b as GhostState).`ec$ghost`()
    }

    @JvmStatic fun hides(e: Entity): Boolean = hideActive() && (if (e is ArmorStand) isGhostTag(e) else isGhost(e))

    // packet kinds stamped per entity (GhostMobPacketsMixin), names for the dump
    const val KIND_ADD = 0; const val KIND_MOVE = 1; const val KIND_HEAD = 2; const val KIND_EVENT = 3; const val KIND_DATA = 4
    const val KIND_SYNC = 5; const val KIND_TELEPORT = 6; const val KIND_MOTION = 7; const val KIND_EQUIPMENT = 8
    const val KIND_ATTRIBUTES = 9; const val KIND_HURT = 10; const val KIND_DAMAGE = 11; const val KIND_ANIMATE = 12
    const val KIND_PROJECTILE = 13
    @JvmField val KIND_NAMES = arrayOf("add", "move", "head", "event", "data", "sync", "teleport", "motion", "equipment", "attributes", "hurt", "damage", "animate", "projectile")

    // kinds that show the server is running the mob. Dormant objects get only add / data / motion / equipment (validation scan).
    const val SPEAK_MASK = (1 shl KIND_MOVE) or (1 shl KIND_HEAD) or (1 shl KIND_EVENT) or (1 shl KIND_SYNC) or (1 shl KIND_TELEPORT) or
        (1 shl KIND_ATTRIBUTES) or (1 shl KIND_HURT) or (1 shl KIND_DAMAGE) or (1 shl KIND_ANIMATE) or (1 shl KIND_PROJECTILE)

    @JvmStatic fun tickNow(): Int = tick

    @JvmStatic fun wasActivated(id: Int): Boolean = activated.contains(id)

    @JvmStatic
    fun heard(level: ClientLevel?, id: Int, kind: Int) {
        // by id even before the entity exists (attributes can come in the same bundle as its add)
        if (kind == KIND_ATTRIBUTES) activated.add(id)
        if (level != null) heard(level.getEntity(id), kind)
    }

    @JvmStatic
    fun added(level: ClientLevel?, id: Int) {
        val e = level?.getEntity(id) ?: return
        heard(e, KIND_ADD)
        // a projectile's add carries its shooter: the shooter is being run by the server
        if (e is Projectile) e.owner?.let { heard(it, KIND_PROJECTILE) }
    }

    @JvmStatic
    fun removed(ids: IntList) {
        for (i in 0 until ids.size) activated.remove(ids.getInt(i))
    }

    @JvmStatic
    fun heard(e: Entity?, kind: Int) {
        if (e == null) return
        val g = e as GhostState
        g.`ec$ghostHeard`(tick, kind)
        if (kind == KIND_ATTRIBUTES) activated.add(e.id)
        if (g.`ec$ghost`() && (1 shl kind) and SPEAK_MASK != 0) {
            g.`ec$ghostSet`(false)
            current--
            cleared++
            val p = mc.player
            Aeterna.LOG.info("[GHOST][CLEAR] id={} type={} kind={} dist={} (the server ran a flagged mob: false positive)",
                e.id, e.type.toShortString(), KIND_NAMES[kind], p?.let { "%.1f".format(Math.sqrt(it.distanceToSqr(e))) } ?: "-")
        }
    }

    private fun candidate(e: Entity) = e is LivingEntity && e !is Player && e !is ArmorStand && e !is Bat

    private fun boundNameStand(e: Entity): Boolean {
        val level = e.level()
        val a = level.getEntity(e.id + 1)
        if (a is ArmorStand && a.hasCustomName()) return true
        val b = level.getEntity(e.id + 3)
        return b is ArmorStand && b.hasCustomName()
    }

    private fun judge() {
        val level = mc.level ?: return
        val p = mc.player ?: return
        val r = Tunables.ghostDwellBlocks
        val rSq = r * r
        val need = Tunables.ghostDwellTicks
        for (e in level.entitiesForRendering()) {
            if (!candidate(e)) continue
            val g = e as GhostState
            if (g.`ec$ghost`()) continue
            if (g.`ec$ghostFirstTick`() < 0 || g.`ec$ghostKinds`() and SPEAK_MASK != 0 || activated.contains(e.id) ||
                p.distanceToSqr(e) >= rSq || boundNameStand(e)) {
                if (g.`ec$ghostDwellSince`() >= 0) g.`ec$ghostSetDwellSince`(-1)
                continue
            }
            val since = g.`ec$ghostDwellSince`()
            if (since < 0) { g.`ec$ghostSetDwellSince`(tick); continue }
            if (tick - since < need) continue
            g.`ec$ghostSet`(true)
            current++
            flagged++
            Aeterna.LOG.info("[GHOST][FLAG] id={} type={} pos={},{},{} dist={} sinceAdd={} dwell={} packets={} kinds={} health={} room={}",
                e.id, e.type.toShortString(), e.blockX, e.blockY, e.blockZ, "%.1f".format(Math.sqrt(p.distanceToSqr(e))),
                tick - g.`ec$ghostFirstTick`(), tick - since, g.`ec$ghostPackets`(), Integer.toBinaryString(g.`ec$ghostKinds`()),
                (e as LivingEntity).health, DungeonUtils.currentRoomName)
        }
    }

    private fun clearAll() {
        mc.level?.entitiesForRendering()?.forEach { (it as GhostState).`ec$ghostSet`(false) }
        current = 0
    }

    @JvmStatic fun line(): String = "Ghost mobs now $current flagged $flagged cleared(false+) $cleared activatedIds ${activated.size}"
}
