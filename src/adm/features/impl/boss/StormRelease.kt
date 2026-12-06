package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.ServerUtils
import com.adm.utils.playSoundAtPlayer
import com.adm.utils.toFixed
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.misc.Witherborn
import com.engineerclient.storm.StormCrush
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

// Last Breath into Storm's Purple crush: the s+659 check (stormStart + 660), Storm then at about (98.9, 179.35, 62.45) (ADR M7
// crush 1 medians; x 98.5-102.3, z 62.1-62.6, y 179.1-180.2). Armoured until the check -> the Duplex pair (main's path, 3t behind a
// click's shot: alldata items.shortbow-later-arrows) is timed to land the tick after it; the main arrow goes 3t early.
object StormRelease {
    private val path = ArrowFlight(160)
    private val purple = StormCrush.PILLARS[0]

    private var releaseIn: Double? = null
    private var aimYaw = 0f
    private var aimPitch: Float? = null
    private var aimDist = 0.0
    private val glide = AimRing.Glide()
    var aiming = false
        private set

    fun tick(ding: Boolean, on: Boolean) {
        val player = mc.player
        val start = F7Boss.stormStart
        val now = F7Boss.ticks
        val crush = start?.plus(CRUSH)
        if (!on || player == null || crush == null || now > crush || crush - now > SHOWN || !LastBreathSpeed.holding()) {
            aiming = false; releaseIn = null; aimPitch = null; onPad = false
            return
        }
        aiming = true
        val (sx, sy, sz) = stormAt()
        val box = AABB(sx - HALF, sy - INFLATE, sz - HALF, sx + HALF, sy + HEIGHT + INFLATE, sz + HALF)
        val eye = player.y + if (player.isCrouching) 1.27 else 1.62
        val speed = LastBreathSpeed.speed

        val cy = sy + HEIGHT / 2
        aimYaw = Math.toDegrees(atan2(-(sx - player.x), sz - player.z)).toFloat()
        aimPitch = ArrowFlight.pitchTo(hypot(sx - player.x, sz - player.z), cy - (eye - ArrowFlight.DROP), speed)
        aimDist = sqrt((sx - player.x) * (sx - player.x) + (cy - eye) * (cy - eye) + (sz - player.z) * (sz - player.z))

        // flight of the shot as aimed now, else as aimed at the ring
        path.fly(player.x, eye, player.z, player.yRot, player.xRot, sy - 4, speed)
        var k = arrival(box)
        if (k == null) aimPitch?.let { path.fly(player.x, eye, player.z, aimYaw, it, sy - 4, speed); k = arrival(box) }
        val before = releaseIn
        releaseIn = k?.let { crush + 1 - (it + DUPLEX) - now - ServerUtils.averagePing / 50.0 }
        val left = releaseIn
        if (ding && before != null && left != null && before > 0 && left <= 0) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f)
    }

    // Live once he's been over Purple's square, else where crushes put him. Latched: checking each tick flipped the
    // marker between him and the crush spot whenever he drifted over the square's edge.
    private var onPad = false

    private fun stormAt(): Triple<Double, Double, Double> {
        val storm = mc.level?.entitiesForRendering()?.firstOrNull { it is WitherBoss && it.isAlive && Witherborn.isBoss(it) && it.y > 150 }
        if (storm != null && !onPad && StormCrush.distance(purple, storm.x, storm.z) == 0.0 && storm.y in 175.0..186.0) onPad = true
        if (storm != null && onPad) return Triple(storm.x, storm.y, storm.z)
        return Triple(98.9, 179.35, 62.45)
    }

    private fun arrival(box: AABB): Int? {
        for (k in 1..path.flown) {
            val a = Vec3(path.xs[k - 1], path.ys[k - 1], path.zs[k - 1]); val b = Vec3(path.xs[k], path.ys[k], path.zs[k])
            if (box.contains(b) || box.clip(a, b).isPresent) return k
        }
        return null
    }

    fun render(event: RenderExtractEvent, color: Color) {
        if (!aiming) return
        glide.draw(event, aimYaw, aimPitch, aimDist, color)
    }

    fun countdownText(): String? {
        if (!aiming) return null
        val left = releaseIn ?: return "§5Purple §7out of reach"
        // later releases still land in the stage (crush to 45% HP or 200t)
        return if (left > 0) "${if (left <= 10) "§c" else if (left <= 30) "§e" else "§a"}${(left / 20).toFixed(2)} §7${Math.round(left)}t" else "§a§lNOW"
    }

    private const val CRUSH = 660
    private const val SHOWN = 200
    private const val DUPLEX = 3
    // 1.8 wither 0.9 x 3.5, arrows test the box grown 0.3
    private const val HALF = 0.45 + 0.3
    private const val INFLATE = 0.3
    private const val HEIGHT = 3.5
}
