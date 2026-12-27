package adm.ec.features.player

import adm.ec.events.GuiEvent
import adm.ec.events.LevelEvent
import adm.ec.events.ScreenCloseEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.ModuleManager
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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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
    val lineWidth by NumberSetting("Line Width", 0.75f, 0.25..6.0, 0.25, desc = "Thickness of rendered bind lines.")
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
    private val lastSwapped = HashMap<Int, Int>()
    private val queuedClicks = ArrayDeque<Pair<Int, Int>>() // (containerId, slotId) spaced across ticks

    private fun isHotbar(slot: Int) = slot in 36..44

    /**
     * Converts legacy bidirectional hotbar->inventory links into unidirectional inventory->hotbar
     * links so multiple inventory slots can bind to the same hotbar slot.
     */
    internal fun normalizeLinks(links: MutableMap<Int, Int>): Boolean {
        var changed = false
        val toRemove = ArrayList<Int>()
        val toAdd = HashMap<Int, Int>()
        for ((k, v) in links) {
            if (isHotbar(k) && !isHotbar(v)) {
                toRemove += k
                if (links[v] == null && v !in toAdd) {
                    toAdd[v] = k
                }
                changed = true
            }
        }
        for (k in toRemove) links.remove(k)
        links.putAll(toAdd)
        return changed
    }

    /**
     * Applies a bind/unbind operation between two slots.
     * Supports many-to-one inventory -> hotbar links while keeping non-hotbar links 1-to-1.
     */
    internal fun toggleBind(links: MutableMap<Int, Int>, first: Int, second: Int): String {
        normalizeLinks(links)
        if (first == second) {
            if (isHotbar(first)) {
                val removedCount = links.entries.count { it.value == first || it.key == first }
                links.entries.removeIf { it.value == first || it.key == first }
                lastSwapped.remove(first)
                return "§7SlotBinds: cleared §f$removedCount§7 bind(s) on hotbar slot §f$first§7."
            } else {
                val removed = links.remove(first)
                if (removed != null && !isHotbar(removed) && links[removed] == first) {
                    links.remove(removed)
                }
                return "§7SlotBinds: cleared bind on slot §f$first§7."
            }
        }

        val firstHotbar = isHotbar(first)
        val secondHotbar = isHotbar(second)
        return if (firstHotbar != secondHotbar) {
            val invSlot = if (firstHotbar) second else first
            val hotbarSlot = if (firstHotbar) first else second
            if (links[invSlot] == hotbarSlot) {
                links.remove(invSlot)
                if (lastSwapped[hotbarSlot] == invSlot) lastSwapped.remove(hotbarSlot)
                "§7SlotBinds: unbound slot §f$invSlot§7 from hotbar slot §f$hotbarSlot§7."
            } else {
                links[invSlot] = hotbarSlot
                "§7SlotBinds: bound slot §f$invSlot §7-> hotbar §f$hotbarSlot§7 in profile §f${profile}§7."
            }
        } else {
            links.remove(first)?.let { prev -> if (!isHotbar(prev) && links[prev] == first) links.remove(prev) }
            links.remove(second)?.let { prev -> if (!isHotbar(prev) && links[prev] == second) links.remove(prev) }
            links[first] = second
            links[second] = first
            "§7SlotBinds: bound slot §f$first §7<-> §f$second§7 in profile §f${profile}§7."
        }
    }

    internal fun resolvePartner(links: Map<Int, Int>, slotId: Int): Int? {
        links[slotId]?.let { return it }
        if (isHotbar(slotId)) {
            val last = lastSwapped[slotId]
            if (last != null && links[last] == slotId) return last
            return links.entries.firstOrNull { it.value == slotId }?.key
        }
        return null
    }

    init {
        on<ScreenCloseEvent> { pendingSlot = null; queuedClicks.clear() }
        on<LevelEvent.Load> { pendingSlot = null; lastSwapped.clear(); queuedClicks.clear() }
        on<LevelEvent.Unload> { pendingSlot = null; lastSwapped.clear(); queuedClicks.clear() }
        on<TickEvent.End> {
            if (queuedClicks.isEmpty()) return@on
            val inv = mc.gui.screen() as? InventoryScreen
            val player = mc.player
            val gm = mc.gameMode
            if (inv == null || player == null || gm == null) {
                queuedClicks.clear()
                return@on
            }
            val (cid, slot) = queuedClicks.removeFirst()
            if (inv.menu.containerId == cid && slot in inv.menu.slots.indices) {
                gm.handleContainerInput(cid, slot, 0, ContainerInput.PICKUP, player)
            } else {
                queuedClicks.clear()
            }
        }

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
            } else {
                modMessage(toggleBind(active, pending, idx))
                pendingSlot = null
                ModuleManager.saveConfig()
            }
            cancel()
        }

        on<GuiEvent.SlotClick> {
            val inv = screen as? InventoryScreen ?: return@on
            val active = activeLinks()
            val isBound = active.containsKey(slotId) || active.containsValue(slotId)
            val partner = resolvePartner(active, slotId)
            if (!isBound && partner == null) return@on
            val shiftDown = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT)
            if (shiftDown && button == 0 && partner != null) {
                val player = mc.player ?: return@on
                val gm = mc.gameMode ?: return@on
                if (slotId !in inv.menu.slots.indices || partner !in inv.menu.slots.indices || partner == slotId || !inv.menu.carried.isEmpty) return@on
                val hotbarBtn = if (isHotbar(partner)) partner - 36 else if (isHotbar(slotId)) slotId - 36 else -1
                if (hotbarBtn >= 0) {
                    val hotbarSlot = if (isHotbar(partner)) partner else slotId
                    val invSlot = if (isHotbar(partner)) slotId else partner
                    lastSwapped[hotbarSlot] = invSlot
                    gm.handleContainerInput(inv.menu.containerId, invSlot, hotbarBtn, ContainerInput.SWAP, player)
                } else {
                    // Space multi-click non-hotbar swaps across ticks (1 click per tick) and skip unnecessary 3rd click if partner is empty.
                    queuedClicks.clear()
                    val cid = inv.menu.containerId
                    val slotEmpty = inv.menu.slots[slotId].item.isEmpty
                    val partnerEmpty = inv.menu.slots[partner].item.isEmpty
                    if (!slotEmpty || !partnerEmpty) {
                        val first = if (!slotEmpty) slotId else partner
                        val second = if (!slotEmpty) partner else slotId
                        gm.handleContainerInput(cid, first, 0, ContainerInput.PICKUP, player)
                        queuedClicks.addLast(cid to second)
                        if (!slotEmpty && !partnerEmpty) queuedClicks.addLast(cid to first)
                    }
                }
                cancel()
            } else if (protectBoundSlots && button == 0 && isBound) {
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
            val drawn = HashSet<Long>()
            val left = runCatching { (inv as ContainerScreenAccessor).adrLeftPos() }.getOrElse { (inv.width - 176) / 2 }
            val top = runCatching { (inv as ContainerScreenAccessor).adrTopPos() }.getOrElse { (inv.height - 166) / 2 }
            val color = bindColor.rgba

            for ((a, b) in active) {
                val lo = min(a, b)
                val hi = max(a, b)
                val pairKey = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
                if (!drawn.add(pairKey)) continue
                if (lineDisplay == LineDisplayMode.HOVER && hoveredIdx != a && hoveredIdx != b) continue
                val slotA = inv.menu.slots.getOrNull(a) ?: continue
                val slotB = inv.menu.slots.getOrNull(b) ?: continue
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
        val links = profileData.getOrPut(key) { mutableMapOf() }
        normalizeLinks(links)
        return links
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
        val dx = (x1 - x0).toFloat()
        val dy = (y1 - y0).toFloat()
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist <= 0.001f) return
        val sub = 4f
        val lenSub = (dist * sub).roundToInt().coerceAtLeast(1)
        val halfW = (width * sub * 0.5f).roundToInt().coerceAtLeast(1)
        val angle = kotlin.math.atan2(dy.toDouble(), dx.toDouble()).toFloat()
        g.pose().pushMatrix()
        try {
            g.pose().translate(x0.toFloat(), y0.toFloat())
            g.pose().rotate(angle)
            g.pose().scale(1f / sub, 1f / sub)
            g.fill(0, -halfW, lenSub, halfW, argb)
        } finally {
            g.pose().popMatrix()
        }
    }
}
