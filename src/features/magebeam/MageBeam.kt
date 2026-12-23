package adm.features.magebeam

import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.DungeonParty

object MageBeam : Feature("magebeam") {
    val hud by toggle("Beam counter HUD", false, moveable = true)
    val rangeWarn by toggle("Range warning", true)

    var casts = 0; private set
    var hits = 0; private set

    fun recordCast() { casts++ }
    fun recordHit() { hits++ }
    fun reset() { casts = 0; hits = 0 }

    init {
        tick {
            if (!Core.inDungeon && (casts > 0 || hits > 0)) reset()
        }

        hudElement(
            id = "magebeam",
            label = "Mage Beam",
            phase = HudPhase.BOTH,
            x = 12,
            y = 320,
            enabledWhen = { hud },
            stateHash = {
                if (!Core.inDungeon) 0L
                else {
                    val me = DungeonParty.members[Core.youName]
                    if (me != null && me.clazz.isNotEmpty() && !me.clazz.equals("Mage", ignoreCase = true)) 0L
                    else HudEngine.mix(HudEngine.mix(0x123456789ABCDEF0UL.toLong(), casts), hits)
                }
            },
        ) { c, example ->
            val txt = if (example) "Beam: 18/22" else "Beam: $hits/$casts"
            c.text(txt, 0, 0, 0xFF55FFFF.toInt(), shadow = true)
            c.width(txt) to c.line
        }
    }
}
