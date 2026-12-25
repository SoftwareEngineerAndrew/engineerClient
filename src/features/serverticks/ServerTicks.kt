package adm.features.serverticks

import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.Run

object ServerTicks : Feature("serverticks") {
    val secrets by toggle("secrets", true)
    val maxor by toggle("maxor", true)
    val storm by toggle("storm", true)
    val terminals by toggle("terminals", true)
    val necron by toggle("necron", true)
    val relics by toggle("relics", true)

    private fun cycleRem(period: Int, anchor: String?): Int {
        val base = anchor?.let { a -> Run.timeline.firstOrNull { it.what == a }?.tick } ?: 0
        val dt = (Core.serverTick - base).coerceAtLeast(0)
        return period - (dt % period)
    }

    private fun tickColour(rem: Int, period: Int): Int = when {
        rem <= 3 -> 0xFFFF5555.toInt()
        rem <= period / 3 -> 0xFFFFFF55.toInt()
        else -> 0xFF55FF55.toInt()
    }

    private fun registerTimer(
        id: String,
        label: String,
        prefix: String,
        period: Int,
        phase: HudPhase,
        bossPhase: BossPhase,
        slot: String?,
        anchor: String?,
        exampleRem: Int,
        onWhen: () -> Boolean,
    ) = hudElement(
        id = id,
        label = label,
        phase = phase,
        x = 448,
        y = 286,
        bossPhase = bossPhase,
        slot = slot,
        enabledWhen = { onWhen() && !ecOn("tick timers") },
        stateHash = {
            if (!Core.inDungeon || !Run.reached("open") || Run.over) 0L
            else HudEngine.mix(0x9E3779B97F4A7C15UL.toLong(), cycleRem(period, anchor))
        },
    ) { c, example ->
        val rem = if (example) exampleRem else cycleRem(period, anchor)
        val txt = "$prefix $rem"
        c.text(txt, 0, 0, tickColour(rem, period), shadow = true)
        c.width(txt) to c.line
    }

    init {
        registerTimer("secrets", "Secrets tick", "Secrets", 20, HudPhase.CLEAR, BossPhase.ALL, null, "open", 14) { secrets }
        registerTimer("maxor", "Maxor tick", "Maxor", 20, HudPhase.BOSS, BossPhase.P1, "boss_tick", "maxor", 18) { maxor }
        registerTimer("storm", "Storm tick", "Storm", 20, HudPhase.BOSS, BossPhase.P2, "boss_tick", "storm", 11) { storm }
        registerTimer("terminals", "Terms tick", "Terms", 60, HudPhase.BOSS, BossPhase.P3, "boss_tick", "terms", 42) { terminals }
        registerTimer("necron", "Necron tick", "Necron", 20, HudPhase.BOSS, BossPhase.P4, "boss_tick", "necron", 8) { necron }
        registerTimer("relics", "Relics tick", "Relics", 20, HudPhase.BOSS, BossPhase.P5, "boss_tick", "dragons", 15) { relics }
    }
}
