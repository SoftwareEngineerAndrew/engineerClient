package com.engineerclient.terminals

import net.minecraft.SharedConstants
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TerminalHandlerTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private fun pane(color: DyeColor, count: Int = 1) = ItemStack(Items.STAINED_GLASS_PANE.pick(color), count)

    private class Window(val term: TerminalHandler) {
        val slots = SimpleContainer(term.type.windowSize).let { c -> List(c.containerSize) { Slot(c, it, 0, 0) } }

        fun set(slot: Int, item: ItemStack) {
            slots[slot].container.setItem(slot, item)
            term.update(slots, slot)
        }

        fun serverTicks(n: Int) = repeat(n) { term.ticksOpened++; term.tick() }
    }

    private fun panes(red: Set<Int>) = Window(PanesHandler()).also { w ->
        for (i in w.slots.indices) w.set(i, pane(if (i in red) DyeColor.RED else if (inPanes(i)) DyeColor.LIME else DyeColor.BLACK))
    }

    private fun inPanes(i: Int) = i / 9 in 1..3 && i % 9 in 2..6

    // 2026-12-03 16:29: slots 0-13 came one client tick before the rest, and only those four were ever drawn.
    @Test fun aWindowSplitOverTicksIsWhole() {
        val w = Window(RubixHandler({ false }, { false }))
        val colors = mapOf(12 to DyeColor.RED, 13 to DyeColor.BLUE, 14 to DyeColor.BLUE, 21 to DyeColor.BLUE, 22 to DyeColor.BLUE,
            23 to DyeColor.BLUE, 30 to DyeColor.BLUE, 31 to DyeColor.BLUE, 32 to DyeColor.BLUE)
        for (i in 0..13) w.set(i, pane(colors[i] ?: DyeColor.BLACK))
        w.term.tick()
        assertFalse(w.term.ready)
        for (i in 14 until w.slots.size) w.set(i, pane(colors[i] ?: DyeColor.BLACK))
        assertTrue(w.term.ready)
        assertEquals(listOf(12), w.term.solution)
    }

    // 2026-12-03 16:52: the server froze for four seconds on the last click, which came back five times.
    @Test fun aFrozenServerUndoesNothing() {
        val w = panes(setOf(20))
        w.term.predict(20, TerminalHandler.LEFT)
        Thread.sleep(650)
        w.term.tick()
        assertTrue(w.term.solution.isEmpty())
        assertFalse(w.term.canClick(20, TerminalHandler.LEFT))
    }

    @Test fun aClickTheServerNeverTookComesBack() {
        val w = panes(setOf(20))
        w.term.predict(20, TerminalHandler.LEFT)
        w.serverTicks(17)
        assertTrue(w.term.solution.isEmpty())
        w.serverTicks(40)
        assertEquals(listOf(20), w.term.solution)
    }

    // Clicks taken in one server tick are answered in slot order, not click order.
    @Test fun answersInSlotOrderDropNothing() {
        val w = panes(setOf(11, 20))
        w.term.predict(20, TerminalHandler.LEFT)
        w.term.predict(11, TerminalHandler.LEFT)
        w.set(11, pane(DyeColor.LIME))
        assertTrue(w.term.solution.isEmpty())
        w.set(20, pane(DyeColor.LIME))
        w.serverTicks(5)
        assertTrue(w.term.solution.isEmpty())
    }

    @Test fun aClickPassedOverComesBackSoon() {
        val w = panes(setOf(11, 20))
        w.term.predict(20, TerminalHandler.LEFT)
        w.term.predict(11, TerminalHandler.LEFT)
        w.set(11, pane(DyeColor.LIME))
        w.serverTicks(3)
        assertEquals(listOf(20), w.term.solution)
    }

    // A written book glints before and after its click, so only its own answer says it's done.
    @Test fun aGlintingItemStaysDone() {
        val w = Window(StartsWithHandler("W"))
        fun book() = ItemStack(Items.WRITTEN_BOOK).apply { set(DataComponents.CUSTOM_NAME, Component.literal("Written Book")) }
        for (i in w.slots.indices) w.set(i, if (i == 11 || i == 23) book() else pane(DyeColor.BLACK))
        w.term.predict(23, TerminalHandler.LEFT)
        w.term.predict(11, TerminalHandler.LEFT)
        w.set(11, book())
        w.set(23, book())
        w.serverTicks(60)
        assertTrue(w.term.solution.isEmpty())
    }
}
