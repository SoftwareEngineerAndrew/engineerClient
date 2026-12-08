package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import com.engineerclient.storm.StormCrush
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.item.BowItem
import net.minecraft.world.phys.*
import kotlin.math.*

object AimRing {
    private const val RING = 0.55; private const val RING_SEGS = 32; private const val ARM_IN = 0.2; private const val ARM_OUT = 0.85
    private const val DOT = 0.06; private const val DOT_SEGS = 8; private const val LINE = 3f; private const val OUTLINE = 6f
    private const val GLIDE_NS = 50_000_000L; private val SHADOW = Color(0, 0, 0, 0.85f).rgba

    class Glide {
        private var fromYaw = 0f; private var fromPitch = 0f; private var fromDist = 0.0
        private var toYaw = 0f; private var toPitch = 0f; private var toDist = 0.0; private var at = 0L; private var shown = false
        fun draw(event: RenderExtractEvent, yaw: Float, pitch: Float?, dist: Double, color: Color) {
            if (pitch == null) { shown = false; return }
            val now = System.nanoTime()
            if (!shown) { fromYaw = yaw; fromPitch = pitch; fromDist = dist; toYaw = yaw; toPitch = pitch; toDist = dist; at = now; shown = true }
            else if (yaw != toYaw || pitch != toPitch || dist != toDist) {
                val t = progress(now); fromYaw += wrap(toYaw - fromYaw) * t; fromPitch += (toPitch - fromPitch) * t; fromDist += (toDist - fromDist) * t
                toYaw = yaw; toPitch = pitch; toDist = dist; at = now
            }
            val t = progress(now); drawRing(event, fromYaw + wrap(toYaw - fromYaw) * t, fromPitch + (toPitch - fromPitch) * t, fromDist + (toDist - fromDist) * t, color)
        }
        private fun progress(now: Long) = ((now - at) / GLIDE_NS.toFloat()).coerceIn(0f, 1f)
        private fun wrap(d: Float): Float { var x = d % 360f; if (x > 180f) x -= 360f; if (x < -180f) x += 360f; return x }
    }

    private val lines = DoubleArray((RING_SEGS + DOT_SEGS + 4) * 6); private var n = 0
    private var cx = 0.0; private var cy = 0.0; private var cz = 0.0; private var rx = 0.0; private var rz = 0.0; private var ux = 0.0; private var uy = 0.0; private var uz = 0.0

    fun drawRing(event: RenderExtractEvent, yaw: Float, pitch: Float, dist: Double, color: Color) {
        val eye = mc.gameRenderer.mainCamera().position(); val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val fx = -sin(yr) * cos(pr); val fy = -sin(pr); val fz = cos(yr) * cos(pr)
        cx = eye.x + fx * dist; cy = eye.y + fy * dist; cz = eye.z + fz * dist
        val rl = hypot(fz, fx).takeIf { it > 1e-6 } ?: return; rx = -fz / rl; rz = fx / rl; ux = -rz * fy; uy = rz * fx - rx * fz; uz = rx * fy; n = 0
        circle(dist, RING, RING_SEGS); circle(dist, DOT, DOT_SEGS)
        val rin = dist * tan(Math.toRadians(ARM_IN)); val rout = dist * tan(Math.toRadians(ARM_OUT))
        for (i in 0 until 4) { val a = Math.PI / 2 * i; at(rin, a); at(rout, a) }
        event.drawSegments(lines, n, SHADOW, false, OUTLINE); event.drawSegments(lines, n, color.rgba, false, LINE)
    }
    private fun circle(dist: Double, deg: Double, segs: Int) { val r = dist * tan(Math.toRadians(deg)); for (i in 0 until segs) { at(r, 2 * Math.PI * i / segs); at(r, 2 * Math.PI * (i + 1) / segs) } }
    private fun at(r: Double, a: Double) { val c = cos(a); val s = sin(a); lines[n++] = cx + r * (c * rx + s * ux); lines[n++] = cy + r * s * uy; lines[n++] = cz + r * (c * rz + s * uz) }
}

object LastBreathSpeed {
    const val FULL = 2.0
    fun holding() = mc.player?.mainHandItem?.itemId.let { it == "LAST_BREATH" || it == "STARRED_LAST_BREATH" }
    val speed: Double get() = mc.player?.takeIf { it.isUsingItem && holding() }?.let { FULL * BowItem.getPowerForTime(it.ticksUsingItem) } ?: FULL
}

