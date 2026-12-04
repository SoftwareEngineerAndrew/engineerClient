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
        // Ordered (Numbers): keeps exact 1 -> 2 -> 3 order regardless of anchor.
        assertArrayEquals(
            intArrayOf(11, 25, 13),
            TermSpeedAids.computePath(listOf(11, 25, 13, 30), ordered = true, anchorSlot = 30, maxLen = 3),
        )

        // Unordered (Panes/Select/StartsWith): greedy nearest-neighbor starting from anchorSlot.
        // Slot 11 (r=1,c=2) -> Slot 12 (r=1,c=3) -> Slot 13 (r=1,c=4) -> skips far Slot 34.
        assertArrayEquals(
            intArrayOf(11, 12, 13),
            TermSpeedAids.computePath(listOf(34, 13, 12, 11), ordered = false, anchorSlot = 11, maxLen = 3),
        )
    }

    @Test
    fun primaryTargetPrefersHoveredValidSlotForUnorderedAndFollowsOrderForOrdered() {
        // Unordered: if mouse is already over valid slot 34, keep 34 bright (never fight the player's hand).
        assertEquals(34, TermSpeedAids.primaryTarget(listOf(11, 12, 34), ordered = false, hoveredSlot = 34, lastClicked = 11))
        // Ordered: always highlights the strict next required target (11).
        assertEquals(11, TermSpeedAids.primaryTarget(listOf(11, 12, 34), ordered = true, hoveredSlot = 34, lastClicked = 11))
    }

    @Test
    fun melodyStepsUntilAlignedHandlesDirectApproachAndWallBounces() {
        assertEquals(0, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 3, direction = 1, targetCol = 3))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 3))
        assertEquals(2, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 1, direction = 1, targetCol = 3))
        // Bounce off wall 5: 4 -> 5 -> 4 -> 3 (3 steps)
        assertEquals(3, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 4, direction = 1, targetCol = 3))
        // Just passed column 1 going right: 2->3->4->5->4->3->2->1 (7 steps)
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
