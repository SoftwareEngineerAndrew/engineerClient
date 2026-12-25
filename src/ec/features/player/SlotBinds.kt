package adm.ec.features.player

import adm.ec.events.GuiEvent
import adm.ec.events.LevelEvent
import adm.ec.events.ScreenCloseEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.MapSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.utils.Colors
import adm.ec.utils.modMessage
import com.engineerclient.mixin.ContainerScreenAccessor
import com.engineerclient.mixin.HoveredSlotAccessor
import com.google.gson.reflect.TypeToken
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.world.inventory.ContainerInput
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Allows binding two inventory slots together for quick swap and visual link lines.
 */
object SlotBinds : Module(
    name = "SlotBinds",
    category = Category.SKYBLOCK,
    description = "Bind pairs of inventory slots to swap with a shift-click and visualize links.",
) {
    enum class LineDisplayMode { ALWAYS, SHIFT, HOVER, OFF }

    val bindSetKey by KeybindSetting("Bind set key", InputConstants.KEY_B, desc = "Press over two slots to link them together, or twice on a bound slot to unlink.")
    val bindColor by ColorSetting("Bind Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color used for slot bind link lines.")
    val lineWidth by NumberSetting("Line Width", 2.0f, 1.0..6.0, 0.5, desc = "Thickness of rendered bind lines.")
    val lineDisplay by SelectorSetting("Line Display", LineDisplayMode.ALWAYS, desc = "When to draw lines connecting bound slots.")
    val profile by StringSetting("Profile", "default", length = 32, desc = "Active slot bind profile name.")
    val protectBoundSlots by BooleanSetting("Protect Bound Slots", false, desc = "Block non-swap left/drop clicks on bound slots.")
    val profileData by MapSetting<String, MutableMap<Int, Int>>(
        "ProfileData",
        mutableMapOf(),
        mapType = object : TypeToken<MutableMap<String, MutableMap<Int, Int>>>() {}.type,
        desc = "Stored bidirectional slot links per profile.",
    )

    private var pendingSlot: Int? = null

    init {
        on<ScreenCloseEvent> { pendingSlot = null }
        on<LevelEvent.Load> { pendingSlot = null }
        on<LevelEvent.Unload> { pendingSlot = null }

        on<GuiEvent.KeyPress> {
            val inv = screen as? InventoryScreen ?: return@on
            if (bindSetKey.value == InputConstants.UNKNOWN.value || keyCode != bindSetKey.value) return@on
            val hovered = hoveredSlot(inv) ?: return@on
            val idx = hovered.index
            val active = activeLinks()
            val pending = pendingSlot
            if (pending == null) {
                pendingSlot = idx
                modMessage("§7SlotBinds: selected slot §f$idx§7. Press bind key on target slot.")
            } else if (pending == idx) {
                val removed = active.remove(idx)
                if (removed != null) active.remove(removed)
                pendingSlot = null
                modMessage("§7SlotBinds: cleared bind on slot §f$idx§7.")
            } else {
                // Remove previous partners before creating the new bidirectional link.
                active.remove(pending)?.let { active.remove(it) }
                active.remove(idx)?.let { active.remove(it) }
                active[pending] = idx
                active[idx] = pending
                pendingSlot = null
                modMessage("§7SlotBinds: bound slot §f$pending §7<-> §f$idx§7 in profile §f${profile}§7.")
            }
            cancel()
        }

        on<GuiEvent.SlotClick> {
            val inv = screen as? InventoryScreen ?: return@on
            val active = activeLinks()
            val partner = active[slotId] ?: return@on
            val shiftDown = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT)
            if (shiftDown && button == 0) {
                val player = mc.player ?: return@on
                val gm = mc.gameMode ?: return@on
                if (slotId !in inv.menu.slots.indices || partner !in inv.menu.slots.indices || partner == slotId || !inv.menu.carried.isEmpty) return@on
                val hotbarBtn = if (partner in 36..44) partner - 36 else if (slotId in 36..44) slotId - 36 else -1
                if (hotbarBtn >= 0) {
                    val targetSlot = if (partner in 36..44) slotId else partner
                    gm.handleContainerInput(inv.menu.containerId, targetSlot, hotbarBtn, ContainerInput.SWAP, player)
                } else {
                    gm.handleContainerInput(inv.menu.containerId, slotId, 0, ContainerInput.PICKUP, player)
                    gm.handleContainerInput(inv.menu.containerId, partner, 0, ContainerInput.PICKUP, player)
                    gm.handleContainerInput(inv.menu.containerId, slotId, 0, ContainerInput.PICKUP, player)
                }
                cancel()
            } else if (protectBoundSlots && button == 0) {
                cancel()
            }
        }

        on<GuiEvent.Render> {
            if (lineDisplay == LineDisplayMode.OFF) return@on
            val inv = screen as? InventoryScreen ?: return@on
            val shiftDown = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT)
            if (lineDisplay == LineDisplayMode.SHIFT && !shiftDown) return@on

            val hoveredIdx = hoveredSlot(inv)?.index
            val active = activeLinks()
            val drawn = HashSet<Int>()
            val left = runCatching { (inv as ContainerScreenAccessor).adrLeftPos() }.getOrElse { (inv.width - 176) / 2 }
            val top = runCatching { (inv as ContainerScreenAccessor).adrTopPos() }.getOrElse { (inv.height - 166) / 2 }
            val color = bindColor.rgba

            for ((a, b) in active) {
                if (a in drawn || b in drawn) continue
                if (lineDisplay == LineDisplayMode.HOVER && hoveredIdx != a && hoveredIdx != b) continue
                val slotA = inv.menu.slots.getOrNull(a) ?: continue
                val slotB = inv.menu.slots.getOrNull(b) ?: continue
                drawn += a
                drawn += b
                drawLine(
                    guiGraphics,
                    left + slotA.x + 8,
                    top + slotA.y + 8,
                    left + slotB.x + 8,
                    top + slotB.y + 8,
                    lineWidth,
                    color,
                )
            }

            pendingSlot?.let { p ->
                val slot = inv.menu.slots.getOrNull(p) ?: return@let
                val sx = left + slot.x
                val sy = top + slot.y
                guiGraphics.fill(sx, sy, sx + 16, sy + 16, bindColor.withAlpha(0.35f).rgba)
            }
        }
    }

    override fun onDisable() {
        pendingSlot = null
    }

    private fun activeLinks(): MutableMap<Int, Int> {
        val key = profile.ifBlank { "default" }
        return profileData.getOrPut(key) { mutableMapOf() }
    }

    private fun hoveredSlot(screen: AbstractContainerScreen<*>) =
        runCatching { (screen as HoveredSlotAccessor).ecHoveredSlot() }.getOrNull()

    private fun drawLine(
        g: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        width: Float,
        argb: Int,
    ) {
        val dist = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble())
        val steps = max(1, (dist / 1.5).roundToInt())
        val half = (width / 2f).roundToInt().coerceAtLeast(1)
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val px = (x0 + (x1 - x0) * t).roundToInt()
            val py = (y0 + (y1 - y0) * t).roundToInt()
            g.fill(px - half, py - half, px + half, py + half, argb)
        }
    }
}
