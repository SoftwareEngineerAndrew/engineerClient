package adm.features.terminals

import adm.kit.Alert
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.BossState
import adm.line.Core
import adm.line.Run

object TermSection : Feature("termsection") {
    val sectionHud by toggle("Section HUD", true, moveable = true)
    val gateTitle by toggle("Gate broken title", true)
    val melodyHud by toggle("Melody progress", true)

    private var lastGateState = false

    init {
        tick {
            if (!Core.inDungeon || Run.phase != "terms") {
                lastGateState = false
                return@tick
            }
            if (gateTitle && BossState.gateDestroyed && !lastGateState) {
                Alert.title("§aGate Destroyed!", "§7Section ${BossState.section}")
            }
            lastGateState = BossState.gateDestroyed
        }

        hudElement(
            id = "section",
            label = "Term Section",
            phase = HudPhase.BOSS,
            bossPhase = BossPhase.P3,
            x = 240,
            y = 180,
            enabledWhen = { sectionHud },
            stateHash = {
                if (!Core.inDungeon || Run.over || Run.phase != "terms") 0L
                else {
                    var h = 0x7F4A7C159E3779B9UL.toLong()
                    h = HudEngine.mix(h, BossState.version)
                    h = HudEngine.mix(h, if (melodyHud) 1 else 0)
                    h
                }
            },
        ) { c, example ->
            val l1 = if (example) "Section 2  5/8" else "Section ${BossState.section}  ${BossState.sectionDone}/${BossState.sectionTotal}"
            val gateBroken = if (example) true else BossState.gateDestroyed
            val l2 = if (gateBroken) "Gate Broken" else "Gate Closed"
            val l2Col = if (gateBroken) 0xFF55FF55.toInt() else 0xFFFF5555.toInt()
            c.text(l1, 0, 0, 0xFFFFFFFF.toInt(), shadow = true)
            c.text(l2, 0, c.line, l2Col, shadow = true)
            var w = maxOf(c.width(l1), c.width(l2))
            var h = c.line * 2
            if (melodyHud && (example || BossState.melodyProgress in 1..99)) {
                val l3 = if (example) "Melody: Player 75%" else "Melody: ${BossState.melodyPlayer} ${BossState.melodyProgress}%"
                c.text(l3, 0, h, 0xFFFF55FF.toInt(), shadow = true)
                w = maxOf(w, c.width(l3))
                h += c.line
            }
            w to h
        }
    }
}
