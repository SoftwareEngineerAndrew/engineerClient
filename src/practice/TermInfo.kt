package com.engineerclient.practice

import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.terminals.P3Progress
import com.engineerclient.terminals.P3Terminals
import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.engineerclient.p3sim.Fight
import com.engineerclient.p3sim.GoldorPhase
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Practice
import com.engineerclient.p3sim.Station
import java.util.Locale

// P3 sections from Hypixel chat: live section + done items; used by Section Time, Term Progress, Terminals Status, Recore, P3Terminals.
object TermInfo {
    private const val KIND_TERMINAL = 1
    private const val KIND_LEVER = 2
    private const val KIND_DEVICE = 3

    private class Part(val number: Int, val terminals: Int) {
        var terminalsIn = 0
        var leversIn = 0
        var deviceIn = false
        var gateDown = number == 4
        var prevName = ""
        var prevCount = 0
        var prevKind = 0

        fun clear() {
            terminalsIn = 0; leversIn = 0; deviceIn = false; gateDown = number == 4
            prevName = ""; prevCount = 0; prevKind = 0
        }
    }

    private class Shown(val text: String, val at: Long)

    private val parts = arrayOf(Part(1, 4), Part(2, 5), Part(3, 4), Part(4, 4))

    // Device line repeating count belongs to a later section; candidates in order.
    private val laterDevice = arrayOf(intArrayOf(3, 1, 2), intArrayOf(2, 3), intArrayOf(3))

    @Volatile private var live = -1
    @Volatile private var partStart = 0
    @Volatile private var shown: Shown? = null
    @Volatile private var coreOpen = false

    internal var localSimProvider: () -> Boolean = { P3Sim.localSim }
    internal var inSimProvider: () -> Boolean = { P3Sim.inSim }

    val coreOpened: Boolean get() = coreOpen

    val sectionDoneAt: Long get() = shown?.at ?: 0L

    fun sectionTime(seconds: Double): String? {
        if (inSimProvider() && Practice.active) return null
        val s = shown ?: return null
        // read by a stateHash: wallMillis keeps it rehashed every frame while the time can expire
        return if (com.engineerclient.hud.EngineerHudCache.wallMillis() - s.at <= seconds * 1000) s.text else null
    }

    // Sim: number straight from phase (simPart builds whole count); read every t.
    fun sectionNumber(): Int? {
        if (localSimProvider()) return (Fight.phase as? GoldorPhase)?.section?.takeIf { it in 1..4 }
        return livePart()?.number
    }

    class SectionInfo(val section: Int, val levers: Int, val terminals: Int, val terminalsNeeded: Int, val device: Boolean, val gate: Boolean)

    fun isActive(): Boolean =
        if (localSimProvider()) (Fight.phase as? GoldorPhase)?.section in 1..4 else live in 0..3

    fun sectionInfo(): SectionInfo? {
        val p = livePart() ?: return null
        return SectionInfo(p.number, p.leversIn, p.terminalsIn, p.terminals, p.deviceIn, p.gateDown)
    }

    // Packed station counts for localSim with zero allocations: [0..7]=done, [8..15]=needed, [16..23]=levers, [24]=device.
    private fun simCounts(g: GoldorPhase, section: Int): Long {
        var terms = 0L; var done = 0L; var levers = 0L; var device = 0L
        for (st in g.stations) {
            if (st.section != section) continue
            when (st.kind) {
                Station.Kind.TERMINAL -> { terms++; if (st.done) done++ }
                Station.Kind.LEVER -> if (st.done) levers++
                Station.Kind.DEVICE -> if (st.done) device = 1L
            }
        }
        return done or (terms shl 8) or (levers shl 16) or (device shl 24)
    }

    fun infoHash(): Long {
        val levers: Int
        val termsDone: Int
        val termsNeeded: Int
        val device: Int
        val section: Int
        val gate: Boolean
        if (localSimProvider()) {
            val g = Fight.phase as? GoldorPhase ?: return 0L
            val n = g.section
            if (n !in 1..4) return 0L
            val c = simCounts(g, n)
            termsDone = (c and 0xFFL).toInt()
            termsNeeded = ((c ushr 8) and 0xFFL).toInt()
            levers = ((c ushr 16) and 0xFFL).toInt()
            device = ((c ushr 24) and 1L).toInt()
            section = n; gate = n == 4 || g.gateIsDown(n)
        } else {
            val i = live
            if (i !in 0..3) return 0L
            val p = parts[i]
            levers = p.leversIn; termsDone = p.terminalsIn; termsNeeded = p.terminals
            device = if (p.deviceIn) 1 else 0; section = p.number; gate = p.gateDown
        }
        var h = 1L
        h = EngineerHudCache.mix(h, levers)
        h = EngineerHudCache.mix(h, termsDone)
        h = EngineerHudCache.mix(h, termsNeeded)
        h = EngineerHudCache.mix(h, device)
        h = EngineerHudCache.mix(h, section)
        return EngineerHudCache.mix(h, if (gate) 1 else 0)
    }

