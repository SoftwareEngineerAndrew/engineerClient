package adm.features.party

import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.DungeonParty
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot

object PartyFeature : Feature("party") {
    val rosterHud by toggle("Party roster HUD", false, moveable = true)
    val finderOverlay by toggle("Party Finder highlight", false)

    init {
        hudElement(
            id = "party",
            label = "Party",
            phase = HudPhase.BOTH,
            x = 12,
            y = 340,
            enabledWhen = { rosterHud },
            stateHash = {
                if (!Core.inDungeon || DungeonParty.members.isEmpty()) 0L
                else HudEngine.mix(0x0F1E2D3C4B5A6978UL.toLong(), DungeonParty.version)
            },
        ) { c, example ->
            val lines = if (example) {
                listOf("§6A §fPlayer1 §7(45)", "§cB §fPlayer2 §7(44)", "§bM §fPlayer3 §7(46)")
            } else {
                DungeonParty.members.values.map { m ->
                    val status = if (m.dead) "§cDEAD" else "§a${m.clazz.take(1)}"
                    val lvl = if (m.level > 0) " §7(${m.level})" else ""
                    "$status §f${m.name}$lvl"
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

    @JvmStatic
    fun extractSlot(screen: AbstractContainerScreen<*>, g: GuiGraphicsExtractor, slot: Slot) {
        if (!enabled || !finderOverlay || ecOn("better party finder")) return
        if (slot.container === Minecraft.getInstance().player?.inventory) return
        val title = TextPlain.strip(screen.title.string)
        if (!title.contains("Party Finder", ignoreCase = true)) return
        val stack = slot.item
        if (stack.isEmpty) return
        val name = TextPlain.strip(stack.hoverName.string)
        if (!name.contains("Party", ignoreCase = true)) return
        val col = if (name.contains("Full", ignoreCase = true)) 0x44FF5555 else 0x3355FF55
        g.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, col)
    }
}
