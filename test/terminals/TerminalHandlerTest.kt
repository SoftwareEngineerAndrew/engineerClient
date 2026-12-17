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
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File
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

    private fun numbersBoard(pingTicks: Int = 0): Pair<Window, List<Int>> {
        val slotsOrder = (1..2).flatMap { r -> (2..6).map { c -> r * 9 + c } }
        val w = Window(NumbersHandler { pingTicks })
        for (i in w.slots.indices) {
            val idx = slotsOrder.indexOf(i)
            w.set(i, if (idx >= 0) pane(DyeColor.RED, idx + 1) else pane(DyeColor.BLACK))
        }
        return w to slotsOrder
    }

    @Test fun numbersRecoversInstantlyOnWrongNumberChat() {
        val (w, numSlots) = numbersBoard()
        val handler = w.term as NumbersHandler
        handler.predict(numSlots[0], TerminalHandler.LEFT)
        handler.predict(numSlots[1], TerminalHandler.LEFT)
        assertTrue(handler.isPending(numSlots[0]))
        assertTrue(handler.isPending(numSlots[1]))
        assertEquals(numSlots[2], handler.solution.first())

        handler.onWrongNumber()
        assertFalse(handler.isPending(numSlots[0]))
        assertFalse(handler.isPending(numSlots[1]))
        assertEquals(numSlots[0], handler.solution.first())
    }

    @Test fun numbersTimesOutQuicklyWithCascadeAndHighPingExtensionAndFrozenImmunity() {
        val (w, numSlots) = numbersBoard(pingTicks = 0)
        val handler = w.term as NumbersHandler
        handler.predict(numSlots[0], TerminalHandler.LEFT)
        handler.predict(numSlots[1], TerminalHandler.LEFT)
        handler.predict(numSlots[2], TerminalHandler.LEFT)

        w.serverTicks(10)
        assertEquals(numSlots[3], handler.solution.first())
        // 11th server tick (> 10): #1 times out and cascades to #2 and #3.
        w.serverTicks(1)
        assertEquals(numSlots[0], handler.solution.first())
        assertFalse(handler.isPending(numSlots[0]))
        assertFalse(handler.isPending(numSlots[1]))
        assertFalse(handler.isPending(numSlots[2]))
        assertTrue(handler.canClick(numSlots[0], TerminalHandler.LEFT))

        // Frozen server (wall time passes with 0 server ticks) must not revert.
        handler.predict(numSlots[0], TerminalHandler.LEFT)
        Thread.sleep(550)
        handler.tick()
        assertTrue(handler.isPending(numSlots[0]))

        // High ping (10 ticks = ~500ms) extends timeout to 14 ticks.
        val (hw, hSlots) = numbersBoard(pingTicks = 10)
        hw.term.predict(hSlots[0], TerminalHandler.LEFT)
        hw.serverTicks(13)
        assertTrue(hw.term.isPending(hSlots[0]))
        hw.serverTicks(2)
        assertFalse(hw.term.isPending(hSlots[0]))
        assertEquals(hSlots[0], hw.term.solution.first())
    }

    @Test fun instantSafetyBufferBlocksFirstClickWithoutHidingEarlySlots() {
        val rng = kotlin.random.Random(42)
        repeat(20) {
            assertTrue(InstantGui.rollSafetyBufferMs(rng) in InstantGui.BUFFER_MIN_MS..InstantGui.BUFFER_MAX_MS)
        }
        val t = PanesHandler()
        t.instantBufferMs = 60L
        val slots = SimpleContainer(t.type.windowSize).let { c -> List(c.containerSize) { Slot(c, it, 0, 0) } }
        slots[11].container.setItem(11, pane(DyeColor.RED))
        t.update(slots, 11)
        // Early slot still renders while buffer is active.
        assertTrue(t.look(11) != null)
        assertTrue(t.instantBufferActive(t.timeOpened + 30L))
        assertFalse(t.instantBufferActive(t.timeOpened + 65L))
        t.predict(11, TerminalHandler.LEFT)
        assertFalse(t.instantBufferActive(t.timeOpened + 30L))
    }

    @Test fun rubixBlocksSecondRightClickUntilConfirmedButAllowsRapidLeftClicks() {
        // Target = RED; slot 12 is YELLOW (clicks = -2 -> 2 right clicks); rest are RED.
        val w = Window(RubixHandler(leftOnly = { false }, leastMovement = { false }))
        val grid = intArrayOf(12, 13, 14, 21, 22, 23, 30, 31, 32)
        for (i in w.slots.indices) {
            val c = when (i) {
                12 -> DyeColor.YELLOW
                in grid -> DyeColor.RED
                else -> DyeColor.BLACK
            }
            w.set(i, pane(c))
        }
        assertTrue(w.term.canClick(12, TerminalHandler.RIGHT))
        w.term.predict(12, TerminalHandler.RIGHT)
        assertTrue(w.term.isPending(12))
        // Still needs 1 more right click (-1), but double right-click on same tile is blocked while pending.
        assertTrue(w.term.look(12) != null)
        assertFalse(w.term.canClick(12, TerminalHandler.RIGHT))
        assertFalse(w.term.click(12, TerminalHandler.RIGHT))

        // Server confirms 1st right click (YELLOW -> ORANGE): 2nd right click unlocks immediately.
        w.set(12, pane(DyeColor.ORANGE))
        assertFalse(w.term.isPending(12))
        assertTrue(w.term.canClick(12, TerminalHandler.RIGHT))

        // Rapid left-clicks on a +2 slot (BLUE -> RED -> ORANGE? wait: ORDER is RED, ORANGE, YELLOW, GREEN, BLUE -> GREEN to RED = +2) are NOT blocked.
        val lw = Window(RubixHandler(leftOnly = { false }, leastMovement = { false }))
        for (i in lw.slots.indices) {
            val c = when (i) {
                12 -> DyeColor.GREEN
                in grid -> DyeColor.RED
                else -> DyeColor.BLACK
            }
            lw.set(i, pane(c))
        }
        assertTrue(lw.term.canClick(12, TerminalHandler.LEFT))
        lw.term.predict(12, TerminalHandler.LEFT)
        assertTrue(lw.term.canClick(12, TerminalHandler.LEFT))
    }

    @Test fun awaitingServerCloseTracksLastClickAndSnapsBackIfDropped() {
        // Panes: last click enters awaitingServerClose, dropped click snaps back.
        val pw = panes(setOf(20))
        assertFalse(pw.term.awaitingServerClose)
        pw.term.predict(20, TerminalHandler.LEFT)
        assertTrue(pw.term.awaitingServerClose)
        pw.serverTicks(41)
        assertFalse(pw.term.awaitingServerClose)

        // Numbers: snaps back on wrong number; disabled when orderOverride (/termsim inf) is active.
        val (nw, numSlots) = numbersBoard()
        val nh = nw.term as NumbersHandler
        for (s in numSlots) nh.predict(s, TerminalHandler.LEFT)
        assertTrue(nh.awaitingServerClose)
        nh.onWrongNumber()
        assertFalse(nh.awaitingServerClose)

        val prevOverride = NumbersHandler.orderOverride
        try {
            NumbersHandler.orderOverride = { emptyList() }
            assertFalse(nh.awaitingServerClose)
        } finally {
            NumbersHandler.orderOverride = prevOverride
        }

        // Melody: clicking final button while aligned enters awaitingServerClose; moving pointer off-target snaps back.
        val mw = Window(MelodyHandler())
        val clay = { c: DyeColor -> ItemStack(Items.DYED_TERRACOTTA.pick(c)) }
        fun setMelody(pointerSlot: Int, targetCol: Int = 3) {
            for (i in mw.slots.indices) {
                val r = i / 9
                val c = i % 9
                mw.set(i, when {
                    (r == 0 || r == 4) && c == targetCol -> pane(DyeColor.MAGENTA)
                    r == 3 && c == 7 -> clay(DyeColor.LIME)
                    i == pointerSlot -> pane(DyeColor.LIME)
                    r in 1..3 && c in 1..5 -> pane(DyeColor.RED)
                    else -> pane(DyeColor.BLACK)
                })
            }
        }
        setMelody(pointerSlot = 30, targetCol = 3) // row 3, col 3 == targetCol 3
        val mh = mw.term as MelodyHandler
        assertFalse(mh.awaitingServerClose)
        assertTrue(mh.click(34, TerminalHandler.LEFT))
        assertTrue(mh.awaitingServerClose)
        // Pointer moves past target column without closing -> snaps back.
        setMelody(pointerSlot = 31, targetCol = 3)
        assertFalse(mh.awaitingServerClose)
        // Clicking while aligned and timing out (> 15 server ticks) also snaps back.
        setMelody(pointerSlot = 30, targetCol = 3)
        assertTrue(mh.click(34, TerminalHandler.LEFT))
        assertTrue(mh.awaitingServerClose)
        mw.serverTicks(16)
        assertFalse(mh.awaitingServerClose)
    }

    @Test fun melodyEarlyRoundsWaitingOverlayToggleAndClear() {
        val clay = { c: DyeColor -> ItemStack(Items.DYED_TERRACOTTA.pick(c)) }
        fun setBoard(w: Window, buttonRow: Int, pointerSlot: Int, targetCol: Int = 3) {
            for (i in w.slots.indices) {
                val r = i / 9
                val c = i % 9
                w.set(i, when {
                    (r == 0 || r == 4) && c == targetCol -> pane(DyeColor.MAGENTA)
                    r == buttonRow && c == 7 -> clay(DyeColor.LIME)
                    i == pointerSlot -> pane(DyeColor.LIME)
                    r in 1..3 && c in 1..5 -> pane(DyeColor.RED)
                    else -> pane(DyeColor.BLACK)
                })
            }
        }

        // Default / sub-toggle OFF: rows 1 and 2 do not enter awaitingServerClose, row 3 does.
        val offW = Window(MelodyHandler(earlyRoundsOverlayEnabled = { false }))
        setBoard(offW, buttonRow = 1, pointerSlot = 12, targetCol = 3)
        assertTrue(offW.term.click(16, TerminalHandler.LEFT))
        assertFalse(offW.term.awaitingServerClose)

        setBoard(offW, buttonRow = 2, pointerSlot = 21, targetCol = 3)
        assertTrue(offW.term.click(25, TerminalHandler.LEFT))
        assertFalse(offW.term.awaitingServerClose)

        setBoard(offW, buttonRow = 3, pointerSlot = 30, targetCol = 3)
        assertTrue(offW.term.click(34, TerminalHandler.LEFT))
        assertTrue(offW.term.awaitingServerClose)

        // Sub-toggle ON: rows 1 and 2 enter awaitingServerClose and clear on row advance, miss, timeout, or toggle off.
        var earlyEnabled = true
        val onW = Window(MelodyHandler(earlyRoundsOverlayEnabled = { earlyEnabled }))

        // Row 1 aligned click -> waiting on server.
        setBoard(onW, buttonRow = 1, pointerSlot = 12, targetCol = 3)
        assertTrue(onW.term.click(16, TerminalHandler.LEFT))
        assertTrue(onW.term.awaitingServerClose)
        assertTrue(TermSpeedAids.showsDoneWaiting(onW.term, enabled = true))
        assertFalse(TermSpeedAids.showsDoneWaiting(onW.term, enabled = false))

        // Advance to row 2 (even with identical targetCol = 3) -> clears immediately.
        setBoard(onW, buttonRow = 2, pointerSlot = 21, targetCol = 3)
        assertFalse(onW.term.awaitingServerClose)

        // Row 2 aligned click -> waiting on server, then pointer steps off-target -> snaps back.
        assertTrue(onW.term.click(25, TerminalHandler.LEFT))
        assertTrue(onW.term.awaitingServerClose)
        setBoard(onW, buttonRow = 2, pointerSlot = 22, targetCol = 3)
        assertFalse(onW.term.awaitingServerClose)

        // Row 2 timeout (> 15 server ticks) also clears.
        setBoard(onW, buttonRow = 2, pointerSlot = 21, targetCol = 3)
        assertTrue(onW.term.click(25, TerminalHandler.LEFT))
        assertTrue(onW.term.awaitingServerClose)
        onW.serverTicks(16)
        assertFalse(onW.term.awaitingServerClose)

        // Toggling sub-setting off mid-wait immediately hides waiting state on early rounds.
        setBoard(onW, buttonRow = 1, pointerSlot = 12, targetCol = 3)
        assertTrue(onW.term.click(16, TerminalHandler.LEFT))
        assertTrue(onW.term.awaitingServerClose)
        earlyEnabled = false
        assertFalse(onW.term.awaitingServerClose)
    }

    @Test fun allWaitingOverlayDrawSitesCheckMainToggle() {
        fun loadClassNode(relPath: String): ClassNode {
            val bytes = System.getProperty("java.class.path").split(File.pathSeparator)
                .map(::File).filter { it.isDirectory }
                .asSequence().map { File(it, relPath) }.first { it.isFile }.readBytes()
            return ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
        }

        fun callsIn(relPath: String) = loadClassNode(relPath).methods
            .flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
            .map { "${it.owner}.${it.name}" }

        fun stringsIn(relPath: String) = loadClassNode(relPath).methods
            .flatMap { it.instructions.filterIsInstance<LdcInsnNode>() }
            .mapNotNull { it.cst as? String }

        assertTrue("com/engineerclient/terminals/Terminals.getDoneWaitingOverlay" in callsIn("com/engineerclient/terminals/TermSpeedAids.class"))
        assertTrue("com/engineerclient/terminals/TermSpeedAids.showsDoneWaiting" in callsIn("com/engineerclient/terminals/TermStyles.class"))
        assertTrue("com/engineerclient/terminals/TermSpeedAids.showsDoneWaiting" in callsIn("com/engineerclient/terminals/TermSolver.class"))
        assertFalse("com/engineerclient/terminals/TerminalHandler.getAwaitingServerClose" in callsIn("com/engineerclient/terminals/TermStyles.class"))
        assertFalse("com/engineerclient/terminals/TerminalHandler.getAwaitingServerClose" in callsIn("com/engineerclient/terminals/TermSolver.class"))
        assertFalse("com/engineerclient/terminals/TerminalHandler.isPending" in callsIn("com/engineerclient/terminals/TermStyles.class"))
        assertFalse("com/engineerclient/terminals/TerminalHandler.isPending" in callsIn("com/engineerclient/terminals/TermSolver.class"))

        val terminalStrings = stringsIn("com/engineerclient/terminals/Terminals.class")
        assertTrue("Done Waiting Overlay" in terminalStrings)
        assertTrue("Melody Early Rounds" in terminalStrings)
    }
}
