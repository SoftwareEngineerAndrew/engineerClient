package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.ServerUtils
import com.adm.utils.playSoundAtPlayer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.adm.utils.toFixed
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

// Stacks Last Breath shots on a dragon's spawn: the aim for a shot released now that is in the box (vanilla 16x8) on the spawn
// tick, main arrow and its one Duplex 3t behind (click's shot, alldata items.shortbow-later-arrows). Long before spawn that's a
// high lob caught coming down, near it a flat shot on the way up. Countdown: to the first release that can still be in the box.
object LastBreathRelease {
    private const val DUPLEX = 3
    private const val ARROWS = 2

    private var firstIn: Double? = null
    private var arrows = 0
    private var aimYaw = 0f
    private var aimPitch: Float? = null
    private var aimDist = 0.0
    private var target: WitherDragonsEnum? = null
    val aiming get() = target != null

    private val path = ArrowFlight(160)

    fun tick(ding: Boolean) {
        val player = mc.player
        val dragon = if (DungeonUtils.getF7Phase() != M7Phases.P5) null
            else WitherDragons.spawnOrder.firstOrNull { it.state == WitherDragonState.SPAWNING && it.timeToSpawn > 0 }
                ?: WitherDragonsEnum.entries.filter { it.state == WitherDragonState.SPAWNING && it.timeToSpawn > 0 }.minByOrNull { it.timeToSpawn }
        if (player == null || dragon == null || !LastBreathSpeed.holding()) {
            firstIn = null; aimPitch = null; target = null
            return
        }
        target = dragon
        val box = box(dragon)
        val eye = player.y + if (player.isCrouching) 1.27 else 1.62
        val speed = LastBreathSpeed.speed
        // release reaches server +ping/2; local timer is ping/2 behind server
        val need = Math.round(dragon.timeToSpawn - ServerUtils.averagePing / 50.0).toInt()
        val c = dragon.spawnPos
        aimYaw = Math.toDegrees(atan2(-(c.x - player.x), c.z - player.z)).toFloat()
        aimDist = sqrt((c.x - player.x) * (c.x - player.x) + (c.y + 4 - eye) * (c.y + 4 - eye) + (c.z - player.z) * (c.z - player.z))

        // per pitch: arrows in the box if released now; latest release tick still getting the most any pitch can
        var most = 0; var off = Double.MAX_VALUE; var best: Float? = null
        var top = 0; var latest = 0
        var pitch = -89f
        while (pitch <= 30f) {
            path.fly(player.x, eye, player.z, aimYaw, pitch, box.minY, speed)
            var from = -1; var to = -1
            for (k in 1..path.flown) {
                if (!box.contains(path.xs[k], path.ys[k], path.zs[k])) { if (from >= 0) break else continue }
                if (from < 0) from = k
                to = k
            }
            if (from >= 0) {
                val n = (if (need in from..to) 1 else 0) + (if (need - DUPLEX in from..to) 1 else 0)
                val o = abs((from + to) / 2.0 - need)
                if (n > most || n == most && n > 0 && o < off) { most = n; off = o; best = pitch }
                val can = if (to - from >= DUPLEX) ARROWS else 1
                if (can > top || can == top && to > latest) { top = can; latest = to }
            }
            pitch += 0.5f
        }
        aimPitch = best
        arrows = most
        val before = firstIn
        firstIn = if (top == 0) null else (need - latest).toDouble()
        val now = firstIn
        if (ding && before != null && now != null && before > 0 && now <= 0) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f)
    }

    fun render(event: RenderExtractEvent, color: Color) {
        AimRing.draw(event, aimYaw, aimPitch ?: return, aimDist, color)
    }

    fun hudText(): String? {
        val dragon = target ?: return null
        val name = "§${dragon.colorCode}${dragon.name}"
        val left = firstIn ?: return "$name §7out of reach"
        return when {
            left > 0 -> "$name §ffirst shot in §e${(left / 20).toFixed(2)}s §7${left.toInt()}t"
            arrows > 0 -> "$name §a§lSHOOT §7($arrows/$ARROWS at the marker)"
            else -> "$name §7out of reach"
        }
    }

    fun countdownText(): String? {
        val left = firstIn ?: return null
        return when {
            left > 0 -> "${if (left <= 20) "§c" else if (left <= 60) "§e" else "§a"}${(left / 20).toFixed(2)} §7${left.toInt()}t"
            arrows > 0 -> "§a§lSHOOT §7$arrows/$ARROWS"
            else -> null
        }
    }

    private fun box(dragon: WitherDragonsEnum): AABB {
        val s = dragon.spawnPos
        return AABB(s.x - 8.0, s.y.toDouble(), s.z - 8.0, s.x + 8.0, s.y + 8.0, s.z + 8.0)
    }
}
