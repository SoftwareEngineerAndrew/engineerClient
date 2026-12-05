package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.utils.modMessage
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import kotlin.math.abs
import kotlin.math.sqrt

// Every party member's arrows into each dragon. Owner: the eye nearest the arrow's add (main arrow 3 ahead, side arrows
// 0.5 under that), else the eye on its line back up to 16 (Duplex, Archer extras); ADR M7 owners resolve this way.
// Hit: removed while still flying inside a live dragon's box (16x8 + one arrow move); stuck arrows don't move.
object DragonArrowHits {
    private class Track(val arrow: Entity, var owner: String?, var age: Int = 0)

    private val tracks = HashMap<Int, Track>()
    private val hits = HashMap<WitherDragonsEnum, HashMap<String, Int>>()

    fun clear() { tracks.clear(); hits.clear() }

    fun add(entity: Entity) {
        if (entity !is AbstractArrow) return
        tracks[entity.id] = Track(entity, ownerNear(entity))
    }

    fun tick() {
        val it = tracks.values.iterator()
        while (it.hasNext()) {
            val t = it.next()
            t.age++
            if (t.owner == null) t.owner = ownerOnLine(t.arrow)
            if (t.age > MAX_AGE || t.owner == null && t.age > 3) it.remove()
        }
    }

    fun remove(entity: Entity) {
        val t = tracks.remove(entity.id) ?: return
        val owner = t.owner ?: return
        val dx = entity.x - entity.xo; val dy = entity.y - entity.yo; val dz = entity.z - entity.zo
        if (dx * dx + dy * dy + dz * dz < MIN_MOVE * MIN_MOVE) return
        val level = mc.level ?: return
        for (d in WitherDragonsEnum.entries) {
            if (d.state != WitherDragonState.ALIVE) continue
            val dragon = d.entityUUID?.let { level.getEntity(it) } as? EnderDragon ?: continue
            if (abs(entity.x - dragon.x) > 8 + REACH || abs(entity.z - dragon.z) > 8 + REACH) continue
            if (entity.y < dragon.y - REACH || entity.y > dragon.y + 8 + REACH) continue
            val m = hits.getOrPut(d) { HashMap() }
            m[owner] = (m[owner] ?: 0) + 1
            return
        }
    }

    // spawns/deaths can come off the netty thread; the tracks live on the client thread
    fun spawned(d: WitherDragonsEnum) = mc.execute { hits.remove(d) }

    fun report(d: WitherDragonsEnum) = mc.execute {
        val m = hits.remove(d) ?: return@execute
        val line = m.entries.sortedByDescending { it.value }.joinToString("§7, ") { "§f${it.key} §e${it.value}" }
        modMessage("§${d.colorCode}${d.name} §7arrows: $line")
    }

    private fun ownerNear(arrow: Entity): String? {
        var best: String? = null; var bd = NEAR
        forEachTeammate { name, ex, ey, ez ->
            val d = dist(arrow.x - ex, arrow.y - ey, arrow.z - ez)
            if (d < bd) { bd = d; best = name }
        }
        return best
    }

    private fun ownerOnLine(arrow: Entity): String? {
        val v = arrow.deltaMovement
        val len = v.length().takeIf { it > 0.5 } ?: return null
        val ux = v.x / len; val uy = v.y / len; val uz = v.z / len
        var best: String? = null; var bp = LINE
        forEachTeammate { name, ex, ey, ez ->
            val wx = ex - arrow.x; val wy = ey - arrow.y; val wz = ez - arrow.z
            val along = -(wx * ux + wy * uy + wz * uz)
            if (along < 0 || along > BACK) return@forEachTeammate
            val p = dist(wx + along * ux, wy + along * uy, wz + along * uz)
            if (p < bp) { bp = p; best = name }
        }
        return best
    }

    private inline fun forEachTeammate(f: (String, Double, Double, Double) -> Unit) {
        val level = mc.level ?: return
        for (p in DungeonUtils.dungeonTeammates) {
            val e = p.entity ?: level.players().firstOrNull { it.gameProfile.name == p.name } ?: continue
            f(p.name, e.x, e.y + e.eyeHeight - ArrowFlight.DROP, e.z)
        }
    }

    private fun dist(x: Double, y: Double, z: Double) = sqrt(x * x + y * y + z * z)

    private const val NEAR = 4.5
    private const val LINE = 1.5
    private const val BACK = 16.0
    private const val REACH = 3.0
    private const val MIN_MOVE = 0.3
    private const val MAX_AGE = 200
}
