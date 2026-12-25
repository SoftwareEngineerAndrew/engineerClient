package com.engineerclient.misc

// Pending teleport clicks + camera target; no MC deps. Server casts each click from where previous put you -> camera = chain end. Click w/ no earlier waiting mover cast from send-time pos
// (you move between clicks; refused/dropped click leaves you), or last real landing/sync for clicks sent before it arrived. Teleport answers first click landing there (earlier dropped);
// none -> law missed, oldest taken; chain recomputed from real landing. Dropped clicks indistinguishable -> waiting well past answerMs stops counting, still matchable KEEP server t / HARD client t.
class ZpewQueue<C>(private val predict: (from: DoubleArray, click: C) -> DoubleArray?) {
    // from = server pos for this click when no earlier waiting click moves you
    private class Waiting<C>(val click: C, val tick: Long, val wall: Long, var counts: Boolean, var from: DoubleArray, val ms: Long = System.currentTimeMillis()) {
        var blockedAt = -1L
    }

    private val waiting = ArrayDeque<Waiting<C>>()
    private var lastTeleportTick = -1L

    var camera: DoubleArray? = null
        private set

    val isEmpty get() = waiting.isEmpty()

    var onDrop: ((C) -> Unit)? = null

    // position packet answering no click: server casts waiting clicks from there -> recompute chain
    fun synced(to: DoubleArray) {
        if (waiting.isEmpty()) return
        for (w in waiting) w.from = to
        rechain()
    }

    fun matches(to: DoubleArray): Boolean = answers(to) >= 0

    // First waiting click landing at to (from own start or chain), else -1.
    // An expired (!counts) click matching to consumes only itself (FIFO) so a late TP never wipes a newer in-flight click.
    private fun answers(to: DoubleArray): Int {
        var pos: DoubleArray? = null
        for ((i, w) in waiting.withIndex()) {
            val own = predict(w.from, w.click)
            val chained = pos?.let { predict(it, w.click) }
            if (same(own, to) || same(chained, to)) return i
            if (w.counts) (if (pos == null) own else chained)?.let { pos = it }
        }
        return -1
    }

    fun oldestCounting(): C? = waiting.firstOrNull { it.counts }?.click
    val size get() = waiting.size

    var lastMatch = -1
        private set
    var lastExpected: DoubleArray? = null
        private set
    var lastAnswered: C? = null
        private set

    private val answers = ArrayDeque<Long>()

    val answerMs: Long? get() = if (answers.size < 5) null else answers.sorted()[answers.size / 2]

    val p95AnswerMs: Long? get() = if (answers.size < 5) null else answers.sorted()[((answers.size - 1) * 95) / 100]

    fun click(click: C, tick: Long, player: DoubleArray, counts: Boolean, wall: Long = tick) {
        waiting.addLast(Waiting(click, tick, wall, counts, player))
        rechain()
    }

    fun teleport(to: DoubleArray, tick: Long): Boolean {
        lastTeleportTick = tick
        if (waiting.isEmpty()) return false
        var i = answers(to)
        lastMatch = i
        lastExpected = waiting.firstOrNull { it.counts }?.let { predict(it.from, it.click) }
        if (i >= 0) {
            answers.addLast(System.currentTimeMillis() - waiting[i].ms)
            if (answers.size > 20) answers.removeFirst()
        }
        if (i < 0) i = waiting.indexOfFirst { it.counts }
        lastAnswered = waiting.getOrNull(i)?.click
        repeat(i + 1) { waiting.removeFirst() }
        // waiting clicks went out before this landing arrived -> server casts them from it
        for (w in waiting) w.from = to
        rechain()
        return true
    }

    // "There are blocks in the way!" also precedes a wall-cut blink that still moves you (alldata #items.blink-refusal: move tick or just before) -> only marked; settleBlocked refuses if no move follows within a tick
    fun blocked(tick: Long) {
        if (lastTeleportTick == tick) return // the cut-short blink this line came with was already applied
        waiting.firstOrNull { it.counts && it.blockedAt < 0 }?.blockedAt = tick
    }

    fun settleBlocked(tick: Long): Boolean {
        val i = waiting.indexOfFirst { it.counts }
        if (i < 0) return false
        val w = waiting[i]
        // Wait >=3 client ticks (~150ms) so "There are blocks in the way!" arriving ahead of a wall-cut blink TP doesn't drop a valid TP.
        if (w.blockedAt < 0 || tick - w.blockedAt <= 2) return false
        waiting.removeAt(i)
        rechain()
        return true
    }

    fun refuse() {
        val i = waiting.indexOfFirst { it.counts }
        if (i < 0) return
        waiting.removeAt(i)
        rechain()
    }

    fun expire(tick: Long, wall: Long, now: Long, limitMs: Long, hardLimitMs: Long = 1000L): Boolean {
        var changed = false
        val effectiveHard = maxOf(hardLimitMs, limitMs)
        for (w in waiting) {
            if (!w.counts) continue
            val elapsed = now - w.ms
            // drop counting click only if wall RTT exceeded AND server ticked >=3 since click (lag/jitter guard), or hard cap
            if ((elapsed >= limitMs && tick - w.tick >= 3L) || elapsed >= effectiveHard) {
                w.counts = false
                changed = true
            }
        }
        while (waiting.isNotEmpty() && (tick - waiting.first().tick >= KEEP || wall - waiting.first().wall >= HARD + KEEP)) {
            val w = waiting.removeFirst()
            if (!w.counts) onDrop?.invoke(w.click)
        }
        if (!changed) return false
        rechain()
        return true
    }

    fun clear() {
        waiting.clear()
        camera = null
    }

    private fun rechain() {
        var pos: DoubleArray? = null
        for (w in waiting) if (w.counts) predict(pos ?: w.from, w.click)?.let { pos = it }
        camera = pos
    }

    // etherwarp y+0.05 can differ from server's in last bit
    private fun same(a: DoubleArray?, b: DoubleArray) = a != null && (0..2).all { kotlin.math.abs(a[it] - b[it]) < 1e-6 }

    companion object {
        const val KEEP = 60
        const val HARD = 200

        @JvmStatic
        fun isCenteredTeleportLanding(x: Double, y: Double, z: Double): Boolean {
            val fx = x - kotlin.math.floor(x)
            val fz = z - kotlin.math.floor(z)
            if (kotlin.math.abs(fx - 0.5) > 1e-4 || kotlin.math.abs(fz - 0.5) > 1e-4) return false
            val fy = y - kotlin.math.floor(y)
            return fy < 1e-4 || fy > 1.0 - 1e-4 || kotlin.math.abs(fy - 0.05) < 1e-4
        }
    }
}
