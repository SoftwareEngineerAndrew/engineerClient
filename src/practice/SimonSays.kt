package com.engineerclient.practice

import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.EngineerClient
import com.engineerclient.devices.DevSimonSays
import com.engineerclient.devices.Devices
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import java.util.Random
import java.util.concurrent.ConcurrentHashMap

class SimonSaysDevice(private val io: Io) {
    interface Io {
        fun newSequence(): IntArray
        fun lamp(cell: Int, on: Boolean)
        fun button(cell: Int, up: Boolean, pressed: Boolean)
        fun lampTick(j: Int): Int = 8 * j
        fun opened(round: Int) {}
        fun completed(by: String)
    }
    enum class Start { STARTED, RESET, DROPPED, IGNORED }
    enum class Press { NONE, IDLE, RIGHT, ROUND, WRONG }

    var now = 0L; private set
    private class Job(val at: Long, val gen: Int, val order: Long, val run: () -> Unit)
    private val jobs = ArrayList<Job>(); private var gen = 0; private var order = 0L
    fun after(ticks: Int, run: () -> Unit) { jobs += Job(now + ticks.coerceAtLeast(0), gen, order++, run) }

    var round = 0; private set; var started = false; private set; var done = false; private set
    var sequence = IntArray(MAX_ROUNDS); private set; private var lastStarter = ""
    var accepting = false; private set; var next = 0; private set
    private val lit = BooleanArray(16); private val up = BooleanArray(16); private val downUntil = LongArray(16)
    val shown = ArrayList<Int>(); private var showId = 0
    private val lastPress = HashMap<String, Pair<Long, Double>>(); private val random = Random()

    fun due(): Int? = if (accepting && next < round) sequence[next] else null
    fun pressable(cell: Int) = up[cell] && downUntil[cell] <= now

    fun tick() {
        while (true) {
            val due = jobs.filter { it.at <= now }; if (due.isEmpty()) break
            jobs.removeAll(due.toSet())
            for (j in due.sortedBy { it.order }) if (j.gen == gen) j.run()
        }
        now++
    }

    fun start(who: String, ms: Double, limit: Boolean = true): Start {
        if (done) return Start.IGNORED
        if (limit) {
            val at = ms + random.nextGaussian() * JITTER_MS; val last = lastPress[who]
            if (last != null && (now - last.first <= 0 || (now - last.first == 1L && at - last.second < LIMIT_MS))) return Start.DROPPED
            lastPress[who] = now to at
        }
        if (started) { started = false; round = 0; accepting = false; next = 0; clearLamps(); for (c in 0..15) setButton(c, false); return Start.RESET }
        started = true; lastStarter = who; sequence = io.newSequence()
        after(ROUND_DELAY) { nextRound(lastStarter) }
        return Start.STARTED
    }

    private fun nextRound(by: String) {
        if (done) return
        if (++round > MAX_ROUNDS) {
            done = true; accepting = false; gen++; jobs.clear(); clearLamps()
            for (c in 0..15) setButton(c, false); shown.clear(); io.completed(by); return
        }
        clearLamps(); for (c in 0..15) setButton(c, false); accepting = false; next = 0
        val id = ++showId; shown.clear(); val n = round
        for (j in 0 until n) {
            val light = {
                val cell = sequence[j]; setLamp(cell, true); setButton(cell, false); if (id == showId) shown += cell
                after(io.lampTick(j + 1) - io.lampTick(j)) { setLamp(cell, false) }
            }
            val at = io.lampTick(j); if (at <= 0) light() else after(at, light)
        }
        after(io.lampTick(n) + 10) { buttonsBack(true) }
    }

    fun showRound(n: Int) { if (!done) { sequence = io.newSequence(); round = n - 1; nextRound(lastStarter) } }
    fun buttonsBack(accept: Boolean = false) {
        for (c in 0..15) if (!lit[c]) setButton(c, true)
        if (accept && round >= 1 && !accepting && !done) { accepting = true; io.opened(round) }
    }

    fun press(cell: Int, who: String): Press {
        if (!pressable(cell)) return Press.NONE
        io.button(cell, true, true); downUntil[cell] = now + 3
        after(3) { if (up[cell]) io.button(cell, true, false) }
        if (!accepting || done) return Press.IDLE
        if (cell == sequence[next]) {
            if (++next < round) return Press.RIGHT
            accepting = false; after(NEXT_ROUND_DELAY) { nextRound(who) }; return Press.ROUND
        }
        accepting = false; next = 0; started = false; round = 0
        after(3) { for (c in 0..15) setButton(c, false) }
        return Press.WRONG
    }

