package adm.features.leap

import adm.kit.Alert
import adm.kit.Feature
import adm.line.ChatMsg
import adm.line.ChatPlain
import adm.line.Core
import adm.line.DungeonParty
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot

object LeapMenu : Feature("leapmenu") {
    val overlay by toggle("Class badges overlay", true)
    val announceLeap by toggle("Announce leap", false)

    private val LEAP_CHAT_RE = Regex("""^You have teleported to (\S{1,16})!$""")

    init {
        on<ChatPlain> { e -> handleChat(TextPlain.strip(e.text ?: "")) }
        on<ChatMsg> { e -> if (e.overlay == 0) handleChat(TextPlain.strip(TextPlain.blob(e.data))) }
    }

    private fun handleChat(plain: String) {
        if (!announceLeap || !Core.inDungeon || ecOn("leap menu")) return
        val name = LEAP_CHAT_RE.matchEntire(plain.trim())?.groupValues?.get(1) ?: return
        Alert.sendCommand("pc Leaped to $name!")
    }

    private fun classTag(clazz: String, dead: Boolean): Pair<String, Int> {
        if (dead) return "DEAD" to 0xFFFF5555.toInt()
        return when (clazz.lowercase()) {
            "archer" -> "A" to 0xFFFFAA00.toInt()
            "berserk" -> "B" to 0xFFFF5555.toInt()
            "healer" -> "H" to 0xFFFF55FF.toInt()
            "mage" -> "M" to 0xFF55FFFF.toInt()
            "tank" -> "T" to 0xFF55FF55.toInt()
            else -> "?" to 0xFFAAAAAA.toInt()
        }
    }

    @JvmStatic
    fun extractSlot(screen: AbstractContainerScreen<*>, g: GuiGraphicsExtractor, slot: Slot) {
        if (!enabled || !overlay || ecOn("leap menu")) return
        val mc = Minecraft.getInstance()
        if (slot.container === mc.player?.inventory) return
        val title = TextPlain.strip(screen.title.string)
        if (!title.equals("Spirit Leap", ignoreCase = true) && !title.contains("Spirit Leap", ignoreCase = true)) return
        val stack = slot.item
        if (stack.isEmpty) return
        val name = TextPlain.strip(stack.hoverName.string).trim()
        val member = DungeonParty.members.values.firstOrNull { name.contains(it.name, ignoreCase = true) } ?: return
        val (tag, col) = classTag(member.clazz, member.dead)
        g.fill(slot.x, slot.y + 13, slot.x + 16, slot.y + 16, col)
        g.text(mc.font, tag, slot.x + 1, slot.y + 1, col, true)
    }
}
