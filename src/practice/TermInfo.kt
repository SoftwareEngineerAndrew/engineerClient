package com.engineerclient.practice

import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import com.engineerclient.ClassDetect
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.p3sim.*
import com.engineerclient.terminals.*
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.*
import java.util.Locale
import kotlin.math.floor
import kotlin.math.round

object TermInfo {
    private class Part(val number: Int, val terminals: Int) {
        var terminalsIn = 0; var leversIn = 0; var deviceIn = false; var gateDown = number == 4
        var prevName = ""; var prevCount = 0; var prevKind = 0
        fun clear() { terminalsIn = 0; leversIn = 0; deviceIn = false; gateDown = number == 4; prevName = ""; prevCount = 0; prevKind = 0 }
    }
    class Left(val section: Int, val terminals: Int, val device: Boolean)

    private val parts = arrayOf(Part(1, 4), Part(2, 5), Part(3, 4), Part(4, 4))
    private val laterDevice = arrayOf(intArrayOf(3, 1, 2), intArrayOf(2, 3), intArrayOf(3))
    @Volatile private var live = -1; @Volatile private var partStart = 0
    @Volatile private var shownText: String? = null; @Volatile var sectionDoneAt = 0L; private set
    @Volatile var coreOpened = false; private set

    fun sectionTime(seconds: Double) = if (P3Sim.inSim && Practice.active) null else shownText?.takeIf { System.currentTimeMillis() - sectionDoneAt <= seconds * 1000 }
    fun sectionNumber(): Int? = if (P3Sim.localSim) (Fight.phase as? GoldorPhase)?.section?.takeIf { it in 1..4 } else livePart()?.number
    fun sectionProgress() = livePart()?.let { it.terminalsIn + it.leversIn + (if (it.deviceIn) 1 else 0) to it.terminals + 3 }
    fun left(): Left? = if (liveSection() == 0) null else livePart()?.takeIf { it.terminalsIn + it.leversIn + (if (it.deviceIn) 1 else 0) == it.prevCount }?.let { Left(it.number, it.terminals - it.terminalsIn, !it.deviceIn) }
    fun deviceDone(n: Int) = n in 1..4 && parts[n - 1].deviceIn
    fun liveSection() = if (!P3Sim.localSim) (if (live in 0..3) live + 1 else 0) else (Fight.phase as? GoldorPhase)?.takeIf { !it.isHolding }?.let { simPart()?.number } ?: 0

    private fun livePart() = if (P3Sim.localSim) simPart() else parts.getOrNull(live)
    private fun simPart(): Part? {
        val g = Fight.phase as? GoldorPhase ?: return null; val n = g.section; if (n !in 1..4) return null
        var terms = 0; var td = 0; var lv = 0; var dev = false
        for (st in g.stations) if (st.section == n) when (st.kind) {
            Station.Kind.TERMINAL -> { terms++; if (st.done) td++ }; Station.Kind.LEVER -> if (st.done) lv++; Station.Kind.DEVICE -> if (st.done) dev = true
        }
        return Part(n, terms).apply { terminalsIn = td; leversIn = lv; deviceIn = dev; prevCount = td + lv + (if (dev) 1 else 0); gateDown = n == 4 || g.gateIsDown(n) }
    }

    private fun clearAll() { parts.forEach { it.clear() }; live = -1; coreOpened = false; P3Terminals.reset() }
    @JvmStatic fun simStart(section: Int) {
        clearAll(); shownText = null; sectionDoneAt = 0L; Recore.simStart(section); P3Progress.simStart(section)
        if (section !in 1..4) return
        for (i in 0 until section - 1) parts[i].apply { terminalsIn = terminals; leversIn = 2; deviceIn = true; gateDown = true }
        live = section - 1; partStart = F7Boss.ticks
    }
    @JvmStatic fun simClearTime() { shownText = null; sectionDoneAt = 0L }
    @JvmStatic fun simSectionTime(ticks: Int) { if (P3Sim.inSim && !Practice.active) { shownText = timeText(ticks); sectionDoneAt = System.currentTimeMillis() } }
    private fun timeText(ticks: Int) = "§5" + String.format(Locale.ROOT, "%.2f", ticks / 20.0)

