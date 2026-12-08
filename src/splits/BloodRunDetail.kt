package com.engineerclient.splits

import java.util.Locale
import kotlin.math.abs

class BloodRunDetail {
    data class MapRoom(val id: String, val name: String, val fairy: Boolean, val entrance: Boolean)
    enum class Level { COMPACT, DETAILED, DEBUG }

    private class Room(var start: Stamp) {
        var name = "..."; var mapId: String? = null; var toFairy = false
        var doorFell: Stamp? = null; var mobKilled: Stamp? = null; var keyPicked: Stamp? = null
        var keyBy = ""; var doorOpened: Stamp? = null; var doorBy = ""
        var startFrom = "the door line"; var keySeenAt: Double? = null; var pickupAnonymous = false
    }

    private val rooms = mutableListOf<Room>(); private var room: Room? = null; private var started = false; private var done = false
    fun reset() { rooms.clear(); room = null; started = false; done = false }
    val active get() = started && !done; val over get() = done
    fun roomTicks(): List<Long> = rooms.mapNotNull { r -> r.doorOpened?.let { (it.tick - r.start.tick).toLong() } }

    fun onDoorStart(at: Stamp, a: MapRoom?, b: MapRoom?) {
        val r = room ?: return
        if (rooms.isEmpty() && r.doorFell == null && (a?.entrance == true || b?.entrance == true)) { r.start = at; r.startFrom = "the start door seen falling" }
    }

    fun onDoorDown(at: Stamp, a: MapRoom?, b: MapRoom?) {
        val r = room ?: return; if (r.doorFell != null) return
        val sides = listOfNotNull(a, b)
        if (rooms.isEmpty()) { if (sides.none { it.entrance }) return } else if (r.doorOpened == null && at.realMs < r.start.realMs) return
        r.doorFell = at; val prev = rooms.lastOrNull(); val fairy = sides.firstOrNull { it.fairy }
        if (fairy != null && sides.any { it.id == prev?.mapId }) { r.name = fairy.name; r.mapId = fairy.id; prev?.toFairy = true; return }
        sides.firstOrNull { !it.entrance && !it.fairy && it.id != prev?.mapId }?.let { r.name = it.name; r.mapId = it.id }
        if (fairy != null && prev != null && prev.mapId != fairy.id) prev.toFairy = true
    }

    fun onKeySpawned(at: Stamp, distance: Double) { val r = room ?: return; if (r.mobKilled == null) { r.mobKilled = at; r.keySeenAt = distance } }

    fun onChat(msg: String, at: Stamp) {
        if (done) return
        if (!started) { if (msg == SplitTracker.MORT) { started = true; room = Room(at).also { it.startFrom = "Mort's line (start door not seen falling)" } }; return }
        val r = room ?: return
        KEY_PICKED.find(msg)?.let { k -> if (r.keyPicked == null) { r.keyPicked = at; r.keyBy = k.groupValues[1]; r.pickupAnonymous = r.keyBy.isEmpty(); if (r.mobKilled == null) r.mobKilled = at }; return }
        WITHER_DOOR.find(msg)?.let { d -> r.doorOpened = at; r.doorBy = d.groupValues[1]; rooms += r; room = Room(at); return }
        if (msg == "The BLOOD DOOR has been opened!") { r.doorOpened = at; rooms += r; room = null; done = true }
    }

    fun lines(level: Level, now: Stamp, totalRow: Boolean = true) = when (level) {
        Level.COMPACT -> compact(now, totalRow); Level.DETAILED -> fullLines(now, false); Level.DEBUG -> fullLines(now, true)
    }

    private fun compact(now: Stamp, totalRow: Boolean): List<String> {
        val out = ArrayList<String>(rooms.size + 2)
        for (r in rooms) out += compactRow(r, null); room?.let { out += compactRow(it, now) }
        if (totalRow && done && rooms.isNotEmpty()) {
            fun avg(f: (Room) -> Stamp?, t: (Room) -> Stamp?): Long? { var s = 0L; var n = 0; for (r in rooms) { val a = f(r) ?: continue; val b = t(r) ?: continue; s += maxOf(b.realMs - a.realMs, 0L); n++ }; return if (n == 0) null else s / n }
            out += row("§6Avg: ", avg({ it.doorFell ?: it.start.takeIf { _ -> it.keyPicked != null } }, { it.keyPicked }), avg({ it.mobKilled }, { it.keyPicked }), avg({ it.keyPicked }, { it.doorOpened }), avg({ it.start }, { it.doorOpened }))
        }
        return out
    }

    private fun compactRow(r: Room, live: Stamp?): String {
        val keyEnd = r.keyPicked ?: live; val keyFrom = r.doorFell ?: r.start.takeIf { r.keyPicked != null }
        fun ms(a: Stamp?, b: Stamp?) = if (a == null || b == null) null else b.realMs - a.realMs
        return row("${name(r)}: ", ms(keyFrom, keyEnd)?.coerceAtLeast(0L), ms(r.mobKilled, keyEnd), ms(r.keyPicked, r.doorOpened ?: live), ms(r.start, r.doorOpened))
    }

