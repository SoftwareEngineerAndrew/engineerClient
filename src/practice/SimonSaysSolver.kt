package com.engineerclient.practice

// SS answer from ~200 recorded F7 runs (beats ADM's solver on replay). Pure: fed whole device packets (lamps + buttons, one call per packet) and presses with
// server ticks; C = cell id (lamp BlockPos in game; a button is its lamp's cell). Replay-pinned by SimonSaysReplayTest (ADML lossless runs, test/resources/ss).
// Device: start task clears lamps, starts chain lighting pattern lamp j at +8j (pattern read as it lights, redrawn by each start press); each off 8t later;
// chains never cancelled. Skip (several starts) -> several chains; buttons return on FIRST chain's timer while LAST (the round to enter) still lights -> answer = last chain.
// Lamp packet kinds: ON, OFF, AGAIN (lit while lit = cleared+relit same tick), FLASH (unlit while unlit = lit+cleared same tick); last two invisible to block-update events.
// Lighting = ON|AGAIN|FLASH. Clear = FLASH, or AGAIN/OFF not explained by a lighting 8t earlier. Chain start = clear with a lamp lit same tick.
// Show = lights between buttons going and returning. No chain start (normal round): lights in order, repeats kept; on buttons back: drop leading lights on <=2t,
// then if buttons came back while last light still on and >=3 lights, first is stray too.
// Chain start (skip): answer = last start's chain, lamp lit at start+8j for j=0.. until a step finds none, <=MAX_ROUNDS; later lights never start a show;
// buttons going ends round, a light that same tick is next show's first. During show answer = lights so far (front flashes dropped).
// Buttons up/gone = one packet placing/clearing >=8 buttons (Hypixel re-sends all 16 each input phase; "15 + lit cell air" when they return mid-show).
// Buttons can return 2-4t into a show (or mid-show) while the chain keeps lighting: such lights extend the round, not a new show.
// Ping ticks miss server ticks under lag (16-18 pings per 20 game ticks; ~10% of steps read 5-7t on laggy days), so a step can look like a chain start:
// a round whose lights end with last round + one new is that round whenever its exact +8 chain is shorter (start press redraws the pattern).
class SimonSaysSolver<C> {

    private class Light<C>(val cell: C, val on: Long) { var off = -1L }
    private enum class Kind { ON, AGAIN, OFF, FLASH }
    private class Packet<C>(val tick: Long, val cell: C, val kind: Kind)

    // echo: lamp may be the server re-sending it after an own click (tracker); unchanged state = no device event
    class Change<C>(val cell: C, val lamp: Boolean, val on: Boolean, val echo: Boolean = false)

    private val shown = ArrayList<Light<C>>()
    private val lit = HashMap<C, Boolean>()
    // answer of the last round entered (to tell a lagged step from a skip)
    private var prev: List<C> = emptyList()
    private val packets = ArrayList<Packet<C>>()
    private var showing = false
    // tick last chain started while buttons up after a skip, else -1
    private var skip = -1L

    var answer: List<C> = emptyList()
        private set

    var next = 0
        private set

    // one device packet in arrival order: buttons leaving, lamps, buttons arriving. true = it took the buttons
    fun packet(changes: List<Change<C>>, tick: Long): Boolean {
        val gone = changes.count { !it.lamp && !it.on } >= 8
        if (gone) buttonsGone(tick)
        // lamp unseen since reset = change (pkts only for changes, re-sends aside)
        for (c in changes) if (c.lamp && !(c.echo && lit[c.cell] == c.on)) lamp(c.cell, c.on, lit.put(c.cell, c.on) ?: !c.on, tick)
        if (changes.count { !it.lamp && it.on } >= 8) buttonsUp(tick)
        return gone
    }

    // before applied: lit = packet state, was = lamp state then
    private fun lamp(cell: C, lit: Boolean, was: Boolean, tick: Long) {
        val kind = if (lit) (if (was) Kind.AGAIN else Kind.ON) else (if (was) Kind.OFF else Kind.FLASH)
        if (kind == Kind.ON && skip < 0 && !showing) packets.clear()
        if (kind != Kind.FLASH || showing || skip >= 0) packets += Packet(tick, cell, kind)
        when (kind) {
            Kind.ON -> if (skip >= 0) { shown += Light(cell, tick); answer = lastChain(tick) } else lightOn(cell, tick)
            Kind.OFF -> { lightOff(cell, tick); if (skip >= 0) answer = lastChain(tick) }
            else -> { if (skip >= 0) answer = lastChain(tick) }
        }
    }

    // every server tick: last chain's step may light an already-lit lamp (no packet)
    fun serverTick(tick: Long) {
        if (skip >= 0) answer = lastChain(tick)
    }

