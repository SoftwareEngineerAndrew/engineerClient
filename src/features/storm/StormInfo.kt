package adm.features.storm

import adm.kit.Alert
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.BossState
import adm.line.Core
import adm.line.Run
import net.minecraft.sounds.SoundEvents

object StormInfo : Feature("storminfo") {
    val timerHud by toggle("Storm timer HUD", true, moveable = true)
    val lightningAlert by toggle("Lightning alert", false)

    private const val LIGHTNING_PERIOD_TICKS = 400 // ~20s
    private var lastAlertTick = -1

    init {
        tick {
            if (!Core.inDungeon || Run.phase != "storm") {
                lastAlertTick = -1
                return@tick
            }
            if (lightningAlert && !ecOn("tick timers") && BossState.stormThunderTick > 0 && lastAlertTick != BossState.stormThunderTick) {
                lastAlertTick = BossState.stormThunderTick
                Alert.title("§eStorm Lightning!", "§7Get under a pillar")
                Alert.sound(SoundEvents.LIGHTNING_BOLT_THUNDER, 0.7f, 1.0f)
            }
        }

        hudElement(
            id = "storm",
            label = "Storm Info",
            phase = HudPhase.BOSS,
            bossPhase = BossPhase.P2,
            x = 240,
            y = 140,
            enabledWhen = { timerHud && !ecOn("tick timers") },
            stateHash = {
                if (!Core.inDungeon || Run.over || Run.phase != "storm") 0L
                else {
                    val storm = Run.timeline.firstOrNull { it.what == "storm" } ?: return@hudElement 0L
                    var h = 0x6C8E9CF570932BD5UL.toLong()
                    h = HudEngine.mix(h, (Core.serverTick - storm.tick) / 2)
                    h = HudEngine.mix(h, BossState.stormThunderTick)
                    h
                }
            },
        ) { c, example ->
            val l1: String
            val l2: String
            if (example) {
                l1 = "Storm: 12.4s"
                l2 = "Lightning: 7.6s"
            } else {
                val storm = Run.timeline.firstOrNull { it.what == "storm" }
                val elapsed = if (storm != null) (Core.serverTick - storm.tick).coerceAtLeast(0) else 0
                val rem = LIGHTNING_PERIOD_TICKS - (elapsed % LIGHTNING_PERIOD_TICKS)
                l1 = String.format("Storm: %.1fs", elapsed / 20.0)
                l2 = String.format("Lightning: %.1fs", rem / 20.0)
            }
            c.text(l1, 0, 0, 0xFF55FFFF.toInt(), shadow = true)
            c.text(l2, 0, c.line, 0xFFFFFF55.toInt(), shadow = true)
            maxOf(c.width(l1), c.width(l2)) to (c.line * 2)
        }
    }
}
