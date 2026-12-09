package com.engineerclient.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Slot plan decoration buffers: ops keep their order (back fills -> outline -> item redraw -> fills over the item), front
// (TAIL) ops are separate, buffers grow without losing ops, and clear() resets everything a replan must reset.
class SlotPlanDecoTest {
    @Test fun opsKeepOrderAndSplitHeadTail() {
        val d = SlotPlan.Deco()
        d.fill(0, 0, 16, 16, 0x11)
        d.outline(0x22)
        d.itemNoDecorations()
        d.fill(2, 13, 14, 15, 0x33)
        d.fillOver(0, 0, 16, 1, 0x44)
        assertEquals(4, d.headCount)
        assertEquals(1, d.tailCount)
        assertEquals(SlotPlan.OP_FILL, d.head[0])
        assertEquals(0x11, d.head[5])
        assertEquals(SlotPlan.OP_OUTLINE, d.head[6])
        assertEquals(SlotPlan.OP_ITEM, d.head[12])
        assertEquals(SlotPlan.OP_FILL, d.head[18])
        assertEquals(13, d.head[20])
        assertEquals(0x44, d.tail[5])
    }

    @Test fun buffersGrowAndClearResets() {
        val d = SlotPlan.Deco()
        repeat(40) { d.fill(it, 0, it + 1, 1, it) }
        repeat(40) { d.fillOver(it, 0, it + 1, 1, it) }
        assertEquals(40, d.headCount)
        assertEquals(40, d.tailCount)
        assertEquals(39, d.head[39 * 6 + 5])
        assertEquals(39, d.tail[39 * 6 + 5])
        d.hide = true
        d.countText = "§c3"
        d.clear()
        assertEquals(0, d.headCount)
        assertEquals(0, d.tailCount)
        assertFalse(d.hide)
        assertNull(d.countText)
        assertTrue(d.head.size >= 40 * 6, "grown buffer is kept for reuse")
    }

    @Test fun textAndBlitOpsKeepTheirObjectsAndClearDropsThem() {
        val d = SlotPlan.Deco()
        val tex = net.minecraft.resources.Identifier.fromNamespaceAndPath("engineerclient", "textures/rarity_circle.png")
        d.blit(tex, 0x7F00FF00)
        d.textOver("Sh", 0f, 0f, 2f / 3f, -1)
        d.textOver("5", 11f, 9f, 1f, -1)
        assertEquals(1, d.headCount)
        assertEquals(2, d.tailCount)
        assertEquals(SlotPlan.OP_BLIT, d.head[0])
        assertTrue(d.objs[d.head[4]] === tex)
        assertEquals(SlotPlan.OP_TEXT, d.tail[0])
        assertEquals("Sh", d.objs[d.tail[4]])
        assertEquals(2f / 3f, Float.fromBits(d.tail[3]))
        assertEquals("5", d.objs[d.tail[6 + 4]])
        assertEquals(11f, Float.fromBits(d.tail[6 + 1]))
        repeat(10) { d.textOver("x$it", 0f, 0f, 1f, -1) }
        assertEquals(13, d.objCount)
        d.clear()
        assertEquals(0, d.objCount)
        assertTrue(d.objs.all { it == null }, "replan drops text/texture references")
    }

    // Per-slot draw hooks replaced by SlotPlan providers (no WrapOperation varargs array, no per-slot CallbackInfo).
    @Test fun perSlotHooksAreProviders() {
        val slot = java.nio.file.Files.readString(java.nio.file.Path.of("src/mixin/ContainerSlotMixin.java"))
        assertFalse(slot.contains("WrapOperation"))
        assertFalse(slot.contains("drawRarity") || slot.contains("drawJunk") || slot.contains("drawBook") || slot.contains("drawQueuedHighlight"))
        val pf = java.nio.file.Files.readString(java.nio.file.Path.of("src/mixin/PartyFinderMixin.java"))
        assertFalse(pf.contains("method = \"extractSlot\""))
        val init = java.nio.file.Files.readString(java.nio.file.Path.of("src/EngineerClient.kt"))
        val order = listOf("BetterPartyFinder.slotPlanProvider", "Visibility.slotPlanProvider", "PingMenus.slotPlanProvider").map { init.indexOf(it) }
        assertTrue(order.all { it >= 0 } && order == order.sorted(), "providers registered in the old draw order")
    }
}
