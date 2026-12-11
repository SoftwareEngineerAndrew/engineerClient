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

    // Recorded 2026-12-03 16:29: slots 0-13 arrived 1 client tick before the rest; only those 4 ever drawn.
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

    // Recorded 2026-12-03 16:52: server froze 4 s on last click, which came back 5 times.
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

    // clicks in one server tick answered in slot order, not click order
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

    // written book glints before+after click -> only its own answer marks done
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

    @Test
    fun numbersPopOutOnlyWithItsSubsetting() {
        val t = NumbersHandler().apply { solution.addAll(listOf(14, 11, 30)) }
        assertEquals(-1, TermSpeedAids.primaryFor(t, numbers = false))
        assertEquals(14, TermSpeedAids.primaryFor(t, numbers = true))
    }

    @Test fun followingTheRouteKeepsItsTail() {
        val w = panes(setOf(11, 13, 20, 24, 33))
        val planned = w.term.route.toList()
        assertEquals(setOf(11, 13, 20, 24, 33), planned.toSet())
        w.term.predict(planned[0], TerminalHandler.LEFT)
        assertEquals(planned.drop(1), w.term.route)
    }

    @Test fun clickingOffTheRouteReplansFromThere() {
        val w = panes(setOf(11, 13, 20, 24, 33))
        val off = w.term.route.last()
        w.term.predict(off, TerminalHandler.LEFT)
        val rest = setOf(11, 13, 20, 24, 33) - off
        assertEquals(ClickRoute.plan(rest.toList(), off), w.term.route)
    }

    // Recorded 2026-12-10 13:04: a skip from row 1 left row 1's clay lime with row 3's.
    @Test fun aSkipToTheLastRowCanClickIt() {
        val w = Window(MelodyHandler())
        val clay = { c: DyeColor -> ItemStack(Items.DYED_TERRACOTTA.pick(c)) }
        for (i in w.slots.indices) w.set(i, when {
            i % 9 == 7 && i / 9 in 1..3 -> clay(if (i == 16 || i == 34) DyeColor.LIME else DyeColor.RED)
            i == 3 || i == 39 -> pane(DyeColor.MAGENTA)
            i == 30 -> pane(DyeColor.LIME)
            i / 9 in 1..3 && i % 9 in 1..5 -> pane(DyeColor.RED)
            else -> pane(DyeColor.BLACK)
        })
        assertTrue(w.term.canClick(34, TerminalHandler.LEFT))
        assertFalse(w.term.canClick(16, TerminalHandler.LEFT))
    }
}