    fun progressHash(colorProgress: Boolean): Long {
        val done: Int
        val total: Int
        if (localSimProvider()) {
            val g = Fight.phase as? GoldorPhase ?: return 0L
            val n = g.section
            if (n !in 1..4) return 0L
            val c = simCounts(g, n)
            val termsDone = (c and 0xFFL).toInt()
            val termsNeeded = ((c ushr 8) and 0xFFL).toInt()
            val levers = ((c ushr 16) and 0xFFL).toInt()
            val device = ((c ushr 24) and 1L).toInt()
            done = termsDone + levers + device
            total = termsNeeded + 3
        } else {
            val i = live
            if (i !in 0..3) return 0L
            val p = parts[i]
            done = p.terminalsIn + p.leversIn + (if (p.deviceIn) 1 else 0)
            total = p.terminals + 3
        }
        return EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, done), total), if (colorProgress) 1 else 0)
    }

    fun sectionProgress(): Pair<Int, Int>? {
        val p = livePart() ?: return null
        return p.terminalsIn + p.leversIn + (if (p.deviceIn) 1 else 0) to p.terminals + 3
    }

    class Left(val section: Int, val terminals: Int, val device: Boolean)

    // Live section's remaining terms+device; null if lines don't sum to count (missed some).
    fun left(): Left? {
        if (liveSection() == 0) return null
        val p = livePart() ?: return null
        if (p.terminalsIn + p.leversIn + (if (p.deviceIn) 1 else 0) != p.prevCount) return null
        return Left(p.number, p.terminals - p.terminalsIn, !p.deviceIn)
    }

    fun deviceDone(n: Int): Boolean = n in 1..4 && parts[n - 1].deviceIn

    fun liveSection(): Int {
        if (!localSimProvider()) return if (live in 0..3) live + 1 else 0
        val g = Fight.phase as? GoldorPhase ?: return 0
        if (g.isHolding) return 0
        return simPart()?.number ?: 0
    }

    private fun livePart(): Part? {
        if (localSimProvider()) return simPart()
        val i = live
        return if (i in 0..3) parts[i] else null
    }

    // Local sim restarts/skips sections w/o chat -> read its state.
    private fun simPart(): Part? {
        val g = Fight.phase as? GoldorPhase ?: return null
        val n = g.section
        if (n !in 1..4) return null
        var terms = 0; var termsDone = 0; var levers = 0; var device = false
        for (st in g.stations) {
            if (st.section != n) continue
            when (st.kind) {
                Station.Kind.TERMINAL -> { terms++; if (st.done) termsDone++ }
                Station.Kind.LEVER -> if (st.done) levers++
                Station.Kind.DEVICE -> if (st.done) device = true
            }
        }
        return Part(n, terms).also {
            it.terminalsIn = termsDone; it.leversIn = levers; it.deviceIn = device
            it.prevCount = termsDone + levers + (if (device) 1 else 0)
            it.gateDown = n == 4 || g.gateIsDown(n)
        }
    }

    private fun clearAll() {
        for (p in parts) p.clear()
        live = -1
        coreOpen = false
        P3Terminals.reset()
    }

    private fun begin() {
        clearAll()
        live = 0
        partStart = F7Boss.ticks
    }

    @JvmStatic
    fun simStart(section: Int) {
        clearAll()
        shown = null
        Recore.simStart(section)
        P3Progress.simStart(section)
        if (section !in 1..4) return
        for (i in 0 until section - 1) {
            val p = parts[i]
            p.terminalsIn = p.terminals; p.leversIn = 2; p.deviceIn = true; p.gateDown = true
        }
        live = section - 1
        partStart = F7Boss.ticks
    }

    @JvmStatic
    fun simClearTime() { shown = null }

    @JvmStatic
    fun simSectionTime(ticks: Int) {
        if (inSimProvider() && !Practice.active) shown = Shown(timeText(ticks), System.currentTimeMillis())
    }

    private fun timeText(ticks: Int) = "§5" + String.format(Locale.ROOT, "%.2f", ticks / 20.0)

    private fun kindOf(k: P3Progress.Kind) = when (k) {
        P3Progress.Kind.Terminal -> KIND_TERMINAL
        P3Progress.Kind.Lever -> KIND_LEVER
        P3Progress.Kind.Device -> KIND_DEVICE
    }

    private fun task(p: Part, name: String, count: Int, kind: Int) {
        if (count == p.prevCount) {
            if (name == p.prevName) return
            if (kind == KIND_DEVICE) {
                if (p.number <= 3) {
                    val order = laterDevice[p.number - 1]
                    var pick = order[order.size - 1]
                    for (j in order) if (!parts[j].deviceIn) { pick = j; break }
                    parts[pick].deviceIn = true
                }
                return
            }
            if (p.prevKind == KIND_DEVICE) p.deviceIn = false
        } else if (count == 2 && p.prevCount == 0) {
            p.deviceIn = true
        } else if (count == 1 && kind != KIND_DEVICE) {
            p.deviceIn = false
        }

        when (kind) {
            KIND_TERMINAL -> p.terminalsIn++
            KIND_LEVER -> p.leversIn++
            KIND_DEVICE -> {
                if (p.deviceIn && p.number == 2) parts[3].deviceIn = true
                p.deviceIn = true
            }
        }
        p.prevName = name; p.prevCount = count; p.prevKind = kind
    }

    private fun sectionEnd(next: Int) {
        // Sim times own sections (simSectionTime).
        if (!inSimProvider()) shown = Shown(timeText(F7Boss.ticks - partStart), System.currentTimeMillis())
        partStart = F7Boss.ticks
        live = next - 1
    }

    fun init() = listen {
        on<LevelEvent.Load> { clearAll(); shown = null }
        // Lever can arrive t before Goldor speaks, already starting terminals.
        on<P3Progress.Start> { begin() }
        on<P3Progress.Core> { live = -1; coreOpen = true }
        on<P3Progress.Gate> { livePart()?.gateDown = true }
        on<P3Progress.SectionEnd> { sectionEnd(P3Progress.section) }
        on<P3Progress.Done> { livePart()?.let { task(it, task.name, task.done, kindOf(task.kind)) } }
    }
}
