package com.engineerclient.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// GUI wave perf (per-provider slot plans): per-provider Decos laid end to end in registration order are exactly what one
// shared Deco gives when the providers decorate it in order (ops, objects, hide, count text) -- the shadow mode's comparison.
class SlotPlanPerProviderTest {
    private fun a(d: SlotPlan.Deco) {
        d.fill(0, 0, 16, 16, 0x11)
        d.textOver("A", 1f, 2f, 0.5f, -1)
        d.hide = true
    }

    private fun b(d: SlotPlan.Deco) {
        d.outline(0x22)
        d.textOver("B", 3f, 4f, 1f, -2)
        d.fillOver(0, 0, 16, 1, 0x44)
        d.countText = "7"
    }

    private fun c(d: SlotPlan.Deco) {
        d.itemNoDecorations()
    }

    private fun entry(): SlotPlan.SlotEntry {
        val e = SlotPlan.SlotEntry()
        a(e.deco(0)); b(e.deco(1)); c(e.deco(2))
        SlotPlan.merge(e, 3)
        return e
    }

    @Test fun perProviderPlansEqualOneSharedPlan() {
        val ref = SlotPlan.Deco()
        a(ref); b(ref); c(ref)
        val e = entry()
        assertTrue(SlotPlan.sameOps(ref.head, ref.headCount, ref.objs, e, true, 3))
        assertTrue(SlotPlan.sameOps(ref.tail, ref.tailCount, ref.objs, e, false, 3))
        assertEquals(ref.hide, e.hide)
        assertEquals(ref.countText, e.countText)
    }

    @Test fun mergeIsStickyHideAndLastCountText() {
        val e = SlotPlan.SlotEntry()
        e.deco(0).countText = "1"
        e.deco(1).hide = true
        e.deco(2).countText = "3"
        SlotPlan.merge(e, 3)
        assertTrue(e.hide)
        assertEquals("3", e.countText)
        e.deco(1).hide = false
        e.deco(2).countText = null
        SlotPlan.merge(e, 3)
        assertFalse(e.hide)
        assertEquals("1", e.countText)
    }

    @Test fun shadowCatchesAStaleProvider() {
        val ref = SlotPlan.Deco()
        a(ref); b(ref); c(ref)
        val e = entry()
        // provider B's input moved but its epoch didn't: its old ops are replayed
        e.deco(1).clear()
        e.deco(1).outline(0x23)
        assertFalse(SlotPlan.sameOps(ref.head, ref.headCount, ref.objs, e, true, 3))
        // a different text object is a mismatch too
        val e2 = entry()
        e2.deco(1).clear()
        e2.deco(1).outline(0x22)
        e2.deco(1).textOver("C", 3f, 4f, 1f, -2)
        e2.deco(1).fillOver(0, 0, 16, 1, 0x44)
        assertFalse(SlotPlan.sameOps(ref.tail, ref.tailCount, ref.objs, e2, false, 3))
    }

    // G-B2: release drops every stack / screen / plan object reference
    @Test fun releaseDropsReferences() {
        val e = entry()
        e.screen = Any()
        e.release()
        assertNull(e.screen)
        assertNull(e.stack)
        assertNull(e.countText)
        for (d in e.decos) {
            assertEquals(0, d!!.objCount)
            assertEquals(0, d.headCount)
        }
    }

    // G-B3: a plan that hides the slot body still runs the after-body work (tail ops + Search Bar shading)
    @Test fun hiddenSlotRunsAfterBody() {
        val src = java.nio.file.Files.readString(java.nio.file.Path.of("src/gui/SlotPlan.kt"))
        val begin = src.substring(src.indexOf("fun beginSlot("), src.indexOf("fun afterBody("))
        assertTrue(begin.contains("if (hiddenByPlan && io.github.aeterna.gui.GuiWaveStats.slotHiddenTail)"))
        assertTrue(begin.contains("afterBody(graphics, slot)"))
        val after = src.substring(src.indexOf("fun afterBody("), src.indexOf("fun endSlot("))
        assertTrue(after.contains("endSlot(graphics, slot)") && after.contains("SearchBar.shadeSlot(graphics, slot)"))
    }
}
