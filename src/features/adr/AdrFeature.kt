package adm.features.adr

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.Log

object AdrFeature : Feature("adr") {
    val statusHud by toggle("ADR status HUD", false, moveable = true)
    val autoRecord by toggle("Auto-record dungeons", true)

    fun printStatus() {
        val dir = Log.dir?.toString() ?: "(unset)"
        val mode = if (Core.inDungeon) "recording ${Core.server} tick=${Core.serverTick}" else "idle"
        Alert.chat("ADR: §e$mode §7| dir=$dir")
    }

    fun printFolder() {
        Alert.chat("ADR logs: §e${Log.dir ?: "(unset)"}")
    }

    init {
        hudElement(
            id = "adr",
            label = "ADR",
            phase = HudPhase.BOTH,
            x = 12,
            y = 400,
            enabledWhen = { statusHud && !ecOn("adr") },
            stateHash = {
                if (!Core.inDungeon) 0L
                else HudEngine.mix(0xADADADAD12345678UL.toLong(), Core.serverTick / 20)
            },
        ) { c, example ->
            val txt = if (example) "● ADR REC 01:24" else {
                val secs = Core.serverTick / 20
                String.format("● ADR REC %02d:%02d", secs / 60, secs % 60)
            }
            c.text(txt, 0, 0, 0xFFFF5555.toInt(), shadow = true)
            c.width(txt) to c.line
        }
    }
}
