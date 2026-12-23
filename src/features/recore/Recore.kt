package adm.features.recore

import adm.kit.Alert
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.BossState
import adm.line.Core
import adm.line.Run

object Recore : Feature("recore") {
    val hud by toggle("Core status HUD", true, moveable = true)
    val coreAlert by toggle("Core opening alert", true)

    private var alertedCore = false

    init {
        tick {
            if (!Core.inDungeon || Run.phase != "terms") {
                alertedCore = false
                return@tick
            }
            if (coreAlert && BossState.section == 4 && BossState.gateDestroyed && !alertedCore) {
                alertedCore = true
                Alert.title("§dCore Open!", "§7Head into Goldor tunnel")
            }
        }

        hudElement(
            id = "recore",
            label = "Recore",
            phase = HudPhase.BOSS,
            bossPhase = BossPhase.P3,
            x = 240,
            y = 260,
            enabledWhen = { hud },
            stateHash = {
                if (!Core.inDungeon || Run.phase != "terms" || BossState.section < 3) 0L
                else HudEngine.mix(0xC09E00011223344L, BossState.version)
            },
        ) { c, example ->
            val txt = when {
                example -> "Core: Ready"
                BossState.section == 4 && BossState.gateDestroyed -> "Core: OPEN"
                else -> "Core: S${BossState.section} (${BossState.sectionDone}/${BossState.sectionTotal})"
            }
            val col = if (txt.contains("OPEN") || txt.contains("Ready")) 0xFFFF55FF.toInt() else 0xFFFFFF55.toInt()
            c.text(txt, 0, 0, col, shadow = true)
            c.width(txt) to c.line
        }
    }
}