    fun clear() {
        gen++; jobs.clear(); round = 0; started = false; done = false; accepting = false; next = 0
        shown.clear(); lastPress.clear(); clearLamps(); for (c in 0..15) setButton(c, false)
    }

    private fun setLamp(cell: Int, on: Boolean) { if (lit[cell] != on) { lit[cell] = on; io.lamp(cell, on) } }
    private fun clearLamps() { for (c in 0..15) setLamp(c, false) }
    private fun setButton(cell: Int, show: Boolean) { if (up[cell] != show) { up[cell] = show; io.button(cell, show, false) } }

    companion object {
        const val MAX_ROUNDS = 4; const val ROUND_DELAY = 4; const val NEXT_ROUND_DELAY = 6
        const val LIMIT_MS = 49.0; const val JITTER_MS = 6.0
    }
}

class SimonSaysSolver<C> {
    private class Light<C>(val cell: C, val on: Long) { var off = -1L }
    private enum class Kind { ON, AGAIN, OFF, FLASH }
    private class Packet<C>(val tick: Long, val cell: C, val kind: Kind)

    private val shown = ArrayList<Light<C>>(); private val packets = ArrayList<Packet<C>>()
    private var showing = false; private var skip = -1L
    var answer: List<C> = emptyList(); private set
    var next = 0; private set

    fun lamp(cell: C, lit: Boolean, was: Boolean, tick: Long) {
        val kind = if (lit) (if (was) Kind.AGAIN else Kind.ON) else (if (was) Kind.OFF else Kind.FLASH)
        if (kind == Kind.ON && skip < 0 && !showing) packets.clear()
        if (kind != Kind.FLASH || showing || skip >= 0) packets += Packet(tick, cell, kind)
        when (kind) {
            Kind.ON -> if (skip >= 0) { shown += Light(cell, tick); answer = lastChain(tick) } else {
                if (!showing) { showing = true; shown.clear(); answer = emptyList(); next = 0 }
                shown += Light(cell, tick); answer = soFar()
            }
            Kind.OFF -> { shown.lastOrNull { it.cell == cell && it.off < 0 }?.off = tick; answer = if (skip >= 0) lastChain(tick) else if (showing) soFar() else answer }
            else -> if (skip >= 0) answer = lastChain(tick)
        }
    }

    fun serverTick(tick: Long) { if (skip >= 0) answer = lastChain(tick) }
    private fun soFar(): List<C> {
        val a = shown.toMutableList(); while (a.size > 1 && a[0].off >= 0 && a[0].off - a[0].on <= 2) a.removeAt(0)
        return a.map { it.cell }
    }

    private fun lastChain(now: Long): List<C> {
        val out = ArrayList<C>()
        for (j in 0 until MAX_ROUNDS) {
            val t = skip + 8L * j; if (t > now) break
            val exact = packets.filter { it.tick == t && (it.kind == Kind.ON || it.kind == Kind.AGAIN) }.map { it.cell }
            if (t == now && exact.isEmpty()) break
            val cell = exact.lastOrNull() ?: if (j == 0) null else {
                val last = LinkedHashMap<C, Long>()
                for (p in packets) { if (p.tick > t) break; if (p.kind != Kind.OFF) last[p.cell] = p.tick; if (p.kind == Kind.OFF || p.kind == Kind.FLASH) last.remove(p.cell) }
                last.filterValues { it > t - 8 }.keys.lastOrNull()
            }
            out += cell ?: break
        }
        return out
    }

    fun buttonsUp(tick: Long) {
        if (!showing) return; showing = false; next = 0
        var start = -1L
        for (p in packets) {
            if (p.tick >= tick) break
            val clear = p.kind == Kind.FLASH || ((p.kind == Kind.AGAIN || p.kind == Kind.OFF) && packets.none { it.tick == p.tick - 8 && it.cell == p.cell && it.kind != Kind.OFF })
            if (clear && packets.any { it.tick == p.tick && (it.kind == Kind.ON || it.kind == Kind.AGAIN) }) start = p.tick
        }
        if (start >= 0) { skip = start; answer = lastChain(tick); return }
        val a = shown.toMutableList(); while (a.size > 1 && a[0].off >= 0 && a[0].off - a[0].on <= 2) a.removeAt(0)
        if (shown.any { it.off < 0 } && a.size >= 3) a.removeAt(0)
        answer = a.map { it.cell }
    }