private fun secsColor(t: Double) = "${if (t <= 10) "§c" else if (t <= 30) "§e" else "§a"}${(t / 20).toFixed(2)}"
private fun eyeY() = mc.player!!.let { it.y + if (it.isCrouching) 1.27 else 1.62 }
private fun yawTo(px: Double, pz: Double, tx: Double, tz: Double) = Math.toDegrees(atan2(-(tx - px), tz - pz)).toFloat()
private fun dingIfCrossed(ding: Boolean, before: Double?, now: Double?) { if (ding && before != null && now != null && before > 0 && now <= 0) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f) }

object LastBreathRelease {
    private const val DUPLEX = 3; private const val ARROWS = 2; private const val FULL_DRAW = 20
    private var firstIn: Int? = null; private var drawLeft = -1; private var wasFull = false; private var arrows = 0
    private var aimYaw = 0f; private var aimPitch: Float? = null; private var aimDist = 0.0; private var target: WitherDragonsEnum? = null
    private val path = ArrowFlight(160); val aiming get() = target != null

    fun tick(ding: Boolean) {
        val p = mc.player; val d = if (DungeonUtils.getF7Phase() == M7Phases.P5) WitherDragons.spawnOrder.firstOrNull { it.state == WitherDragonState.SPAWNING && it.timeToSpawn > 0 } ?: WitherDragonsEnum.entries.filter { it.state == WitherDragonState.SPAWNING && it.timeToSpawn > 0 }.minByOrNull { it.timeToSpawn } else null
        if (p == null || d == null || !LastBreathSpeed.holding()) { firstIn = null; aimPitch = null; target = null; return }
        target = d; val s = d.spawnPos; val box = AABB(s.x - 8.0, s.y.toDouble(), s.z - 8.0, s.x + 8.0, s.y + 8.0, s.z + 8.0)
        val eye = eyeY(); val speed = LastBreathSpeed.speed; val need = Math.round(d.timeToSpawn - ServerUtils.averagePing / 100.0).toInt()
        aimYaw = yawTo(p.x, p.z, s.x.toDouble(), s.z.toDouble()); aimDist = sqrt((s.x - p.x) * (s.x - p.x) + (s.y + 4 - eye) * (s.y + 4 - eye) + (s.z - p.z) * (s.z - p.z))
        var most = 0; var off = Double.MAX_VALUE; var best: Float? = null; var top = 0; var latest = 0; var pitch = -89f
        while (pitch <= 30f) {
            path.fly(p.x, eye, p.z, aimYaw, pitch, box.minY, speed)
            var from = -1; var to = -1
            for (k in 1..path.flown) { if (!box.contains(path.xs[k], path.ys[k], path.zs[k])) { if (from >= 0) break else continue }; if (from < 0) from = k; to = k }
            if (from >= 0) {
                val n = (if (need in from..to) 1 else 0) + (if (need - DUPLEX in from..to) 1 else 0); val o = abs((from + to) / 2.0 - need)
                if (n > most || n == most && n > 0 && o < off) { most = n; off = o; best = pitch }
                val can = if (to - from >= DUPLEX) ARROWS else 1; if (can > top || can == top && to > latest) { top = can; latest = to }
            }
            pitch += 0.5f
        }
        aimPitch = best; arrows = most; val before = firstIn; firstIn = if (top == 0) null else need - latest; val now = firstIn
        val drawing = p.isUsingItem; drawLeft = if (drawing) (FULL_DRAW - p.ticksUsingItem).coerceAtLeast(0) else -1
        val full = drawLeft == 0; val open = now != null && now <= 0 && arrows > 0; val opened = before != null && now != null && before > 0 && now <= 0
        if (ding && open && (opened && (full || !drawing) || full && !wasFull)) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f)
        wasFull = full
    }
    fun render(event: RenderExtractEvent, color: Color) { AimRing.drawRing(event, aimYaw, aimPitch ?: return, aimDist, color) }
    fun hudText(): String? {
        val d = target ?: return null; val name = "§${d.colorCode}${d.name}"; val left = firstIn ?: return "$name §7out of reach"
        return when { left > 0 -> "$name §ffirst shot in §e${left}t"; arrows == 0 -> "$name §7out of reach"; drawLeft > 0 -> "$name §fdraw §e${drawLeft}t §7($arrows/$ARROWS at the marker)"; else -> "$name §a§lRELEASE §7($arrows/$ARROWS at the marker)" }
    }
    fun countdownText(): String? {
        val left = firstIn ?: return null
        return when { left > 0 -> "${if (left <= 10) "§c" else if (left <= 30) "§e" else "§a"}${left}t"; arrows == 0 -> null; drawLeft > 0 -> "§e${drawLeft}t"; else -> "§a§lRELEASE §7$arrows/$ARROWS" }
    }
}

