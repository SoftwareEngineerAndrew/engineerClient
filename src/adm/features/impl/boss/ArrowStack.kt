package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.ServerUtils
import com.adm.utils.itemId
import com.adm.utils.playSoundAtPlayer
import com.adm.utils.render.drawSegments
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.adm.utils.toFixed
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.ai.attributes.Attributes
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

object ArrowStack {
    private val plan = StackPlan()
    private val lbPlan = StackPlan()

    // ticks from now; -1: none
    private var runIn = -1
    private var lbIn = -1
    private var running = false
    private var released = false
    private var target: WitherDragonsEnum? = null
    private var aimYaw = 0f
    private var aimPitch: Float? = null
    private var aimDist = 0.0
    val active get() = target != null
    val aiming get() = aimPitch != null

    // timer off: the aim target only
    fun tick(timer: Boolean, ding: Boolean, solo: Boolean) {
        val player = mc.player
        val dragon = if (DungeonUtils.getF7Phase() == M7Phases.P5) WitherDragons.myDragon() else null
        if (player == null) { reset(); return }
        if (dragon == null || dragon.timeToSpawn <= 0) {
            val alive = target?.takeIf { it.state == WitherDragonState.ALIVE }
            if (alive == null) { reset(); return }
            leadAlive(player.x, player.eyeY, player.z, alive, speedFor(solo))
            return
        }
        if (dragon != target) { reset(); target = dragon }

        val s = dragon.spawnPos
        val dx = s.x - player.x; val dz = s.z - player.z
        val d = hypot(dx, dz)
        val start = player.y + (if (player.isCrouching) 1.27 else 1.62) - ArrowFlight.DROP
        // box chord along the approach: 8 / max(|ux|, |uz|)
        val half = if (d < 1e-3) 8.0 else 8.0 / max(abs(dx), abs(dz)) * d
        val attr = player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue ?: 0.1
        plan.build(q(s.y - start), q(half), attr)

        // spawn timer lags the server by ping/2, the click reaches it ping/2 later
        val ticks = floor(dragon.timeToSpawn - ServerUtils.averagePing / 50.0).toInt()
        val speed = speedFor(solo)
        aimAt(player.x, start + ArrowFlight.DROP, player.z, s.x.toDouble(), s.y.toDouble(), s.z.toDouble(), ticks, speed, speed == ArrowFlight.SPEED)
        if (!timer) return
        if (solo && !released) {
            lbPlan.build(q(s.y - start), q(half), attr, LastBreathSpeed.speed)
            val tin = lbPlan.tinAt(d); val tout = lbPlan.toutAt(d)
            // earliest release still in the box at spawn, a tick inside for ping jitter
            val lb = if (tin == 0) -1 else ticks - (if (tout - tin >= 2) tout - 1 else tout)
            val before = lbIn
            lbIn = lb
            if (lb == 0 || before > 0 && lb < 0) {
                released = true
                if (ding) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.4f)
            }
            // bow out a tick after the release
            runIn = if (lb < 0) -1 else plan.plan(ticks, d, lb + 1, false)
            return
        }
        if (running) return
        val before = runIn
        runIn = plan.plan(ticks, d, 0, !solo)
        if (runIn == 0 || before > 0 && runIn < 0) {
            running = true
            runIn = 0
            if (ding) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f)
        }
    }

    private val path = ArrowFlight(MAX_FLIGHT)

    // Pitch putting most arrows (main + Duplex 3/4t behind) in the box on the spawn tick, then nearest the middle of the
    // main's in-box ticks. Early on that's a higher, slower arc; low arc wins ties.
    // Last Breath (its draw) before the solo release or in hand; else the Terminator
    private fun speedFor(solo: Boolean): Double {
        return if (solo && !released || LastBreathSpeed.holding()) LastBreathSpeed.speed else ArrowFlight.SPEED
    }

    private fun aimAt(px: Double, eye: Double, pz: Double, sx: Double, sy: Double, sz: Double, ticks: Int, speed: Double, duplex: Boolean) {
        aimYaw = Math.toDegrees(atan2(-(sx - px), sz - pz)).toFloat()
        var best: Float? = null; var most = 0; var off = Double.MAX_VALUE
        var pitch = 30f
        while (pitch >= -89f) {
            path.fly(px, eye, pz, aimYaw, pitch, sy - 4, speed)
            var n = 0; var from = -1; var to = -1
            for (k in 1..path.flown) {
                if (!inside(k, sx, sy, sz)) { if (from >= 0) break else continue }
                if (from < 0) from = k
                to = k
            }
            if (from >= 0) {
                if (ticks in from..to) n++
                if (duplex && ticks - 3 in from..to) n++
                if (duplex && ticks - 4 in from..to) n++
                val o = abs((from + to) / 2.0 - ticks)
                if (n > most || n == most && n > 0 && o < off) { most = n; off = o; best = pitch }
            }
            pitch -= 0.5f
        }
        // none lands on the tick (spawn too near/far for any arc): the box middle
        aimPitch = best ?: ArrowFlight.pitchTo(hypot(sx - px, sz - pz), sy + 4.0 - (eye - ArrowFlight.DROP), speed)
        aimDist = Math.sqrt((sx - px) * (sx - px) + (sy + 4 - eye) * (sy + 4 - eye) + (sz - pz) * (sz - pz))
    }

    private fun inside(k: Int, sx: Double, sy: Double, sz: Double) =
        abs(path.xs[k] - sx) <= 8 && abs(path.zs[k] - sz) <= 8 && path.ys[k] >= sy && path.ys[k] <= sy + 8

    // Alive: lead the dragon by flight + ping (glide ~0.33/t, then climb 0.1/t: alldata boss.dragons.flight).
    private fun leadAlive(px: Double, eye: Double, pz: Double, d: WitherDragonsEnum, speed: Double) {
        val e = d.entityUUID?.let { mc.level?.getEntity(it) } ?: run { aimPitch = null; return }
        val vx = e.x - e.xo; val vy = e.y - e.yo; val vz = e.z - e.zo
        val ping = ServerUtils.averagePing / 50.0
        var t = 0.0
        repeat(3) {
            val tx = e.x + vx * (t + ping); val ty = e.y + 4 + vy * (t + ping); val tz = e.z + vz * (t + ping)
            val h = hypot(tx - px, tz - pz)
            aimYaw = Math.toDegrees(atan2(-(tx - px), tz - pz)).toFloat()
            aimPitch = ArrowFlight.pitchTo(h, ty - (eye - ArrowFlight.DROP), speed) ?: return
            aimDist = Math.sqrt(h * h + (ty - eye) * (ty - eye))
            // flight ticks to cover h: sum of speed*cos(p)*0.99^k
            val vh = speed * cos(Math.toRadians(aimPitch!!.toDouble()))
            t = if (h >= vh / (1 - ArrowFlight.DRAG)) MAX_FLIGHT.toDouble() else Math.log(1 - h * (1 - ArrowFlight.DRAG) / vh) / Math.log(ArrowFlight.DRAG)
        }
    }

    private fun reset() {
        target = null; runIn = -1; lbIn = -1; running = false; released = false; aimPitch = null
    }

    // build() reuses its table while these stay put
    private fun q(v: Double) = Math.round(v * 8) / 8.0

    fun countdownText(): String? {
        if (target?.state != WitherDragonState.SPAWNING) return null
        if (lbIn > 0 && !released) return "§dLB ${secs(lbIn)}"
        if (running) return "§a§lRUN"
        if (runIn < 0) return null
        return "§eRUN ${secs(runIn)}"
    }

    private fun secs(ticks: Int): String {
        val c = if (ticks <= 10) "§c" else if (ticks <= 30) "§e" else "§a"
        return "$c${(ticks / 20f).toFixed(2)}"
    }

    private val ring = DoubleArray((SEGMENTS + DOT) * 6)

    // where the crosshair goes: a small ring plus a dot, at the aim's distance
    fun render(event: RenderExtractEvent, color: Color) {
        val pitch = aimPitch ?: return
        val player = mc.player ?: return
        val yr = Math.toRadians(aimYaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val fx = -sin(yr) * cos(pr); val fy = -sin(pr); val fz = cos(yr) * cos(pr)
        val dist = aimDist
        val cx = player.x + fx * dist; val cy = player.eyeY + fy * dist; val cz = player.z + fz * dist
        // ring plane: right = f x up, up' = right x f
        var rx = -fz; var rz = fx
        val rl = hypot(rx, rz).takeIf { it > 1e-6 } ?: return
        rx /= rl; rz /= rl
        val ux = -rz * fy; val uy = rz * fx - rx * fz; val uz = rx * fy
        var n = 0
        for ((deg, segs) in RINGS) {
            val r = dist * tan(Math.toRadians(deg))
            for (i in 0 until segs) {
                val a = 2 * Math.PI * i / segs; val b = 2 * Math.PI * (i + 1) / segs
                ring[n++] = cx + r * (cos(a) * rx + sin(a) * ux); ring[n++] = cy + r * sin(a) * uy; ring[n++] = cz + r * (cos(a) * rz + sin(a) * uz)
                ring[n++] = cx + r * (cos(b) * rx + sin(b) * ux); ring[n++] = cy + r * sin(b) * uy; ring[n++] = cz + r * (cos(b) * rz + sin(b) * uz)
            }
        }
        event.drawSegments(ring, n, color.rgba, false, 2f)
    }

    private const val SEGMENTS = 24
    private const val DOT = 8
    private val RINGS = arrayOf(0.45 to SEGMENTS, 0.08 to DOT)
    private const val MAX_FLIGHT = 120
}
