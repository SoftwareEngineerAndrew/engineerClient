package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import net.minecraft.network.protocol.Packet
import java.util.IdentityHashMap

// Most packets only take effect when the game thread drains its queue, and some never do (cancelled at channelRead0,
// rejected by the listener, or their handler throws): the packet to seq map lets those moments refer back to the `in` line.
object PacketFate {

    private class Entry(val seqs: LongArray, val bornNs: Long, val subs: List<Packet<*>>? = null)

    private val lock = Any()
    private val map = IdentityHashMap<Packet<*>, Entry>()
    // A new session starts the map over: old seqs mean nothing in it.
    private var mapSession: RecorderSession? = null

    private const val MAX_AGE_NS = 30_000_000_000L
    /** Past this many outstanding packets the age limit drops to 5 s, so the map stays bounded. */
    private const val SOFT_CAP = 200_000

    fun remember(p: Packet<*>, seq: Long) {
        if (!Rec.active) return
        try {
            val e = Entry(longArrayOf(seq), System.nanoTime())
            synchronized(lock) { syncSession(); map[p] = e }
        } catch (t: Throwable) { fail("remember", t) }
    }

    // A bundle is applied as one, so it carries all its sub-packets' seqs.
    fun rememberBundle(bundle: Packet<*>, subs: Iterable<Packet<*>>) {
        if (!Rec.active) return
        try {
            synchronized(lock) {
                syncSession()
                val list = ArrayList<Packet<*>>()
                val seqs = ArrayList<Long>()
                for (s in subs) { val e = map[s] ?: continue; list += s; seqs += e.seqs.asList() }
                if (seqs.isNotEmpty()) map[bundle] = Entry(seqs.toLongArray(), System.nanoTime(), list)
            }
        } catch (t: Throwable) { fail("bundle", t) }
    }

    private fun syncSession() {
        val s = Rec.session
        if (s !== mapSession) { map.clear(); mapSession = s }
    }

    private fun lookup(p: Packet<*>): Entry? = synchronized(lock) { map[p] }

    private fun forget(p: Packet<*>) = synchronized(lock) { map.remove(p)?.subs?.forEach { map.remove(it) } }

    private class Read {
        var packet: Packet<*>? = null
        var stage = STAGE_TAPPED
        var queued = false
        var odin = false
    }

    const val STAGE_TAPPED = 0
    const val STAGE_BODY = 1
    // Marked by ConnectionTapMixin at priority 1, ahead of any mod that cancels there (Odin 0.3.4 does).
    const val STAGE_PASSED = 2
    const val STAGE_DISPATCHED = 3

    private val read = ThreadLocal.withInitial { Read() }
    // Until the in-method points have fired once, a missing one must not read as a cancel.
    @Volatile private var dispatchSeen = false
    @Volatile private var returnSeen = false

    // Settles the previous read if its end was never seen.
    fun readBegin(p: Packet<*>) {
        try {
            val r = read.get()
            r.packet?.let { prev -> settle(r, prev, atReturn = false) }
            if (!Rec.active || lookup(p) == null) return
            r.packet = p; r.stage = STAGE_TAPPED; r.queued = false; r.odin = false
        } catch (t: Throwable) { fail("read", t) }
    }

    fun readStage(p: Packet<*>, stage: Int) {
        if (stage == STAGE_DISPATCHED) dispatchSeen = true
        if (!Rec.active) return
        val r = read.get()
        if (r.packet === p && stage > r.stage) r.stage = stage
    }

    fun queued(p: Packet<*>) {
        if (!Rec.active) return
        val r = read.get()
        if (r.packet === p) r.queued = true
    }

    fun readEnd(p: Packet<*>) {
        returnSeen = true
        if (!Rec.active) return
        val r = read.get()
        if (r.packet === p) settle(r, p, atReturn = true)
    }

    private fun settle(r: Read, p: Packet<*>, atReturn: Boolean) {
        r.packet = null
        try {
            if (!Rec.active) return
            when (val out = readOutcome(r.stage, r.queued, r.odin, atReturn, dispatchSeen, returnSeen)) {
                null -> {}
                "wait" -> {}
                "netty" -> { val e = lookup(p) ?: return; forget(p); Rec.emit("applied", "\"on\":\"netty\",\"seqs\":${seqRanges(e.seqs)}") }
                else -> {
                    val e = lookup(p) ?: return
                    forget(p)
                    val extra = when (out) {
                        "rejected" -> ",\"at\":\"read0\""
                        "error" -> ",\"at\":\"read0\",\"err\":\"threw out of channelRead0\""
                        else -> ""
                    }
                    fateLine(p, e, out, extra)
                }
            }
        } catch (t: Throwable) { fail("settle", t) }
    }

    fun readOutcome(stage: Int, queued: Boolean, odin: Boolean, atReturn: Boolean, dispatchSeen: Boolean, returnSeen: Boolean): String? = when {
        queued -> "wait"
        stage >= STAGE_DISPATCHED -> if (atReturn || !returnSeen) "netty" else "error"
        odin -> null
        // Passed the checks, then a mod's callback at genericsFtw cancelled it.
        stage == STAGE_PASSED -> if (dispatchSeen) "cancelled_read0" else null
        stage == STAGE_BODY -> "rejected"
        // Never got into the method body: a HEAD callback cancelled it. Only trusted once the
        // in-method points have been seen to work, so a target that failed to apply is not read as a cancel.
        else -> if (dispatchSeen) "cancelled_read0" else null
    }

