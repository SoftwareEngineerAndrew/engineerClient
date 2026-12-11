package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.ServerUtils
import com.adm.utils.itemId
import com.adm.utils.playSoundAtPlayer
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
    private val glide = AimRing.Glide()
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
        aimAt(player.x, start + ArrowFlight.DROP, player.z, dragon, speedFor(solo))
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

    // Last Breath (its draw) before the solo release or in hand; else the Terminator
    private fun speedFor(solo: Boolean): Double {
        return if (solo && !released || LastBreathSpeed.holding()) LastBreathSpeed.speed else ArrowFlight.SPEED
    }

    // Low-arc aim whose main arrow (and Duplex, on its path), plus the Terminator's side arrows (yaw +-5.5 deg about the vertical,
    // alldata items.terminator-side-arrows), all cross the spawn box; of those, the one nearest the aim needed just after spawn
    // (the glide, led by flight + ping) -> the least flick when it starts moving. None: box middle.
    private fun aimAt(px: Double, eye: Double, pz: Double, d: WitherDragonsEnum, speed: Double) {
        val s = d.spawnPos
        val sx = s.x.toDouble(); val sy = s.y.toDouble(); val sz = s.z.toDouble()
        val h = hypot(sx - px, sz - pz)
        val midYaw = Math.toDegrees(atan2(-(sx - px), sz - pz)).toFloat()
        val midPitch = ArrowFlight.boxPitch(h, sy - (eye - ArrowFlight.DROP), speed)
        aimDist = sqrt((sx - px) * (sx - px) + (sy + 4 - eye) * (sy + 4 - eye) + (sz - pz) * (sz - pz))
        aimYaw = midYaw; aimPitch = midPitch
        val mid = midPitch ?: return

        // after spawn: where it is a flight + ping into its glide
        var ty = sy + 4; var tYaw = midYaw; var tPitch = mid
        var t = 0.0
        repeat(3) {
            val (ox, oy, oz) = glideAt(d, t + ServerUtils.averagePing / 50.0)
            val tx = sx + ox; val tz = sz + oz; ty = sy + 4 + oy
            val th = hypot(tx - px, tz - pz)
            tYaw = Math.toDegrees(atan2(-(tx - px), tz - pz)).toFloat()
            tPitch = ArrowFlight.pitchTo(th, ty - (eye - ArrowFlight.DROP), speed) ?: return@repeat
            val vh = speed * cos(Math.toRadians(tPitch.toDouble()))
            t = if (th >= vh / (1 - ArrowFlight.DRAG)) MAX_FLIGHT.toDouble() else Math.log(1 - th * (1 - ArrowFlight.DRAG) / vh) / Math.log(ArrowFlight.DRAG)
        }

        val sides = speed == ArrowFlight.SPEED
        var best = Double.MAX_VALUE
        var dy = -SEARCH
        while (dy <= SEARCH) {
            val yaw = midYaw + dy
            var dp = -SEARCH
            while (dp <= SEARCH) {
                val pitch = mid + dp
                val cost = sq(wrap(yaw - tYaw) * cos(Math.toRadians(pitch.toDouble()))) + sq((pitch - tPitch).toDouble())
                if (cost < best && crosses(px, eye, pz, yaw, pitch, sx, sy, sz, speed) &&
                    (!sides || crosses(px, eye, pz, yaw - SIDE, pitch, sx, sy, sz, speed) && crosses(px, eye, pz, yaw + SIDE, pitch, sx, sy, sz, speed))) {
                    best = cost; aimYaw = yaw; aimPitch = pitch
                }
                dp += STEP
            }
            dy += STEP
        }
    }

    private val path = ArrowFlight(MAX_FLIGHT)

    private fun crosses(px: Double, eye: Double, pz: Double, yaw: Float, pitch: Float, sx: Double, sy: Double, sz: Double, speed: Double): Boolean {
        path.fly(px, eye, pz, yaw, pitch, sy - 4, speed)
        for (k in 1..path.flown) if (abs(path.xs[k] - sx) <= 8 && abs(path.zs[k] - sz) <= 8 && path.ys[k] >= sy && path.ys[k] <= sy + 8) return true
        return false
    }

    // alldata boss.dragons.flight: median offsets from the spot every 5t (x, y, z), then still and climbing 0.1/t; purple still to +15
    private fun glideAt(d: WitherDragonsEnum, t: Double): Triple<Double, Double, Double> {
        val pts = GLIDE[d.ordinal]
        val i = (t / 5).toInt()
        if (i >= pts.size - 1) {
            val last = pts[pts.size - 1]
            return Triple(last[0], last[1] + CLIMB * (t - (pts.size - 1) * 5), last[2])
        }
        val f = t / 5 - i
        val a = pts[i]; val b = pts[i + 1]
        return Triple(a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f)
    }

    private fun wrap(a: Float): Double { var x = a.toDouble() % 360; if (x > 180) x -= 360; if (x < -180) x += 360; return x }
    private fun sq(v: Double) = v * v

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

    fun countdownText(label: Boolean): String? {
        if (target?.state != WitherDragonState.SPAWNING) return null
        if (lbIn > 0 && !released) return if (label) "§dLB ${secs(lbIn)}" else secs(lbIn)
        if (running) return "§a§lRUN"
        if (runIn < 0) return null
        return if (label) "§eRUN ${secs(runIn)}" else secs(runIn)
    }

    private fun secs(ticks: Int): String {
        val c = if (ticks <= 10) "§c" else if (ticks <= 30) "§e" else "§a"
        return "$c${(ticks / 20f).toFixed(2)} §7${ticks}t"
    }

    // where the crosshair goes: a small ring plus a dot, at the aim's distance
    fun render(event: RenderExtractEvent, color: Color) {
        glide.draw(event, aimYaw, aimPitch, aimDist, color)
    }

    private const val MAX_FLIGHT = 120
    private const val SIDE = 5.5f
    private const val SEARCH = 10f
    private const val STEP = 0.5f
    private const val CLIMB = 0.1
    private val O = doubleArrayOf(0.0, 0.0, 0.0)
    // ordinal order Red, Orange, Green, Blue, Purple
    private val GLIDE = arrayOf(
        arrayOf(O, doubleArrayOf(0.7, 1.0, -0.5), doubleArrayOf(1.7, 2.1, -0.8), doubleArrayOf(2.8, 3.7, -1.3), doubleArrayOf(3.5, 4.5, -1.6), doubleArrayOf(4.0, 4.9, -2.0)),
        arrayOf(O, doubleArrayOf(-0.8, 0.8, 0.5), doubleArrayOf(-2.3, 1.7, 1.1), doubleArrayOf(-3.8, 2.7, 1.5), doubleArrayOf(-5.2, 3.8, 2.3), doubleArrayOf(-6.0, 4.6, 2.5)),
        arrayOf(O, doubleArrayOf(0.0, 0.5, -1.0), doubleArrayOf(-0.5, 0.8, -2.7), doubleArrayOf(-1.0, 1.7, -4.3), doubleArrayOf(-1.0, 2.5, -5.0)),
        arrayOf(O, doubleArrayOf(-0.5, 0.5, 1.2), doubleArrayOf(-1.2, 1.2, 2.8), doubleArrayOf(-1.8, 1.8, 4.5), doubleArrayOf(-2.0, 2.6, 5.0)),
        arrayOf(O, O, O, O),
    )
}