object ArrowStack {
    private val plan = StackPlan(); private val lbPlan = StackPlan(); private val path = ArrowFlight(120); private val glide = AimRing.Glide()
    private var runIn = -1; private var lbIn = -1; private var running = false; private var released = false
    private var target: WitherDragonsEnum? = null; private var aimYaw = 0f; private var aimPitch: Float? = null; private var aimDist = 0.0
    val active get() = target != null; val aiming get() = aimPitch != null

    fun tick(timer: Boolean, ding: Boolean, solo: Boolean) {
        val p = mc.player ?: run { reset(); return }; val dragon = if (DungeonUtils.getF7Phase() == M7Phases.P5) WitherDragons.myDragon() else null
        if (dragon == null || dragon.timeToSpawn <= 0) { val alive = target?.takeIf { it.state == WitherDragonState.ALIVE } ?: run { reset(); return }; leadAlive(p.x, p.eyeY, p.z, alive, speedFor(solo)); return }
        if (dragon != target) { reset(); target = dragon }
        val s = dragon.spawnPos; val dx = s.x - p.x; val dz = s.z - p.z; val d = hypot(dx, dz)
        val eye = eyeY(); val start = eye - ArrowFlight.DROP; val half = if (d < 1e-3) 8.0 else 8.0 / max(abs(dx), abs(dz)) * d
        val attr = p.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue ?: 0.1; plan.build(q(s.y - start), q(half), attr)
        val ticks = floor(dragon.timeToSpawn - ServerUtils.averagePing / 50.0).toInt()
        aimAt(p.x, eye, p.z, dragon, speedFor(solo)); if (!timer) return
        if (solo && !released) {
            lbPlan.build(q(s.y - start), q(half), attr, LastBreathSpeed.speed); val tin = lbPlan.tinAt(d); val tout = lbPlan.toutAt(d)
            val lb = if (tin == 0) -1 else ticks - (if (tout - tin >= 2) tout - 1 else tout); val before = lbIn; lbIn = lb
            if (lb == 0 || before > 0 && lb < 0) { released = true; if (ding) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.4f) }
            runIn = if (lb < 0) -1 else plan.plan(ticks, d, lb + 1, false); return
        }
        if (running) return; val before = runIn; runIn = plan.plan(ticks, d, 0, !solo)
        if (runIn == 0 || before > 0 && runIn < 0) { running = true; runIn = 0; if (ding) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f) }
    }
    private fun speedFor(solo: Boolean) = if (solo && !released || LastBreathSpeed.holding()) LastBreathSpeed.speed else ArrowFlight.SPEED
    private fun aimAt(px: Double, eye: Double, pz: Double, d: WitherDragonsEnum, speed: Double) {
        val s = d.spawnPos; val sx = s.x.toDouble(); val sy = s.y.toDouble(); val sz = s.z.toDouble()
        val midYaw = yawTo(px, pz, sx, sz); val midPitch = ArrowFlight.boxPitch(hypot(sx - px, sz - pz), sy - (eye - ArrowFlight.DROP), speed)
        aimDist = sqrt((sx - px) * (sx - px) + (sy + 4 - eye) * (sy + 4 - eye) + (sz - pz) * (sz - pz)); aimYaw = midYaw; aimPitch = midPitch
        val mid = midPitch ?: return; var tYaw = midYaw; var tPitch = mid; var t = 0.0
        repeat(3) {
            val (ox, oy, oz) = glideAt(d, t + ServerUtils.averagePing / 50.0); val tx = sx + ox; val tz = sz + oz; val ty = sy + 4 + oy; val th = hypot(tx - px, tz - pz)
            tYaw = yawTo(px, pz, tx, tz); tPitch = ArrowFlight.pitchTo(th, ty - (eye - ArrowFlight.DROP), speed) ?: return@repeat
            val vh = speed * cos(Math.toRadians(tPitch.toDouble())); t = if (th >= vh / (1 - ArrowFlight.DRAG)) 120.0 else ln(1 - th * (1 - ArrowFlight.DRAG) / vh) / ln(ArrowFlight.DRAG)
        }
        val sides = speed == ArrowFlight.SPEED; var best = Double.MAX_VALUE; var dy = -10f
        while (dy <= 10f) {
            val yaw = midYaw + dy; var dp = -10f
            while (dp <= 10f) {
                val pitch = mid + dp; val cost = sq(wrap(yaw - tYaw) * cos(Math.toRadians(pitch.toDouble()))) + sq((pitch - tPitch).toDouble())
                if (cost < best && crosses(px, eye, pz, yaw, pitch, sx, sy, sz, speed) && (!sides || crosses(px, eye, pz, yaw - 5.5f, pitch, sx, sy, sz, speed) && crosses(px, eye, pz, yaw + 5.5f, pitch, sx, sy, sz, speed))) {
                    best = cost; aimYaw = yaw; aimPitch = pitch
                }
                dp += 0.5f
            }
            dy += 0.5f
        }
    }
    private fun crosses(px: Double, eye: Double, pz: Double, yaw: Float, pitch: Float, sx: Double, sy: Double, sz: Double, speed: Double): Boolean {
        path.fly(px, eye, pz, yaw, pitch, sy - 4, speed)
        for (k in 1..path.flown) if (abs(path.xs[k] - sx) <= 8 && abs(path.zs[k] - sz) <= 8 && path.ys[k] >= sy && path.ys[k] <= sy + 8) return true
        return false
    }
    private fun glideAt(d: WitherDragonsEnum, t: Double): Triple<Double, Double, Double> {
        val pts = GLIDE[d.ordinal]; val i = (t / 5).toInt()
        if (i >= pts.size - 1) { val last = pts[pts.size - 1]; return Triple(last[0], last[1] + 0.1 * (t - (pts.size - 1) * 5), last[2]) }
        val f = t / 5 - i; val a = pts[i]; val b = pts[i + 1]; return Triple(a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f)
    }
    private fun wrap(a: Float): Double { var x = a.toDouble() % 360; if (x > 180) x -= 360; if (x < -180) x += 360; return x }
    private fun sq(v: Double) = v * v
    private fun leadAlive(px: Double, eye: Double, pz: Double, d: WitherDragonsEnum, speed: Double) {
        val e = d.entityUUID?.let { mc.level?.getEntity(it) } ?: run { aimPitch = null; return }
        val vx = e.x - e.xo; val vy = e.y - e.yo; val vz = e.z - e.zo; val ping = ServerUtils.averagePing / 50.0; var t = 0.0
        repeat(3) {
            val tx = e.x + vx * (t + ping); val ty = e.y + 4 + vy * (t + ping); val tz = e.z + vz * (t + ping); val h = hypot(tx - px, tz - pz)
            aimYaw = yawTo(px, pz, tx, tz); aimPitch = ArrowFlight.pitchTo(h, ty - (eye - ArrowFlight.DROP), speed) ?: return; aimDist = sqrt(h * h + (ty - eye) * (ty - eye))
            val vh = speed * cos(Math.toRadians(aimPitch!!.toDouble())); t = if (h >= vh / (1 - ArrowFlight.DRAG)) 120.0 else ln(1 - h * (1 - ArrowFlight.DRAG) / vh) / ln(ArrowFlight.DRAG)
        }
    }
    private fun reset() { target = null; runIn = -1; lbIn = -1; running = false; released = false; aimPitch = null }
    private fun q(v: Double) = Math.round(v * 8) / 8.0
    private fun secs(t: Int) = "${secsColor(t.toDouble())} §7${t}t"
    fun countdownText() = if (target?.state != WitherDragonState.SPAWNING) null else if (lbIn > 0 && !released) "§dLB ${secs(lbIn)}" else if (running) "§a§lRUN" else if (runIn < 0) null else "§eRUN ${secs(runIn)}"
    fun render(event: RenderExtractEvent, color: Color) { glide.draw(event, aimYaw, aimPitch, aimDist, color) }
    private val O = doubleArrayOf(0.0, 0.0, 0.0)
    private val GLIDE = arrayOf(
        arrayOf(O, doubleArrayOf(0.7, 1.0, -0.5), doubleArrayOf(1.7, 2.1, -0.8), doubleArrayOf(2.8, 3.7, -1.3), doubleArrayOf(3.5, 4.5, -1.6), doubleArrayOf(4.0, 4.9, -2.0)),
        arrayOf(O, doubleArrayOf(-0.8, 0.8, 0.5), doubleArrayOf(-2.3, 1.7, 1.1), doubleArrayOf(-3.8, 2.7, 1.5), doubleArrayOf(-5.2, 3.8, 2.3), doubleArrayOf(-6.0, 4.6, 2.5)),
        arrayOf(O, doubleArrayOf(0.0, 0.5, -1.0), doubleArrayOf(-0.5, 0.8, -2.7), doubleArrayOf(-1.0, 1.7, -4.3), doubleArrayOf(-1.0, 2.5, -5.0)),
        arrayOf(O, doubleArrayOf(-0.5, 0.5, 1.2), doubleArrayOf(-1.2, 1.2, 2.8), doubleArrayOf(-1.8, 1.8, 4.5), doubleArrayOf(-2.0, 2.6, 5.0)),
        arrayOf(O, O, O, O),
    )
}

