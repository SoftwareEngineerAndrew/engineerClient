package com.devgineerclient.splits

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.features.impl.skyblock.Splits
import com.adm.utils.skyblock.dungeon.Floor
import com.adm.utils.skyblock.floor7SplitGroup
import java.util.Locale

// Reads Engineer Client's Odin Splits settings (Pace target boxes, Color Based Off Time, Show PB) by name off Odin's Splits module -> no hard dep.
// Without EC: boxes blank (PBs used), colour by time, bests not gold. Mirrors EC's SplitsLook.paceTarget minus the boxes' own settings.
object PaceTargets {
    private val LABELS = listOf("Open", "Blood", "Portal", "Maxor", "Storm", "Terms", "Goldor", "Necron", "Dragons")

    // Odin keys PBs by split name incl. colour codes
    private val PB_NAMES by lazy { listOf("§2Blood Open", "§bBlood Clear", "§dPortal Entry") + floor7SplitGroup.map { it.name } }

    fun install() {
        SubSplitGrades.byTime = { bool("Color Based Off Time", true) }
        SubSplitGrades.showBest = { bool("Show PB", false) }
    }

    private fun bool(name: String, default: Boolean) = (Splits.settings[name] as? BooleanSetting)?.value ?: default

    // SplitTracker label -> SplitPace target: Pace From Recent Runs typical, else box, else PB, else null (dark green)
    fun paceTarget(label: String, master: Boolean): SplitPace.Clocks? {
        val i = SplitPace.ORDER.indexOf(label).takeIf { it >= 0 } ?: return null
        if ((Splits.settings["Pace From"] as? com.adm.clickgui.settings.impl.SelectorSetting<*>)?.value?.toString() == "Recent Runs")
            com.engineerclient.splits.DungeonSplits.typical(if (master) "M7" else "F7", label)?.let { return SplitPace.Clocks(it.ms, it.ticks) }
        val box = LABELS.getOrNull(i)?.let { Splits.settings["${if (master) "M7" else "F7"} $it"] as? StringSetting }
        box?.value?.let { parseSeconds(it) }?.let { return secs(it) }
        return pb(i, master)
    }

    // faster of kept best and Odin PB, each only if a real time
    private fun pb(i: Int, master: Boolean): SplitPace.Clocks? {
        val floor = if (master) "M7" else "F7"
        val id = SplitPace.ALL.getOrNull(i)?.let { SplitPace.SPLIT_IDS[it] }
        val ours = id?.let { sid -> DungeonSplits.bestOf(floor, sid)?.let { SplitPace.clocks(sid, it) } }
        val odin = PB_NAMES.getOrNull(i)?.let { Splits.dungeonPBsList[(if (master) Floor.M7 else Floor.F7).ordinal].get(it) }
            ?.let { secs(it.toDouble()) }
            ?.takeIf { c -> if (id != null) SubSplitGrades.canBeBest(id, SubSplitGrades.value(id, c.ms, c.ticks), floor) else c.ms >= 1000 }
        return listOfNotNull(ours, odin).minByOrNull { it.ms }
    }

    private fun secs(s: Double) = SplitPace.Clocks(Math.round(s * 1000), Math.round(s * 20))

    private val MINUTES = Regex("""^(\d+)\s*[:m]\s*(\d+(?:\.\d+)?)?\s*s?$""")
    private val SECONDS = Regex("""^(\d+(?:\.\d+)?)\s*s?$""")

    // "61.5" | "1:01.5"; null blank/invalid
    private fun parseSeconds(text: String): Double? {
        val t = text.trim().lowercase(Locale.ROOT)
        if (t.isEmpty()) return null
        SECONDS.matchEntire(t)?.let { return it.groupValues[1].toDouble() }
        MINUTES.matchEntire(t)?.let { m ->
            val sec = m.groupValues[2].ifEmpty { "0" }.toDouble()
            if (t.contains(':') && m.groupValues[2].isEmpty()) return null // "1:" is not a time
            return m.groupValues[1].toDouble() * 60 + sec
        }
        return null
    }
}
