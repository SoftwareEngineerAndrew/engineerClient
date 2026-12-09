package com.engineerclient.misc

import com.adm.AdmMod.mc
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.network.chat.Component
import net.minecraft.world.level.GameType
import java.util.IdentityHashMap

// tab list puzzle section in tab draw order: "Puzzles: (3)" then " Ice Fill: [✦]" / " ???: [✦]" per puzzle.
// unlike ADM's list (named only, learn order) every line keeps place incl "???", so a later-found puzzle doesn't move down
object TabPuzzles {
    enum class Status { INCOMPLETE, COMPLETED, FAILED }

    data class Slot(val name: String?, val status: Status, val player: String? = null)

    data class Section(val count: Int?, val slots: List<Slot>)

    fun read(): Section {
        val infos = mc.connection?.listedOnlinePlayers ?: return Section(null, emptyList())
        if (memo.size > 512) memo.clear()
        val hits = ArrayList<Line>()
        for (info in infos) {
            val name = info.tabListDisplayName ?: continue
            val line = memo[info]?.takeIf { it.name === name } ?: lineOf(info, name).also { memo[info] = it }
            if (line.counts || line.slot != null) hits += line
        }
        // stable sort: puzzle lines keep full-list order
        hits.sortWith(LINE_ORDER)
        var count: Int? = null
        val slots = ArrayList<Slot>()
        for (line in hits) {
            if (line.counts) count = line.count ?: count
            else slots += line.slot!!
        }
        return Section(count, slots)
    }

    private var readKey = 0L
    private var lastRead: Section? = null

    // read() only when an entry, its display name instance or its sort keys changed since the last call
    fun readIfChanged(): Section {
        val infos = mc.connection?.listedOnlinePlayers ?: return Section(null, emptyList())
        var h = infos.size.toLong()
        for (info in infos) {
            h = (h xor System.identityHashCode(info).toLong()) * 0x100000001B3L
            h = (h xor System.identityHashCode(info.tabListDisplayName).toLong()) * 0x100000001B3L
            h = (h xor info.tabListOrder.toLong()) * 0x100000001B3L
            h = (h xor (info.gameMode?.ordinal ?: -1).toLong()) * 0x100000001B3L
            h = (h xor System.identityHashCode(info.team).toLong()) * 0x100000001B3L
        }
        lastRead?.let { if (h == readKey) return it }
        readKey = h
        return read().also { lastRead = it }
    }

    // parse cached while display name is same Component instance (new name = new instance)
    private class Line(val info: PlayerInfo, val name: Component, val counts: Boolean, val count: Int?, val slot: Slot?)

    private val memo = IdentityHashMap<PlayerInfo, Line>()

    private fun lineOf(info: PlayerInfo, name: Component): Line {
        val text = name.string
        COUNT_LINE.find(text)?.let { return Line(info, name, true, it.groupValues[1].toIntOrNull(), null) }
        return Line(info, name, false, null, slotOf(text))
    }

    fun slotOf(line: String): Slot? {
        val m = PUZZLE_LINE.find(line) ?: return null
        val status = when (m.groupValues[2]) { "✔" -> Status.COMPLETED; "✖" -> Status.FAILED; else -> Status.INCOMPLETE }
        return Slot(m.groupValues[1].takeUnless { it == "???" }, status, m.groupValues[3].ifEmpty { null })
    }

    // Puzzle Overlay: header (null=white), tab lines (COMPLETED green, else red), then "???" up to header count
    fun overlayLines(s: Section): List<Pair<String, Status?>> {
        val count = maxOf(s.count ?: s.slots.size, s.slots.size)
        val out = ArrayList<Pair<String, Status?>>()
        out += "Puzzles($count):" to null
        for (slot in s.slots) out += (if (slot.status == Status.FAILED) "${slot.name ?: "???"} ✖" else slot.name ?: "???") to slot.status
        repeat(count - s.slots.size) { out += "???" to Status.INCOMPLETE }
        return out
    }

    // = PlayerTabOverlay order
    private val TAB_ORDER = compareByDescending<PlayerInfo> { it.tabListOrder }
        .thenBy { it.gameMode == GameType.SPECTATOR }
        .thenBy { it.team?.name ?: "" }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.profile.name() }
    private val LINE_ORDER = compareBy(TAB_ORDER) { line: Line -> line.info }

    private val COUNT_LINE = Regex("^Puzzles: \\((\\d+)\\)$")

    private val PUZZLE_LINE = Regex("^ (\\w+(?: \\w+)*|\\?\\?\\?): \\[([✖✔✦])] ?(?:\\((\\w+)\\))?$")
}
