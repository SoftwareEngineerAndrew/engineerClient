package adm.features.earlyenters

import adm.kit.Alert
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.Encoder
import adm.line.Run
import net.minecraft.client.Minecraft

object EarlyEnters : Feature("earlyenters", on = false) {
    val hud by toggle("EE status HUD", true, moveable = true)
    val alerts by toggle("Arrival title alerts", true)

    data class Zone(val id: String, val minX: Double, val maxX: Double, val minY: Double, val maxY: Double, val minZ: Double, val maxZ: Double) {
        fun contains(x: Double, y: Double, z: Double): Boolean =
            x in minX..maxX && y in minY..maxY && z in minZ..maxZ
    }

    // F7/M7 Phase 3 early-enter spots.
    val ZONES = listOf(
        Zone("EE2", 54.0, 62.0, 107.0, 114.0, 129.0, 134.0),
        Zone("EE3", 1.0, 6.0, 107.0, 114.0, 100.0, 108.0),
        Zone("Core", 52.0, 57.0, 113.0, 119.0, 48.0, 56.0),
        Zone("High", 56.0, 63.0, 130.0, 138.0, 136.0, 144.0),
    )

    private val present = HashMap<String, String>()
    private val alerted = HashSet<String>()
    private var lastPhase = ""
    private var version = 0

    init {
        tick {
            if (!Encoder.live || !Core.inDungeon || Run.phase != "terms") {
                if (present.isNotEmpty() || alerted.isNotEmpty()) {
                    present.clear()
                    alerted.clear()
                    version++
                }
                lastPhase = Run.phase.orEmpty()
                return@tick
            }
            if (lastPhase != "terms") {
                alerted.clear()
                lastPhase = "terms"
            }
            val level = Minecraft.getInstance().level ?: return@tick
            var changed = false
            val seen = HashSet<String>()
            for (p in level.players()) {
                for (z in ZONES) {
                    if (z.contains(p.x, p.y, p.z)) {
                        seen += z.id
                        val name = p.gameProfile.name
                        if (present[z.id] != name) {
                            present[z.id] = name
                            changed = true
                        }
                        if (alerts && alerted.add(z.id)) {
                            Alert.title("§b${z.id} Ready", "§7$name")
                        }
                    }
                }
            }
            val iter = present.keys.iterator()
            while (iter.hasNext()) {
                if (iter.next() !in seen) {
                    iter.remove()
                    changed = true
                }
            }
            if (changed) version++
        }

        hudElement(
            id = "ee",
            label = "Early Enters",
            phase = HudPhase.BOSS,
            bossPhase = BossPhase.P3,
            x = 240,
            y = 220,
            enabledWhen = { hud },
            stateHash = {
                if (!Core.inDungeon || Run.phase != "terms" || present.isEmpty()) 0L
                else HudEngine.mix(0x1337BEEF5A5A5A5AUL.toLong(), version)
            },
        ) { c, example ->
            val lines = if (example) listOf("EE2: Player1", "EE3: Player2") else present.entries.map { "${it.key}: ${it.value}" }
            var w = 0
            for ((i, s) in lines.withIndex()) {
                c.text(s, 0, i * c.line, 0xFF55FFFF.toInt(), shadow = true)
                w = maxOf(w, c.width(s))
            }
            w to (maxOf(1, lines.size) * c.line)
        }
    }
}