object StormRelease {
    private val path = ArrowFlight(160); private val purple = StormCrush.PILLARS[0]; private val glide = AimRing.Glide()
    private var releaseIn: Double? = null; private var aimYaw = 0f; private var aimPitch: Float? = null; private var aimDist = 0.0
    private var onPad = false; var aiming = false; private set

    fun tick(ding: Boolean, on: Boolean) {
        val p = mc.player; val crush = F7Boss.stormStart?.plus(660); val now = F7Boss.ticks
        if (!on || p == null || crush == null || now > crush || crush - now > 200 || !LastBreathSpeed.holding()) { aiming = false; releaseIn = null; aimPitch = null; onPad = false; return }
        aiming = true; val storm = mc.level?.entitiesForRendering()?.firstOrNull { it is WitherBoss && it.isAlive && Witherborn.isBoss(it) && it.y > 150 }
        val sx: Double; val sy: Double; val sz: Double
        if (storm != null && !onPad && StormCrush.distance(purple, storm.x, storm.z) == 0.0 && storm.y in 175.0..186.0) onPad = true
        if (storm != null && onPad) { sx = storm.x; sy = storm.y; sz = storm.z } else { sx = 98.9; sy = 179.35; sz = 62.45 }
        val box = AABB(sx - 0.75, sy - 0.3, sz - 0.75, sx + 0.75, sy + 3.8, sz + 0.75); val eye = eyeY(); val speed = LastBreathSpeed.speed; val cy = sy + 1.75
        aimYaw = yawTo(p.x, p.z, sx, sz); aimPitch = ArrowFlight.pitchTo(hypot(sx - p.x, sz - p.z), cy - (eye - ArrowFlight.DROP), speed)
        aimDist = sqrt((sx - p.x) * (sx - p.x) + (cy - eye) * (cy - eye) + (sz - p.z) * (sz - p.z))
        path.fly(p.x, eye, p.z, p.yRot, p.xRot, sy - 4, speed)
        val k = arrival(box) ?: aimPitch?.let { path.fly(p.x, eye, p.z, aimYaw, it, sy - 4, speed); arrival(box) }
        val before = releaseIn; releaseIn = k?.let { crush + 1 - (it + 3) - now - ServerUtils.averagePing / 50.0 }; dingIfCrossed(ding, before, releaseIn)
    }
    private fun arrival(box: AABB): Int? { for (k in 1..path.flown) { val b = Vec3(path.xs[k], path.ys[k], path.zs[k]); if (box.contains(b) || box.clip(Vec3(path.xs[k - 1], path.ys[k - 1], path.zs[k - 1]), b).isPresent) return k }; return null }
    fun render(event: RenderExtractEvent, color: Color) { if (aiming) glide.draw(event, aimYaw, aimPitch, aimDist, color) }
    fun countdownText() = if (!aiming) null else releaseIn?.let { if (it > 0) "${secsColor(it)} §7${Math.round(it)}t" else "§a§lNOW" } ?: "§5Purple §7out of reach"
}

