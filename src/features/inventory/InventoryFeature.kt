package adm.features.inventory

import adm.kit.Feature
import com.engineerclient.mixin.HoveredSlotAccessor
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot
import org.joml.Matrix3x2fStack

object InventoryFeature : Feature("inventory") {
    val slotNumbers by toggle("Show slot index while holding Shift", false)
    val searchHighlight by toggle("Highlight matching items", false)
    val scrollableTooltips by toggle("Scrollable tooltips", true)
    val tooltipStep = numVal("tooltipStep", "Tooltip scroll step", 10.0, 1.0, 40.0, 1.0, visible = true)
    val resetTooltipOnNew by toggle("Reset tooltip on new item", true)

    @JvmStatic
    var searchQuery: String = ""

    private const val SCROLL_WINDOW_MS = 100L
    private const val FORGET_AFTER_MS = 250L
    private var panX = 0f
    private var panY = 0f
    private var zoom = 1f
    private var shownFor: Slot? = null
    private var shownAt = 0L

    private fun held(left: Int, right: Int) = InputConstants.isKeyDown(left) || InputConstants.isKeyDown(right)
    private fun dir(amount: Double): Float = if (amount > 0.0) 1f else if (amount < 0.0) -1f else 0f

    private val onScroll = ScreenMouseEvents.AllowMouseScroll { _, _, _, dx, dy ->
        if (!enabled || !scrollableTooltips || ecOn("scrollable tooltip") || System.currentTimeMillis() - shownAt >= SCROLL_WINDOW_MS) return@AllowMouseScroll true
        val ctrl = held(InputConstants.KEY_LCONTROL, InputConstants.KEY_RCONTROL)
        val shift = held(InputConstants.KEY_LSHIFT, InputConstants.KEY_RSHIFT)
        val px = tooltipStep.value.toFloat()
        when {
            ctrl -> zoom = (zoom * (1f + 0.1f * dir(dy))).coerceIn(0.2f, 5f)
            shift -> panX += px * dir(if (dy != 0.0) dy else dx)
            else -> {
                panY += px * dir(dy)
                panX -= px * dir(dx)
            }
        }
        false
    }

    init {
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            ScreenMouseEvents.allowMouseScroll(screen).register(onScroll)
        }
    }

    @JvmStatic
    fun placeTooltip(pose: Matrix3x2fStack, x: Int, y: Int) {
        if (!enabled || !scrollableTooltips || ecOn("scrollable tooltip")) return
        val now = System.currentTimeMillis()
        val screen = Minecraft.getInstance().gui.screen()
        val slot = if (screen is AbstractContainerScreen<*>) (screen as HoveredSlotAccessor).ecHoveredSlot() else null
        if (resetTooltipOnNew && (slot !== shownFor || now - shownAt > FORGET_AFTER_MS)) {
            panX = 0f
            panY = 0f
            zoom = 1f
        }
        shownFor = slot
        shownAt = now
        if (panX == 0f && panY == 0f && zoom == 1f) return
        pose.translate(x + panX, y + panY)
        pose.scale(zoom)
        pose.translate(-x.toFloat(), -y.toFloat())
    }

    @JvmStatic
    fun extractSlot(screen: AbstractContainerScreen<*>, g: GuiGraphicsExtractor, slot: Slot) {
        if (!enabled) return
        val mc = Minecraft.getInstance()
        if (slotNumbers && (InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT))) {
            g.text(mc.font, slot.index.toString(), slot.x + 1, slot.y + 8, 0xAAFFFFFF.toInt(), false)
        }
        if (searchHighlight && searchQuery.isNotBlank() && !slot.item.isEmpty) {
            if (slot.item.hoverName.string.contains(searchQuery, ignoreCase = true)) {
                g.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, 0x6600FF88)
            }
        }
    }
}