    fun install() {
        // Last of all listeners, cancelled or not: sees whether anyone on Odin's bus cancelled it.
        // On the network thread for top-level packets, on the game thread for a bundle's sub-packets.
        onReceive<Packet<*>>(priority = Int.MIN_VALUE) { ev ->
            if (!Rec.active || !ev.isCancelled) return@onReceive
            DevgineerClient.safely("recorder fate odin") { odinCancelled(this) }
        }
        on<TickEvent.End> {
            if (!Rec.active) return@on
            DevgineerClient.safely("recorder fate tick") { flushApplied(); prune() }
        }
        EventBus.subscribe(this)
    }

    private fun odinCancelled(p: Packet<*>) {
        val e = lookup(p) ?: return
        val r = read.get()
        if (r.packet === p) r.odin = true
        forget(p)
        fateLine(p, e, "cancelled_odin", "")
    }

    private class Apply {
        var packet: Packet<*>? = null
        var entry: Entry? = null
        var startNs = 0L
        var failed = false
        val seqs = ArrayList<Long>()
        var durNs = 0L
    }

    private val apply = ThreadLocal.withInitial { Apply() }

    fun handleStart(p: Packet<*>) {
        if (!Rec.active) return
        try {
            val a = apply.get()
            val e = lookup(p)
            a.packet = if (e != null) p else null
            a.entry = e
            a.failed = false
            a.startNs = System.nanoTime()
        } catch (t: Throwable) { fail("handle", t) }
    }

    fun handleRejected(p: Packet<*>) = handleFailed(p, "rejected", ",\"at\":\"game\"")

    fun handleError(p: Packet<*>, ex: Throwable) =
        handleFailed(p, "error", ",\"at\":\"game\",\"err\":${RecorderFiles.q(runCatching { ex.stackTraceToString() }.getOrElse { ex.toString() })}")

    private fun handleFailed(p: Packet<*>, fate: String, extra: String) {
        if (!Rec.active) return
        try {
            val a = apply.get()
            val e = (if (a.packet === p) a.entry else null) ?: lookup(p) ?: return
            if (a.packet === p) a.failed = true
            forget(p)
            fateLine(p, e, fate, extra)
        } catch (t: Throwable) { fail("handle fate", t) }
    }

    fun handleEnd(p: Packet<*>) {
        if (!Rec.active) return
        try {
            val a = apply.get()
            if (a.packet !== p) return
            val e = a.entry
            a.packet = null; a.entry = null
            if (e == null || a.failed) return
            a.durNs += System.nanoTime() - a.startNs
            for (s in e.seqs) a.seqs += s
            forget(p)
        } catch (t: Throwable) { fail("handle end", t) }
    }

    fun flushApplied() {
        if (!Rec.active) return
        try {
            val a = apply.get()
            if (a.seqs.isEmpty()) return
            val body = "\"on\":\"game\",\"seqs\":${seqRanges(a.seqs.toLongArray())},\"dur\":${a.durNs}"
            a.seqs.clear(); a.durNs = 0L
            Rec.emit("applied", body)
        } catch (t: Throwable) { fail("flush", t) }
    }

    private var lastPruneNs = 0L

    // Expired packets still get a fate, so none vanish unrecorded.
    private fun prune() {
        val now = System.nanoTime()
        if (now - lastPruneNs < 1_000_000_000L) return
        lastPruneNs = now
        val gone = ArrayList<Pair<Packet<*>, Entry>>()
        synchronized(lock) {
            syncSession()
            if (map.isEmpty()) return
            val maxAge = if (map.size > SOFT_CAP) 5_000_000_000L else MAX_AGE_NS
            val it = map.entries.iterator()
            while (it.hasNext()) {
                val (p, e) = it.next()
                if (now - e.bornNs > maxAge) { gone += p to e; it.remove() }
            }
            // A bundle that expired takes its sub-packets with it (they are written under the bundle).
            for ((_, e) in gone.toList()) e.subs?.forEach { s -> map.remove(s)?.let { gone += s to it } }
        }
        if (gone.isEmpty()) return
        // Sub-packets also listed under an expired bundle are written once, under the bundle.
        val underBundle = gone.flatMap { it.second.subs.orEmpty() }.toHashSet()
        val seqs = gone.filter { it.first !in underBundle }.flatMap { it.second.seqs.asList() }.sorted()
        Rec.emit("fate", "\"seqs\":${seqRanges(seqs.toLongArray())},\"fate\":\"expired\"")
    }

    private fun fateLine(p: Packet<*>, e: Entry, fate: String, extra: String) =
        Rec.emit("fate", "\"seqs\":${seqRanges(e.seqs)},\"p\":${RecorderFiles.q(PacketJson.type(p))},\"fate\":\"$fate\"$extra")

    private fun fail(what: String, t: Throwable) = DevgineerClient.logger.error("[dc] recorder fate $what failed", t)

    // Runs of three or more consecutive seqs become [first,last]: `[4,[7,12],15]`.
    fun seqRanges(seqs: LongArray): String {
        val sb = StringBuilder("[")
        var i = 0
        while (i < seqs.size) {
            var j = i
            while (j + 1 < seqs.size && seqs[j + 1] == seqs[j] + 1) j++
            if (sb.length > 1) sb.append(',')
            when {
                j - i >= 2 -> sb.append('[').append(seqs[i]).append(',').append(seqs[j]).append(']')
                j > i -> sb.append(seqs[i]).append(',').append(seqs[j])
                else -> sb.append(seqs[i])
            }
            i = j + 1
        }
        return sb.append(']').toString()
    }
}