    private fun lightOn(cell: C, tick: Long) {
        if (!showing && skip < 0 && answer.isNotEmpty() && (tick == shown.last().on + 8 || short())) {
            shown += Light(cell, tick)
            answer = known() ?: chain()
            return
        }
        if (!showing) { if (answer.isNotEmpty()) prev = answer; showing = true; shown.clear(); answer = emptyList(); next = 0 }
        shown += Light(cell, tick)
        answer = soFar()
    }

    private fun lightOff(cell: C, tick: Long) {
        shown.lastOrNull { it.cell == cell && it.off < 0 }?.off = tick
        if (showing) answer = soFar()
    }

    private fun soFar(): List<C> {
        val a = shown.toMutableList()
        while (a.size > 1 && a[0].off >= 0 && a[0].off - a[0].on <= 2) a.removeAt(0)
        return a.map { it.cell }
    }

    // still no longer than last round and on its pattern: the round isn't fully shown yet
    private fun short() = answer.size <= prev.size && answer == prev.subList(0, answer.size)

    // exact +8 chain ending at the newest light
    private fun chain(): List<C> {
        val out = ArrayList<Light<C>>()
        out += shown.last()
        for (i in shown.size - 2 downTo 0) if (shown[i].on == out[0].on - 8) out.add(0, shown[i])
        return out.map { it.cell }
    }

    private fun known(): List<C>? {
        val n = prev.size
        if (n == 0 || shown.size <= n) return null
        val tail = shown.subList(shown.size - n - 1, shown.size)
        for (i in 0 until n) if (tail[i].cell != prev[i]) return null
        if (chain().size > n) return null
        return tail.map { it.cell }
    }

    private fun lastStart(before: Long): Long {
        var last = -1L
        for (p in packets) {
            if (p.tick >= before) break
            val clear = p.kind == Kind.FLASH || ((p.kind == Kind.AGAIN || p.kind == Kind.OFF) &&
                packets.none { it.tick == p.tick - 8 && it.cell == p.cell && it.kind != Kind.OFF })
            if (clear && packets.any { it.tick == p.tick && (it.kind == Kind.ON || it.kind == Kind.AGAIN) }) last = p.tick
        }
        return last
    }

    private fun lastChain(now: Long): List<C> {
        val out = ArrayList<C>()
        for (j in 0 until MAX_ROUNDS) {
            val t = skip + 8L * j
            if (t > now) break
            val exact = packets.filter { it.tick == t && (it.kind == Kind.ON || it.kind == Kind.AGAIN) }.map { it.cell }
            if (t == now && exact.isEmpty()) break // this tick's packets may still be coming
            val cell = exact.lastOrNull() ?: if (j == 0) null else litAt(t).lastOrNull()
            out += cell ?: break
        }
        return out
    }

    private fun litAt(t: Long): List<C> {
        val last = LinkedHashMap<C, Long>()
        for (p in packets) {
            if (p.tick > t) break
            if (p.kind != Kind.OFF) last[p.cell] = p.tick
            if (p.kind == Kind.OFF || p.kind == Kind.FLASH) last.remove(p.cell)
        }
        return last.filterValues { it > t - 8 }.keys.toList()
    }

    private fun buttonsUp(tick: Long) {
        if (!showing) return
        showing = false
        next = 0
        known()?.let { answer = it; return }
        val start = lastStart(tick)
        if (start >= 0) { skip = start; answer = lastChain(tick); return }
        val a = shown.toMutableList()
        while (a.size > 1 && a[0].off >= 0 && a[0].off - a[0].on <= 2) a.removeAt(0)
        if (shown.any { it.off < 0 } && a.size >= 3) a.removeAt(0)
        answer = a.map { it.cell }
    }

    // before this packet's lamps: a show still running never got its buttons back, the new round starts anyway
    private fun buttonsGone(tick: Long) {
        if (!showing && answer.isNotEmpty()) prev = answer
        if (skip >= 0) { skip = -1; packets.removeAll { it.tick != tick }; shown.clear() }
        showing = false
        answer = emptyList(); next = 0
    }

    // next -> advance; further along -> presses missed, catch up; else left to device (wrong press ends round)
    fun pressed(cell: C, tick: Long) {
        if (showing) buttonsUp(tick) // buttons came back unseen
        if (answer.getOrNull(next) == cell) { next++; return }
        val i = answer.indexOf(cell)
        if (i >= next) next = i + 1
    }

    fun reset() { shown.clear(); packets.clear(); lit.clear(); prev = emptyList(); showing = false; skip = -1; answer = emptyList(); next = 0 }

    companion object {
        // 5 before Hypixel Oct 2026 update
        const val MAX_ROUNDS = 4
    }
}
