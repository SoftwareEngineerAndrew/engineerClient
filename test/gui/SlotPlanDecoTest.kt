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
}
