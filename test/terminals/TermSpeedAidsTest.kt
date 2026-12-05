package com.engineerclient.terminals

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TermSpeedAidsTest {

    @Test
    fun digitsAreDarkOnBrightFillsAndWhiteOnDarkOnes() {
        for (fill in listOf(0xFFFFFF33, 0xFF00BB99, 0xFF9966FF)) assertTrue(TermSpeedAids.darkReadsBetter(fill.toInt()))
        for (fill in listOf(0xFF0000DD, 0xFF222222)) assertTrue(!TermSpeedAids.darkReadsBetter(fill.toInt()))
    }

    @Test
    fun computePathPreservesOrderWhenOrderedAndUsesNearestNeighborWhenUnordered() {
        assertArrayEquals(
            intArrayOf(11, 25, 13),
            TermSpeedAids.computePath(listOf(11, 25, 13, 30), ordered = true, anchorSlot = 30, maxLen = 3),
        )

        // Unordered: greedy nearest neighbour from the anchor slot, skipping far slot 34.
        assertArrayEquals(
            intArrayOf(11, 12, 13),
            TermSpeedAids.computePath(listOf(34, 13, 12, 11), ordered = false, anchorSlot = 11, maxLen = 3),
        )
    }

    @Test
    fun primaryTargetPrefersHoveredValidSlotForUnorderedAndFollowsOrderForOrdered() {
        // Never fight the player's hand: a hovered valid slot stays the target.
        assertEquals(34, TermSpeedAids.primaryTarget(listOf(11, 12, 34), ordered = false, hoveredSlot = 34, lastClicked = 11))
        assertEquals(11, TermSpeedAids.primaryTarget(listOf(11, 12, 34), ordered = true, hoveredSlot = 34, lastClicked = 11))
    }

    @Test
    fun melodyStepsUntilAlignedHandlesDirectApproachAndWallBounces() {
        assertEquals(0, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 3, direction = 1, targetCol = 3))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 3))
        assertEquals(2, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 1, direction = 1, targetCol = 3))
        assertEquals(3, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 4, direction = 1, targetCol = 3))
        assertEquals(7, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 1))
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
