package adm.features.itemhelpers

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.ChatMsg
import adm.line.ChatPlain
import adm.line.Core
import adm.line.Login
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

object ItemHelpers : Feature("itemhelpers") {
    val ragnarockAlert by toggle("Ragnarock alert", true)
    val gyroHud by toggle("Gyro cooldown HUD", false, moveable = true)
    val starHighlight by toggle("Starred item marker", false)
    val oldPlayerHeadSize by toggle("Old player head size", true)

    @JvmStatic
    fun oldPlayerHead(stack: ItemStack): Boolean =
        enabled && oldPlayerHeadSize && !ecOn("item tweaks") && stack.`is`(Items.PLAYER_HEAD)

    private var ragReadyAtMs = 0L
    private var gyroReadyAtMs = 0L

    fun reset() {
        ragReadyAtMs = 0L
        gyroReadyAtMs = 0L
    }

    init {
        on<Login> { reset() }
        on<ChatPlain> { e -> handleChat(TextPlain.strip(e.text ?: "")) }
        on<ChatMsg> { e -> if (e.overlay == 0) handleChat(TextPlain.strip(TextPlain.blob(e.data))) }

        hudElement(
            id = "itemhelpers",
            label = "Item Cooldowns",
            phase = HudPhase.BOTH,
            x = 12,
            y = 370,
            enabledWhen = { gyroHud && !ecOn("gyrowand") },
            stateHash = {
                val now = Core.ms
                val r = ((ragReadyAtMs - now).coerceAtLeast(0L) / 100L).toInt()
                val g = ((gyroReadyAtMs - now).coerceAtLeast(0L) / 100L).toInt()
                if (r == 0 && g == 0) 0L else HudEngine.mix(HudEngine.mix(0x1111222233334444L, r), g)
            },
        ) { c, example ->
            val now = Core.ms
            val lines = if (example) listOf("Rag: 12.0s", "Gyro: 8.5s") else buildList {
                val r = ragReadyAtMs - now
                val g = gyroReadyAtMs - now
                if (r > 0) add(String.format("Rag: %.1fs", r / 1000.0))
                if (g > 0) add(String.format("Gyro: %.1fs", g / 1000.0))
            }
            var w = 0
            for ((i, s) in lines.withIndex()) {
                c.text(s, 0, i * c.line, 0xFFFFAA00.toInt(), shadow = true)
                w = maxOf(w, c.width(s))
            }
            w to (maxOf(1, lines.size) * c.line)
        }
    }

    private fun handleChat(plain: String) {
        val now = Core.ms
        if (plain.contains("Ragnarock", ignoreCase = true) && plain.contains("strength", ignoreCase = true)) {
            ragReadyAtMs = now + 20_000L
            if (ragnarockAlert && !ecOn("ragnarock")) Alert.title("§6Ragnarock!", "§7+Strength active")
        }
        if (plain.contains("Gravity Storm", ignoreCase = true)) {
            gyroReadyAtMs = now + 30_000L
        }
    }

    @JvmStatic
    fun extractSlot(screen: AbstractContainerScreen<*>, g: GuiGraphicsExtractor, slot: Slot) {
        if (!enabled || !starHighlight) return
        val stack = slot.item
        if (stack.isEmpty) return
        val raw = stack.hoverName.string
        if (!raw.contains("✪")) return
        val stars = raw.count { it == '✪' }
        val mc = Minecraft.getInstance()
        val label = stars.toString()
        val tw = mc.font.width(label)
        g.text(mc.font, label, slot.x + 16 - tw, slot.y + 8, 0xFFFFAA00.toInt(), false)
    }
}
