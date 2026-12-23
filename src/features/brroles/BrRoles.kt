package adm.features.brroles

import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.DungeonParty

object BrRoles : Feature("brroles") {
    val roleHud by toggle("BR role HUD", false, moveable = true)
    val autoAssign by toggle("Auto-assign from class", true)

    private fun roleFor(clazz: String): String = when (clazz.lowercase()) {
        "mage" -> "Blood Rush"
        "archer" -> "Clear / Left"
        "berserk" -> "Clear / Right"
        "healer" -> "Pre-dev / Terms"
        "tank" -> "Clear / Mid"
        else -> "Flex"
    }

    init {
        hudElement(
            id = "brroles",
            label = "BR Roles",
            phase = HudPhase.CLEAR,
            x = 240,
            y = 260,
            enabledWhen = { roleHud && autoAssign },
            stateHash = {
                if (!Core.inDungeon || DungeonParty.members.isEmpty()) 0L
                else HudEngine.mix(0xB7B7B7B700001234UL.toLong(), DungeonParty.version)
            },
        ) { c, example ->
            val lines = if (example) {
                listOf("§bM §fPlayer1 → Blood Rush", "§6A §fPlayer2 → Clear / Left")
            } else {
                DungeonParty.members.values.map { m ->
                    val role = roleFor(m.clazz)
                    "${m.name}: §e$role"
                }
            }
            var w = 0
            for ((i, s) in lines.withIndex()) {
                c.text(s, 0, i * c.line, 0xFFFFFFFF.toInt(), shadow = true)
                w = maxOf(w, c.width(s))
            }
            w to (maxOf(1, lines.size) * c.line)
        }
    }
}
