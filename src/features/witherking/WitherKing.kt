package adm.features.witherking

import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.BossState
import adm.line.Core
import adm.line.Run

object WitherKing : Feature("witherking") {
    val relicHud by toggle("Relic timer HUD", true, moveable = true)
    val dragonHud by toggle("Dragon priority HUD", true, moveable = true)
    val splitMode by toggle("Split mode (Healer/Tank later)", true)

    private val PRIORITY = listOf("Purple", "Blue", "Red", "Green", "Orange")

    private fun colourOf(dragon: String): Int = when (dragon) {
        "Red" -> 0xFFFF5555.toInt()
        "Orange" -> 0xFFFFAA00.toInt()
        "Green" -> 0xFF55FF55.toInt()
        "Blue" -> 0xFF55FFFF.toInt()
        "Purple" -> 0xFFFF55FF.toInt()
        else -> 0xFFFFFFFF.toInt()
    }

    init {
        hudElement(
            id = "relics",
            label = "Relics",
            phase = HudPhase.BOSS,
            bossPhase = BossPhase.P5,
            x = 240,
            y = 140,
            enabledWhen = { relicHud && !ecOn("relics") },
            stateHash = {
                if (!Core.inDungeon || Run.over || Run.phase != "dragons") 0L
                else {
                    val start = Run.timeline.firstOrNull { it.what == "dragons" } ?: return@hudElement 0L
                    HudEngine.mix(0x4A1D2B3C5E6F7890UL.toLong(), (Core.serverTick - start.tick) / 2)
                }
            },
        ) { c, example ->
            val txt = if (example) "Relic: 4.2s" else {
                val start = Run.timeline.firstOrNull { it.what == "dragons" }
                val elapsed = if (start != null) (Core.serverTick - start.tick).coerceAtLeast(0) else 0
                String.format("P5: %.1fs", elapsed / 20.0)
            }
            c.text(txt, 0, 0, 0xFFFFAA55.toInt(), shadow = true)
            c.width(txt) to c.line
        }

        hudElement(
            id = "dragons",
            label = "Dragons",
            phase = HudPhase.BOSS,
            bossPhase = BossPhase.P5,
            x = 240,
            y = 160,
            enabledWhen = { dragonHud && !ecOn("wither dragons") },
            stateHash = {
                if (!Core.inDungeon || Run.over || Run.phase != "dragons") 0L
                else {
                    var h = 0x8F1E2D3C4B5A6978UL.toLong()
                    h = HudEngine.mix(h, BossState.version)
                    h = HudEngine.mix(h, if (splitMode) 1 else 0)
                    h
                }
            },
        ) { c, example ->
            val dragon = if (example) "Purple" else BossState.lastDragon
            val label = if (dragon.isNotEmpty()) {
                val rank = PRIORITY.indexOf(dragon).takeIf { it >= 0 }?.plus(1)
                if (rank != null) "Dragon: $dragon (#$rank)" else "Dragon: $dragon"
            } else {
                if (splitMode) "Order: P>B>R>G>O (Split)" else "Order: P>B>R>G>O"
            }
            c.text(label, 0, 0, colourOf(dragon), shadow = true)
            c.width(label) to c.line
        }
    }
}