    fun buttonsGone(tick: Long) {
        if (skip >= 0) {
            skip = -1; val fresh = shown.filter { it.on == tick }; packets.removeAll { it.tick != tick }
            shown.clear(); shown.addAll(fresh); showing = fresh.isNotEmpty()
            answer = if (showing) soFar() else emptyList(); next = 0; return
        }
        if (!showing) { answer = emptyList(); next = 0 }
    }

    fun pressed(cell: C, tick: Long) {
        if (showing) buttonsUp(tick)
        if (answer.getOrNull(next) == cell) { next++; return }
        val i = answer.indexOf(cell); if (i >= next) next = i + 1
    }

    fun reset() { shown.clear(); packets.clear(); showing = false; skip = -1; answer = emptyList(); next = 0 }
    companion object { const val MAX_ROUNDS = 4 }
}

object SimonSaysTracker {
    @JvmStatic fun active() = Devices.simonSaysOn
    private val solver = SimonSaysSolver<BlockPos>()
    val shownRound get() = solver.answer.size
    val pressedInRound get() = solver.next
    @Volatile private var tick = 0L
    private val lampLit = ConcurrentHashMap<BlockPos, Boolean>()
    private val buttonTick = ConcurrentHashMap<BlockPos, Long>()
    private val GRID = (120..123).flatMap { y -> (92..95).map { z -> BlockPos(110, y, z) } }

    fun install() {
        on<TickEvent.Server> { tick++ }
        on<LevelEvent.Load> { reset() }
        onReceive<ClientboundBlockUpdatePacket> { lampPacket(this) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { lampPacket(this) }
        on<TickEvent.End> { if (active() && !SimonSaysPractice.practicing && DungeonUtils.getF7Phase() == M7Phases.P3) EngineerClient.safely("ss solver tick") { solver.serverTick(tick - 1); sync() } }
        on<BlockUpdateEvent> {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3 || pos.x != 110 || pos.y !in 120..123 || pos.z !in 92..95) return@on
            EngineerClient.safely("ss solver") {
                val level = EngineerClient.mc.level ?: return@safely; val pt = buttonTick[pos] ?: tick
                when {
                    updated.block is ButtonBlock && old.block !is ButtonBlock -> if (GRID.count { level.getBlockState(it).block is ButtonBlock } >= 8) solver.buttonsUp(pt)
                    updated.isAir && !old.isAir -> if (GRID.count { level.getBlockState(it).isAir } > 8) { solver.buttonsGone(pt); if (solver.answer.isEmpty()) DevSimonSays.deviceStopped() }
                    updated.block is ButtonBlock && old.block is ButtonBlock && updated.getValue(BlockStateProperties.POWERED) && !old.getValue(BlockStateProperties.POWERED) -> solver.pressed(pos.east(), tick)
                    else -> return@safely
                }
                sync()
            }
        }
        SubscribeWhile.add(this, ::reset, {}) { active() }
    }

    private fun reset() { solver.reset(); lampLit.clear(); buttonTick.clear() }
    private fun onDevice(pos: BlockPos) = (pos.x == 110 || pos.x == 111) && pos.y in 120..123 && pos.z in 92..95
    private fun sync() { DevSimonSays.clickInOrder.clear(); DevSimonSays.clickInOrder.addAll(solver.answer); DevSimonSays.clickNeeded = solver.next }

    private fun lampPacket(packet: Packet<*>) {
        if (!active() || DungeonUtils.getF7Phase() != M7Phases.P3) return
        val changes = when (packet) {
            is ClientboundBlockUpdatePacket -> if (onDevice(packet.pos)) listOf(packet.pos.immutable() to packet.blockState) else return
            is ClientboundSectionBlocksUpdatePacket -> ArrayList<Pair<BlockPos, BlockState>>().also { l -> packet.runUpdates { p, s -> if (onDevice(p)) l += p.immutable() to s } }.ifEmpty { return }
            else -> return
        }
        val at = tick
        val lamps = changes.filter { it.first.x == 111 }.map { (p, s) -> val lit = s.block == Blocks.SEA_LANTERN; Triple(p, lit, lampLit.put(p, lit) ?: !lit) }
        for ((p, _) in changes) if (p.x == 110) buttonTick[p] = at
        if (lamps.isEmpty()) return
        val run = Runnable {
            if (active() && !SimonSaysPractice.practicing && DungeonUtils.getF7Phase() == M7Phases.P3)
                EngineerClient.safely("ss solver lamps") { for ((p, lit, was) in lamps) solver.lamp(p, lit, was, at); sync() }
        }
        if (EngineerClient.mc.isSameThread) run.run() else EngineerClient.mc.execute(run)
    }
}