object StormLastBreath : Module(name = "Storm Last Breath", description = "M7: times a Last Breath so its Duplex arrows hit Storm as Purple crushes him.") {
    private val ding by BooleanSetting("Purple Release Ding", true, desc = "Dings when to release so your Duplex arrow hits Storm as Purple crushes him.")
    private val marker by BooleanSetting("Purple Aim Marker", true, desc = "Ring where to aim at Storm under Purple for your draw.")
    private val color by ColorSetting("Purple Marker Color", Colors.MINECRAFT_DARK_PURPLE, true, desc = "Colour of the Storm ring.")
    private val countdown by HUD("Storm Last Breath Countdown", "Seconds and ticks to the Purple release, ping included.", true, 400, 280, 3f) { ex ->
        if (ex) textDim("§e1.25 §725t", 0, 0, Colors.WHITE) else StormRelease.countdownText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(StormRelease.aiming) }
    private fun inM7() = DungeonUtils.inBoss && DungeonUtils.floor?.let { it.isMM && it.floorNumber == 7 } == true
    private val tick = Runnable { StormRelease.tick(ding && inM7(), inM7()) }
    init { on<TickEvent.Server> { mc.execute(tick) }; on<RenderExtractEvent> { if (marker) StormRelease.render(this, color) } }
}
