package adm.features.bloodcamp

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.Run
import net.minecraft.sounds.SoundEvents

object BloodCamp : Feature("bloodcamp") {
    val moveHud by toggle("Move timer HUD", true, moveable = true)
    val moveAlert by toggle("Move title alert", true)
    val moveSound by toggle("Move sound", true)

    // Typical Watcher first-move window measured from blood open (in server ticks).
    private const val FIRST_MOVE_TICKS = 480
    private var alertedBloodTick = -1

    init {
        tick {
            if (!Core.inDungeon || Run.over) {
                alertedBloodTick = -1
                return@tick
            }
            if ((!moveAlert && !moveSound) || ecOn("blood camp")) return@tick
            val blood = Run.timeline.firstOrNull { it.what == "blood" } ?: return@tick
            if (Run.reached("roomy") || Run.reached("portal")) return@tick
            if (alertedBloodTick == blood.tick) return@tick
            val dt = Core.serverTick - blood.tick
            if (dt in (FIRST_MOVE_TICKS - 6)..(FIRST_MOVE_TICKS + 4)) {
                alertedBloodTick = blood.tick
                if (moveAlert) Alert.title("§cWatcher Moving!", "§7Clear blood mobs")
                if (moveSound) Alert.sound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.4f)
            }
        }

        hudElement(
            id = "watcher",
            label = "Blood Camp",
            phase = HudPhase.CLEAR,
            x = 240,
            y = 140,
            enabledWhen = { moveHud && !ecOn("blood camp") },
            stateHash = {
                if (!Core.inDungeon || Run.over) 0L
                else {
                    val blood = Run.timeline.firstOrNull { it.what == "blood" } ?: return@hudElement 0L
                    if (Run.reached("portal")) return@hudElement 0L
                    val rem = if (Run.reached("roomy")) -1 else (FIRST_MOVE_TICKS - (Core.serverTick - blood.tick)).coerceAtLeast(0)
                    var h = 0x3C6EF372FE94F82BUL.toLong()
                    h = HudEngine.mix(h, blood.tick)
                    h = HudEngine.mix(h, rem / 2)
                    h
                }
            },
        ) { c, example ->
            val txt = if (example) "Watcher: 14.2s" else {
                val blood = Run.timeline.firstOrNull { it.what == "blood" }
                when {
                    blood == null || Run.reached("portal") -> "Watcher: Ready"
                    Run.reached("roomy") -> "Watcher: Clear"
                    else -> {
                        val remSec = ((FIRST_MOVE_TICKS - (Core.serverTick - blood.tick)).coerceAtLeast(0)) / 20.0
                        if (remSec <= 0.0) "Watcher: Moving" else String.format("Watcher: %.1fs", remSec)
                    }
                }
            }
            val col = when {
                txt.contains("Moving") -> 0xFFFF5555.toInt()
                txt.contains("Clear") || txt.contains("Ready") -> 0xFF55FF55.toInt()
                else -> 0xFFFFAA00.toInt()
            }
            c.text(txt, 0, 0, col, shadow = true)
            c.width(txt) to c.line
        }
    }
}
