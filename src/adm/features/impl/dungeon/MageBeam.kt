package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.adm.utils.Color
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import kotlin.math.sqrt

object MageBeam : Module(
    name = "Mage Beam",
    description = "Replaces the mage beam particles with a custom line."
) {
    private val onlyCancelParticles by BooleanSetting("Only Cancel Particles", false, desc = "Only hide the particles, without drawing a line.")
    private val lineWidth by NumberSetting("Line Width", 2.0, 1.0..10.0, 0.5, desc = "Width of the line.").withDependency { !onlyCancelParticles }
    private val startColor by ColorSetting("Beam Start Color", Color(0, 255, 255), true, desc = "The starting color for the line.").withDependency { !onlyCancelParticles }
    private val endColor by ColorSetting("Beam End Color", Color(0, 255, 255), true, desc = "The ending color for the line.").withDependency { !onlyCancelParticles }
    private val timeToFade by NumberSetting("Beam Time To Fade", 3.0, 0.0..5.0, 0.1, desc = "Time until the line disappears.", unit = "s")

    private const val QUEUE = 1024
    private const val QMASK = QUEUE - 1
    private const val MARKS = 64
    private const val MMASK = MARKS - 1
    private const val MAX_STRIDE = 9
    private const val MIN_POINTS = 9
    private const val RUN_SLOTS = 32
    private const val LINES = 32
    private const val MERGE_TICKS = 5

    // network thread fills queue + marks server-tick ends; game thread drains
    private val queued = arrayOfNulls<ClientboundLevelParticlesPacket>(QUEUE)
    @Volatile private var queueHead = 0
    @Volatile private var queueTail = 0
    private val tickEnd = IntArray(MARKS)
    @Volatile private var markHead = 0
    @Volatile private var markTail = 0
    private val drainTask = Runnable { drain() }
    @Volatile private var sincePing = 0

    private val px = DoubleArray(QUEUE)
    private val py = DoubleArray(QUEUE)
    private val pz = DoubleArray(QUEUE)
    private val owner = IntArray(QUEUE)

    private val runFirst = IntArray(RUN_SLOTS)
    private val runSecond = IntArray(RUN_SLOTS)
    private val runLast = IntArray(RUN_SLOTS)
    private val runSize = IntArray(RUN_SLOTS)
    private var runs = 0

    private val line = DoubleArray(LINES * 6)
    private val lineTick = IntArray(LINES)

    private var lines = 0
    // bumped by setLine/removeLine/forget: the retained beams layer's content version (beams only change on server ticks)
    private var linesVer = 0L
    private val layer = OverlayLayer(OverlayOwner.MAGE_BEAM, "beams")

    private var tick = 0

    init {
        onReceive<ClientboundLevelParticlesPacket> {
            if (particle.type != ParticleTypes.FIREWORK || count != 1 || !DungeonUtils.inDungeons) return@onReceive
            if (xDist != 0f || yDist != 0f || zDist != 0f || xMaxSpeed != 0f || !overrideLimiter || !alwaysShow()) return@onReceive
            val head = queueHead
            if (head - queueTail >= QUEUE) return@onReceive
            queued[head and QMASK] = this
            queueHead = head + 1
            it.cancel()
        }

        onReceive<ClientboundPingPacket> {
            if (id >= 0) return@onReceive
            sincePing = 0
            val m = markHead
            if (m - markTail >= MARKS) tickEnd[(m - 1) and MMASK] = queueHead
            else {
                tickEnd[m and MMASK] = queueHead
                markHead = m + 1
            }
            mc.execute(drainTask)
        }

        on<RenderExtractEvent> {
            if (onlyCancelParticles || lines == 0) return@on
            val from = startColor.rgba
            val to = endColor.rgba
            val width = lineWidth.toFloat()
            layer.draw(this, OverlayKeys.versioned(OverlayKeys.L_MAGE_BEAM, linesVer, OverlayKeys.pack(from, to), width.toRawBits().toLong())) { batch ->
                for (i in 0 until lines) {
                    val o = i * 6
                    batch.segment(line[o], line[o + 1], line[o + 2], line[o + 3], line[o + 4], line[o + 5], from, to, width, true)
                }
            }
        }

        // no pings: drain 1/tick so cancelled particles still become lines
        on<TickEvent.End> {
            if (++sincePing < 3 || markTail != markHead) return@on
            tick++
            fade()
            val start = queueTail
            val end = queueHead
            if (end - start > 0) {
                handleTick(start, end - start)
                queueTail = end
            }
        }

        on<LevelEvent.Load> { forget() }
    }

    override fun onDisable() {
        super.onDisable()
        forget()
    }

    private fun forget() {
        val head = queueHead
        while (queueTail != head) {
            queued[queueTail and QMASK] = null
            queueTail++
        }
        markTail = markHead
        lines = 0
        linesVer++
    }

    private fun drain() {
        while (markTail != markHead) {
            val end = tickEnd[markTail and MMASK]
            tick++
            fade()
            val start = queueTail
            if (end - start > 0) {
                handleTick(start, end - start)
                queueTail = end
            }
            markTail++
        }
    }

    // "fade" = removal after Beam Time To Fade, no alpha ramp: the ADM original always dropped the line at the timeout (setting text:
    // "time until the line disappears"). A ramp would need per-line alpha; the retained layer's tint is per layer (all beams at once).
    private fun fade() {
        val limit = timeToFade / 0.05
        var i = 0
        while (i < lines) {
            if (tick - lineTick[i] > limit) removeLine(i) else i++
        }
    }

    private fun removeLine(i: Int) {
        linesVer++
        val last = --lines
        if (i != last) {
            System.arraycopy(line, last * 6, line, i * 6, 6)
            lineTick[i] = lineTick[last]
        }
    }

    private fun handleTick(start: Int, n: Int) {
        for (k in 0 until n) {
            val p = queued[(start + k) and QMASK]!!
            px[k] = p.x; py[k] = p.y; pz[k] = p.z
            owner[k] = -1
        }

        runs = 0
        for (k in 0 until n) if (!extendRun(k)) openRun(k)

        for (r in 0 until runs) if (runSize[r] >= MIN_POINTS) addSegment(runFirst[r], runLast[r])

        val conn = mc.connection
        for (k in 0 until n) {
            val slot = (start + k) and QMASK
            val p = queued[slot]!!
            queued[slot] = null
            val r = owner[k]
            if (r >= 0 && runSize[r] >= MIN_POINTS) continue
            if (conn != null && !nearLine(px[k], py[k], pz[k])) p.handle(conn)
        }
    }

    private fun dist(a: Int, b: Int): Double {
        val dx = px[a] - px[b]; val dy = py[a] - py[b]; val dz = pz[a] - pz[b]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    // b on segment a..c iff detour adds no length
    private fun between(a: Int, b: Int, c: Int, slack: Double): Boolean =
        dist(a, b) + dist(b, c) <= dist(a, c) + slack

    private fun extendRun(k: Int): Boolean {
        for (r in 0 until runs) {
            if (!between(runFirst[r], runSecond[r], k, 1e-2)) continue
            runLast[r] = k
            runSize[r]++
            owner[k] = r
            return true
        }
        return false
    }

    // beams interleave -> search free pair behind at any stride <= MAX_STRIDE
    private fun openRun(k: Int) {
        if (runs == RUN_SLOTS) return
        for (s in 1..MAX_STRIDE) {
            val b = k - s
            val a = b - s
            if (a < 0) return
            if (owner[a] != -1 || owner[b] != -1 || dist(a, b) < 1e-4 || !between(a, b, k, 1e-3)) continue
            val r = runs++
            runFirst[r] = a; runSecond[r] = b; runLast[r] = k; runSize[r] = 3
            owner[a] = r; owner[b] = r; owner[k] = r
            return
        }
    }

    private fun addSegment(a: Int, b: Int) {
        val ax = px[a]; val ay = py[a]; val az = pz[a]
        val bx = px[b]; val by = py[b]; val bz = pz[b]

        for (i in 0 until lines) {
            if (tick - lineTick[i] > MERGE_TICKS) continue
            val o = i * 6
            val vx = line[o + 3] - line[o]; val vy = line[o + 4] - line[o + 1]; val vz = line[o + 5] - line[o + 2]
            if ((bx - ax) * vx + (by - ay) * vy + (bz - az) * vz <= 0.0) continue
            if (offLine(o, ax, ay, az) >= 0.01 || offLine(o, bx, by, bz) >= 0.01) continue
            setLine(i, line[o], line[o + 1], line[o + 2], bx, by, bz)
            return
        }

        if (lines == LINES) {
            var oldest = 0
            for (i in 1 until lines) if (lineTick[i] < lineTick[oldest]) oldest = i
            removeLine(oldest)
        }
        setLine(lines++, ax, ay, az, bx, by, bz)
    }

    private fun setLine(i: Int, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double) {
        val o = i * 6
        line[o] = x0; line[o + 1] = y0; line[o + 2] = z0
        line[o + 3] = x1; line[o + 4] = y1; line[o + 5] = z1
        lineTick[i] = tick
        linesVer++
    }

    private fun offLine(o: Int, x: Double, y: Double, z: Double): Double {
        val vx = line[o + 3] - line[o]; val vy = line[o + 4] - line[o + 1]; val vz = line[o + 5] - line[o + 2]
        val wx = x - line[o]; val wy = y - line[o + 1]; val wz = z - line[o + 2]
        val cx = wy * vz - wz * vy; val cy = wz * vx - wx * vz; val cz = wx * vy - wy * vx
        return (cx * cx + cy * cy + cz * cz) / (vx * vx + vy * vy + vz * vz)
    }

    private fun offSegment(o: Int, x: Double, y: Double, z: Double): Double {
        val vx = line[o + 3] - line[o]; val vy = line[o + 4] - line[o + 1]; val vz = line[o + 5] - line[o + 2]
        val wx = x - line[o]; val wy = y - line[o + 1]; val wz = z - line[o + 2]
        val len = vx * vx + vy * vy + vz * vz
        val t = if (len == 0.0) 0.0 else ((wx * vx + wy * vy + wz * vz) / len).coerceIn(0.0, 1.0)
        val dx = wx - t * vx; val dy = wy - t * vy; val dz = wz - t * vz
        return dx * dx + dy * dy + dz * dz
    }

    private fun nearLine(x: Double, y: Double, z: Double): Boolean {
        for (i in 0 until lines) if (offSegment(i * 6, x, y, z) < 1.0) return true
        return false
    }
}