    private fun row(name: String, keyMs: Long?, pickupMs: Long?, doorMs: Long?, totalMs: Long?) = buildString {
        append(doorMs?.takeIf { it > 250L }?.let { "§7${SplitFormat.seconds(it)} §8| " }.orEmpty()).append('\t')
        append(keyMs?.let { "${if (pickupMs != null && pickupMs > 350L) "§4" else "§c"}${SplitFormat.seconds(it)} " }.orEmpty()).append('\t').append(name)
        totalMs?.let { append("\t§6${SplitFormat.seconds(it)}") }
    }

    private fun fullLines(now: Stamp, debug: Boolean): List<String> {
        val out = ArrayList<String>(); val cols = if (debug) 0..6 else 0..4
        val labels = if (debug) FULL_LABELS else LABELS; val colours = if (debug) FULL_COLOURS else COLOURS
        for (idx in 0 until rooms.size + if (room != null) 1 else 0) {
            val r = if (idx < rooms.size) rooms[idx] else room!!; val live = if (r === room) now else null; out += name(r)
            for (c in cols) ends(r, c, live, debug)?.let { (from, to, who) ->
                val ms = to.realMs - from.realMs; val t = (to.tick - from.tick).toLong()
                out += labelled(colours[c], labels[c], if (!debug && c == 1) maxOf(ms, 0L) else ms, if (!debug && c == 1) maxOf(t, 0L) else t) + if (who.isEmpty()) "" else " §7$who"
            }
            if (debug) {
                out += "§8· start: ${r.startFrom}"
                out += if (r.doorFell != null) "§8· door down: seen (its blocks)" else "§8· door down: not seen - too far away; key time counts from the start"
                out += when { r.keySeenAt != null -> "§8· key dropped: seen ${String.format(Locale.ROOT, "%.0f blocks", r.keySeenAt!!)} away"; r.keyPicked != null -> "§8· key dropped: not seen (out of render distance) - put at the pickup line"; else -> "§8· key dropped: not yet" }
                if (r.keyPicked != null) out += if (r.pickupAnonymous) "§8· picked up: chat, with no name" else "§8· picked up: chat"
                if (r.doorOpened != null) out += "§8· opened: chat"
                if (r.name == "...") out += "§8· name: unknown - its door was never seen"
                r.doorOpened?.let { op -> val lag = (op.realMs - r.start.realMs) - (op.tick - r.start.tick) * 50L; if (abs(lag) >= 100) out += "§8· lag: server ${SplitFormat.seconds(abs(lag))} ${if (lag > 0) "behind" else "ahead"} real time" }
            }
            out += ""
        }
        if (done && rooms.isNotEmpty()) for (c in cols) {
            var sumMs = 0L; var sumT = 0L; var n = 0
            for (r in rooms) ends(r, c, null, debug)?.let { (from, to, _) -> val ms = to.realMs - from.realMs; val t = (to.tick - from.tick).toLong(); sumMs += if (!debug && c == 1) maxOf(ms, 0L) else ms; sumT += if (!debug && c == 1) maxOf(t, 0L) else t; n++ }
            if (n > 0) out += labelled(colours[c], if (debug) "average ${labels[c]}" else "${labels[c]} avg", sumMs / n, sumT / n)
        }
        return out
    }

    private fun ends(r: Room, c: Int, live: Stamp?, debug: Boolean): Triple<Stamp, Stamp, String>? = if (!debug) {
        val f = when (c) { 0 -> r.start; 1 -> r.doorFell ?: r.start.takeIf { r.mobKilled != null }; 2 -> r.mobKilled; 3 -> r.keyPicked; else -> r.start } ?: return null
        val t = when (c) { 0 -> r.doorFell ?: live; 1 -> r.mobKilled ?: live; 2 -> r.keyPicked ?: live; 3 -> r.doorOpened ?: live; else -> r.doorOpened } ?: return null
        Triple(f, t, "")
    } else {
        val t = when (c) { 0 -> r.doorFell ?: live; 1 -> r.mobKilled ?: live; 2 -> r.keyPicked ?: live?.takeIf { r.mobKilled != null }; 3 -> r.keyPicked ?: live; 4 -> r.doorOpened ?: live?.takeIf { r.keyPicked != null }; 5 -> r.doorOpened ?: live; else -> r.doorOpened } ?: return null
        val f = when (c) { 3 -> r.mobKilled; 5 -> r.keyPicked; else -> r.start } ?: return null
        Triple(f, t, when (c) { 2 -> r.keyBy; 4 -> r.doorBy; else -> "" })
    }

    private fun labelled(c: String, l: String, ms: Long, t: Long) = "$c$l §b> $c${SplitFormat.seconds(ms)} §8(§7${SplitFormat.seconds(t * 50L)}§8)"
    private fun name(r: Room) = (if (r.toFairy) "§d" else "§5") + r.name

    private companion object {
        val LABELS = listOf("door fell", "last mob", "pickup", "opened", "room total"); val COLOURS = listOf("§8", "§7", "§c", "§4", "§6")
        val FULL_LABELS = listOf("door fell", "last mob killed", "key picked up", "key delta", "door opened", "door delta", "total room time")
        val FULL_COLOURS = listOf("§8", "§7", "§c", "§c", "§4", "§4", "§6")
        val KEY_PICKED = Regex("""^(?:\[[^\]]+] )?(\w+) has obtained (?:Wither|Blood) Key!$|^A (?:Wither|Blood) Key was picked up!$""")
        val WITHER_DOOR = Regex("""^(\w+) opened a WITHER door!$""")
    }
}