    fun init() = listen {
        on<LevelEvent.Load> { clearAll(); shownText = null; sectionDoneAt = 0L }
        on<P3Progress.Start> { clearAll(); live = 0; partStart = F7Boss.ticks }
        on<P3Progress.Core> { live = -1; coreOpened = true }
        on<P3Progress.Gate> { livePart()?.gateDown = true }
        on<P3Progress.SectionEnd> {
            if (!P3Sim.inSim) { shownText = timeText(F7Boss.ticks - partStart); sectionDoneAt = System.currentTimeMillis() }
            partStart = F7Boss.ticks; live = P3Progress.section - 1
        }
        on<P3Progress.Done> {
            val p = livePart() ?: return@on; val kind = task.kind.ordinal + 1; val count = task.done
            if (count == p.prevCount) {
                if (task.name == p.prevName) return@on
                if (kind == 3) {
                    if (p.number <= 3) {
                        val order = laterDevice[p.number - 1]
                        parts[order.firstOrNull { !parts[it].deviceIn } ?: order.last()].deviceIn = true
                    }
                    return@on
                }
                if (p.prevKind == 3) p.deviceIn = false
            } else if (count == 2 && p.prevCount == 0) p.deviceIn = true
            else if (count == 1 && kind != 3) p.deviceIn = false
            when (kind) { 1 -> p.terminalsIn++; 2 -> p.leversIn++; 3 -> { if (p.deviceIn && p.number == 2) parts[3].deviceIn = true; p.deviceIn = true } }
            p.prevName = task.name; p.prevCount = count; p.prevKind = kind
        }
    }
}

object TerminalHitboxes {
    private val numbers by lazy { P3Terminals.all.map { it.label.removePrefix("T") } }
    private val FALLBACK_BOXES by lazy { P3Terminals.all.map { AABB(it.at.x - 0.25, it.at.y - 0.355, it.at.z - 0.25, it.at.x + 0.25, it.at.y + 1.995, it.at.z + 0.25) } }
    private val CENTER_SAMPLES = intArrayOf(4, 6, 2, 8)
    private val reachCacheKey = LongArray(17) { Long.MIN_VALUE }; private val reachCacheVal = BooleanArray(17)
    private var reachCacheLevel: Level? = null; private var reachCacheLive = 0

