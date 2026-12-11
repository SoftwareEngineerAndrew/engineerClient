package com.engineerclient.dungeon

import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.utils.ServerUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.render.Visibility
import io.github.aeterna.Aeterna
import io.github.aeterna.Tunables
import java.util.function.Predicate
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player

/**
 * Ghost Mobs: a dungeon mob that died while you were out of its tracking range stays on your client, frozen, because Hypixel
 * stops updating far mobs without removing them (1210 scan of 522 lossless captures: thousands of far mobs silent for 1,200 to
 * 6,000+ ticks, never removed). Real mobs always speak again as you come back: 3,464 of 3,464 resumed with rotate_head, at a
 * median 50 blocks, and you never got closer than 32.5 blocks to one before it did. Ghosts never resume: 103 times you came
 * within 8 blocks of one that stayed silent to the end of the run.
 *
 * Rule: last server packet arrived while you were >= ghostFarBlocks away, and you have now been within ghostNearBlocks for
 * ghostGraceTicks (+ ping) with still nothing -> ghost. Any later packet for it clears the flag (counted: a would-be false
 * positive). Client thread only.
 */
object GhostMobs {
    private val mc: Minecraft get() = Minecraft.getInstance()
    private var tick = 0

    @JvmField var flagged = 0L
    @JvmField var cleared = 0L
    @JvmField var current = 0

    private var cachedOriginal: Predicate<Entity>? = null
    private var cachedPick: Predicate<Entity>? = null

    fun install() {
        EventBus.subscribe(this)
        on<TickEvent.End> { tick++; if (judging()) judge() else if (current != 0) clearAll() }
        on<LevelEvent.Load> { current = 0 }
        on<EntityEvent.Remove> { if ((entity as GhostState).`ec$ghost`()) { entity.let { (it as GhostState).`ec$ghostSet`(false) }; current-- } }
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

    @JvmStatic
    fun pickPredicate(original: Predicate<Entity>): Predicate<Entity> {
        if (!hideActive() || !Visibility.ghostMobsUnclickable) return original
        if (original !== cachedOriginal) {
            cachedOriginal = original
            cachedPick = original.and { e -> !hides(e) }
        }
        return cachedPick!!
    }

    // packet kinds stamped per entity (GhostMobPacketsMixin), names for the dump
    const val KIND_ADD = 0; const val KIND_MOVE = 1; const val KIND_HEAD = 2; const val KIND_EVENT = 3; const val KIND_DATA = 4
    const val KIND_SYNC = 5; const val KIND_TELEPORT = 6; const val KIND_MOTION = 7; const val KIND_EQUIPMENT = 8
    const val KIND_ATTRIBUTES = 9; const val KIND_HURT = 10; const val KIND_DAMAGE = 11; const val KIND_ANIMATE = 12
    @JvmField val KIND_NAMES = arrayOf("add", "move", "head", "event", "data", "sync", "teleport", "motion", "equipment", "attributes", "hurt", "damage", "animate")

    @JvmStatic fun tickNow(): Int = tick

    @JvmStatic fun heard(level: ClientLevel?, id: Int, kind: Int) { if (level != null) heard(level.getEntity(id), kind) }

    @JvmStatic
    fun heard(e: Entity?, kind: Int) {
        if (e == null) return
        val p = mc.player
        val far = p != null && p.distanceToSqr(e) >= Tunables.ghostFarBlocks * Tunables.ghostFarBlocks
        val g = e as GhostState
        g.`ec$ghostHeard`(tick, far, kind)
        if (g.`ec$ghost`()) {
            g.`ec$ghostSet`(false)
            current--
            cleared++
            Aeterna.LOG.info("[GHOST][CLEAR] id={} type={} dist={} (a packet arrived for a flagged ghost: it was alive)",
                e.id, e.type.toShortString(), p?.let { "%.1f".format(Math.sqrt(it.distanceToSqr(e))) } ?: "-")
        }
    }

    private fun candidate(e: Entity) = e is LivingEntity && e !is Player && e !is ArmorStand && e !is Bat

    private fun judge() {
        val level = mc.level ?: return
        val p = mc.player ?: return
        val near = Tunables.ghostNearBlocks
        val nearSq = near * near
        val grace = Tunables.ghostGraceTicks + ServerUtils.pingTicks
        for (e in level.entitiesForRendering()) {
            if (!candidate(e)) continue
            val g = e as GhostState
            if (g.`ec$ghost`()) continue
            val heard = g.`ec$ghostHeardTick`()
            if (heard < 0 || !g.`ec$ghostHeardFar`() || tick - heard < grace) continue
            if (p.distanceToSqr(e) >= nearSq) { if (g.`ec$ghostNearSince`() >= 0) g.`ec$ghostSetNearSince`(-1); continue }
            val since = g.`ec$ghostNearSince`()
            if (since < 0) { g.`ec$ghostSetNearSince`(tick); continue }
            if (tick - since < grace) continue
            g.`ec$ghostSet`(true)
            current++
            flagged++
            Aeterna.LOG.info("[GHOST][FLAG] id={} type={} pos={},{},{} dist={} silentTicks={} nearTicks={} room={}",
                e.id, e.type.toShortString(), e.blockX, e.blockY, e.blockZ, "%.1f".format(Math.sqrt(p.distanceToSqr(e))),
                tick - heard, tick - since, DungeonUtils.currentRoomName)
        }
    }

    private fun clearAll() {
        mc.level?.entitiesForRendering()?.forEach { (it as GhostState).`ec$ghostSet`(false) }
        current = 0
    }

    @JvmStatic fun line(): String = "Ghost mobs now $current flagged $flagged cleared(false+) $cleared"
}
