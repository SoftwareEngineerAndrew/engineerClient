package com.engineerclient.terminals

import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class TermSpeedAidsTest {
    @BeforeEach
    fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    @Test
    fun digitsAreDarkOnBrightFillsAndWhiteOnDarkOnes() {
        for (fill in listOf(0xFFFFFF33, 0xFF00BB99, 0xFF9966FF)) assertTrue(TermSpeedAids.darkReadsBetter(fill.toInt()))
        for (fill in listOf(0xFF0000DD, 0xFF222222)) assertTrue(!TermSpeedAids.darkReadsBetter(fill.toInt()))
    }

    @Test
    fun melodyStepsUntilAlignedHandlesDirectApproachAndWallBounces() {
        assertEquals(0, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 3, direction = 1, targetCol = 3))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 3))
        assertEquals(2, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 1, direction = 1, targetCol = 3))
        assertEquals(3, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 4, direction = 1, targetCol = 3))
        assertEquals(7, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 1))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 5, direction = 1, targetCol = 4))
        assertEquals(2, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 5, direction = 1, targetCol = 3))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 1, direction = -1, targetCol = 2))
    }

    @Test
    fun melodyPingAdjustmentShiftsWindowAndMetronomeWithoutDoubleFiring() {
        var nowNs = 1_000_000_000L
        var pingMs = 200f
        var tps = 20f
        var adjust = true
        val m = MelodyHandler(
            clockNs = { nowNs },
            pingMsProvider = { pingMs },
            tpsProvider = { tps },
            pingAdjustEnabled = { adjust },
        )
        val container = SimpleContainer(m.type.windowSize)
        val slots = List(container.containerSize) { Slot(container, it, 0, 0) }
        fun setBoard(targetCol: Int, pointerCol: Int) {
            for (i in slots.indices) {
                val r = i / 9
                val c = i % 9
                val item = when {
                    (r == 0 || r == 4) && c == targetCol -> ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA))
                    r == 1 && c == 7 -> ItemStack(Items.DYED_TERRACOTTA.pick(DyeColor.LIME))
                    r == 1 && c == pointerCol -> ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.LIME))
                    else -> ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK))
                }
                container.setItem(i, item)
            }
            m.update(slots, -1)
        }

        // Start at col 1, target col 4 (direction=+1). msUntilClick = 1500 - 0 - 200 = 1300ms (before beat 2).
        setBoard(targetCol = 4, pointerCol = 1)
        assertEquals(3, m.stepsUntilAligned())
        assertEquals(-1, m.pollMetronome(nowNs))

        // 320ms later: msUntilClick = 1500 - 320 - 200 = 980ms <= 2*500 -> beat 2 fires early by ping.
        nowNs += 320_000_000L
        assertEquals(2, m.pollMetronome(nowNs))

        // Step to col 2 at +500ms: msUntilClick = 1000 - 0 - 200 = 800ms -> still beat 2, must not double-fire!
        nowNs += 180_000_000L
        setBoard(targetCol = 4, pointerCol = 2)
        assertEquals(2, m.stepsUntilAligned())
        assertEquals(-1, m.pollMetronome(nowNs))

        // 320ms later: msUntilClick = 1000 - 320 - 200 = 480ms -> beat 1 fires early by ping.
        nowNs += 320_000_000L
        assertEquals(1, m.pollMetronome(nowNs))
        assertFalse(m.inClickWindow(nowNs))

        // Step packet arrives at col 3 (500ms after col 2): msUntilClick = 500 - 0 - 200 = 300ms -> still beat 1!
        nowNs += 180_000_000L
        setBoard(targetCol = 4, pointerCol = 3)
        assertEquals(1, m.stepsUntilAligned())
        assertEquals(-1, m.pollMetronome(nowNs))
        assertEquals(0.85f, m.approachProgress(nowNs), 0.01f)

        // 320ms later (180ms before visual alignment): msUntilClick = -20ms -> beat 0 + click window!
        nowNs += 320_000_000L
        assertEquals(0, m.pollMetronome(nowNs))
        assertTrue(m.inClickWindow(nowNs))
        assertEquals(1f, m.approachProgress(nowNs), 0.001f)

        // Disabling ping adjustment shifts back to visual alignment (msUntilClick = +180ms).
        adjust = false
        assertFalse(m.inClickWindow(nowNs))
        assertEquals(180f, m.msUntilClick(nowNs), 0.1f)
    }

    @Test
    fun melodyTimingAdaptsToServerTpsAndObservedStepEma() {
        var nowNs = 1_000_000_000L
        val m = MelodyHandler(
            clockNs = { nowNs },
            pingMsProvider = { 100f },
            tpsProvider = { 15f },
            pingAdjustEnabled = { true },
        )
        val container = SimpleContainer(m.type.windowSize)
        val slots = List(container.containerSize) { Slot(container, it, 0, 0) }
        fun step(pointerCol: Int) {
            for (i in slots.indices) {
                val r = i / 9
                val c = i % 9
                val item = when {
                    (r == 0 || r == 4) && c == 5 -> ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA))
                    r == 1 && c == 7 -> ItemStack(Items.DYED_TERRACOTTA.pick(DyeColor.LIME))
                    r == 1 && c == pointerCol -> ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.LIME))
                    else -> ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK))
                }
                container.setItem(i, item)
            }
            m.update(slots, -1)
        }

        step(1)
        assertTrue(m.stepPeriodMs() > 600f) // 10_000 / 15 = 666.7ms
        nowNs += 650_000_000L
        step(2)
        assertTrue(m.stepPeriodMs() in 640f..670f)
    }

    @Test
    fun risingPitchIncreasesAcrossTerminalAndPeaksAtOneClickLeft() {
        val pFirst = TermSpeedAids.risingPitch(remainingAfterClick = 9, totalClicks = 10)
        val pMid = TermSpeedAids.risingPitch(remainingAfterClick = 5, totalClicks = 10)
        val pOneLeft = TermSpeedAids.risingPitch(remainingAfterClick = 1, totalClicks = 10)
        assertTrue(pMid > pFirst)
        assertEquals(1.9f, pOneLeft)
    }

    @Test
    fun dimRgbaReducesLuminanceWhilePreservingOpacityVisibility() {
        val brightGreen = 0xFF00FF00.toInt()
        val dimmed = TermSpeedAids.dimRgba(brightGreen)
        val a = (dimmed ushr 24) and 0xFF
        val g = (dimmed ushr 8) and 0xFF
        assertTrue(a in 150..200)
        assertTrue(g in 100..130)
    }
}