    private fun RenderExtractEvent.drawTerminals() {
        if (!P3Terminals.tracking || !P3Terminals.inFight()) return
        val level = mc.level ?: return; val player = mc.player ?: return
        val live = P3Terminals.liveSection(); if (live == 0) return
        val eye = player.getEyePosition(mc.deltaTracker.getGameTimeDeltaPartialTick(false))
        val reach = player.entityInteractionRange()
        val aimedAt = (mc.hitResult as? EntityHitResult)?.entity?.let { P3Terminals.of(it) } ?: -1
        if (TerminalSection.tracerOn) {
            val clazz = TerminalSection.tracerClass.clazz ?: ClassDetect.myClass()
            val role = clazz?.let { TerminalSection.tracerSet.set.role(it, live) }
            val n = role?.next { P3Terminals.indexOf(live, it).let { idx -> idx >= 0 && P3Terminals.isDone(idx) } }
            val idx = n?.let { P3Terminals.indexOf(live, it) } ?: -1
            if (idx >= 0) P3Terminals.all[idx].at.let { drawTracer(Vec3(it.x, it.y + 0.8, it.z), TerminalSection.tracerColor, depth = false) }
        }
        if (!TerminalSection.hitboxesOn) return
        if (level !== reachCacheLevel || live != reachCacheLive) { reachCacheLevel = level; reachCacheLive = live; reachCacheKey.fill(Long.MIN_VALUE) }
        val eyeKey = (floor(eye.x * 20.0).toLong() and 0xFFFFFL) or ((floor(eye.y * 20.0).toLong() and 0xFFFFFL) shl 20) or ((floor(eye.z * 20.0).toLong() and 0xFFFFFL) shl 40) or ((round(reach * 10.0).toLong() and 0xFL) shl 60)
        for (i in P3Terminals.all.indices) {
            val t = P3Terminals.all[i]; if (t.section < live || P3Terminals.isDone(i)) continue
            var box: AABB? = null; for (e in P3Terminals.stands[i]) if (!e.isRemoved) box = box?.minmax(e.boundingBox) ?: e.boundingBox
            box = box ?: FALLBACK_BOXES[i]
            val aimed = aimedAt == i; val near = aimed || cachedInReach(i, eyeKey, level, player, eye, box, reach)
            val color = if (t.section == live) (if (aimed) TerminalSection.aimColor else if (near) TerminalSection.readyColor else TerminalSection.farColor)
            else (if (aimed) TerminalSection.idleAimColor else if (near) TerminalSection.idleNearColor else TerminalSection.idleColor)
            if (TerminalSection.hitboxFill) drawFilledBox(box, color.withAlpha(color.alphaFloat * 0.2f), depth = !TerminalSection.hitboxWalls)
            drawWireFrameBox(box, color, depth = !TerminalSection.hitboxWalls)
            if (TerminalSection.hitboxNumbers) drawText(numbers[i], Vec3((box.minX + box.maxX) / 2, box.maxY + 0.3, (box.minZ + box.maxZ) / 2), TerminalSection.hitboxNumberSize, !TerminalSection.hitboxWalls)
        }
    }

    private fun cachedInReach(i: Int, eyeKey: Long, level: Level, player: Player, eye: Vec3, box: AABB, reach: Double): Boolean {
        if (box.contains(eye)) return true
        val r2 = reach * reach; val nx = eye.x.coerceIn(box.minX, box.maxX); val ny = eye.y.coerceIn(box.minY, box.maxY); val nz = eye.z.coerceIn(box.minZ, box.maxZ)
        if ((nx - eye.x).let { it * it } + (ny - eye.y).let { it * it } + (nz - eye.z).let { it * it } >= r2) return false
        if (reachCacheKey[i] == eyeKey) return reachCacheVal[i]
        fun clear(px: Double, py: Double, pz: Double): Boolean {
            val d2 = (px - eye.x).let { it * it } + (py - eye.y).let { it * it } + (pz - eye.z).let { it * it }
            if (d2 >= r2) return false
            val hit = level.clip(ClipContext(eye, Vec3(px, py, pz), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            return hit.type == HitResult.Type.MISS || hit.location.distanceToSqr(eye) >= d2 - 1e-6
        }
        val res = if (clear(nx, ny, nz)) true else {
            val e = 1e-3; val x0 = box.minX + e; val y0 = box.minY + e; val z0 = box.minZ + e
            val sx = (box.maxX - box.minX - 2 * e) * 0.5; val sy = (box.maxY - box.minY - 2 * e) / 8.0; val sz = (box.maxZ - box.minZ - 2 * e) * 0.5
            var ok = CENTER_SAMPLES.any { clear(x0 + sx, y0 + sy * it, z0 + sz) }
            if (!ok) loop@ for (ix in 0..2) for (kz in 0..2) for (jy in 0..8)
                if (!(ix == 1 && kz == 1 && jy in CENTER_SAMPLES) && clear(x0 + sx * ix, y0 + sy * jy, z0 + sz * kz)) { ok = true; break@loop }
            ok
        }
        reachCacheKey[i] = eyeKey; reachCacheVal[i] = res; return res
    }

    fun install() = listen({ TerminalSection.hitboxesOn || TerminalSection.tracerOn }) {
        on<RenderExtractEvent> { EngineerClient.safely("terminal hitboxes") { drawTerminals() } }
    }
}
