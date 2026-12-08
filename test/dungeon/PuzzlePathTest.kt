package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.puzzlesolvers.BoulderSearch
import com.adm.features.impl.dungeon.puzzlesolvers.IceFillPath
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PuzzlePathTest {
    private fun mask(vararg cells: Int) = cells.fold(0L) { m, c -> m or (1L shl c) }

    private fun assertCovers(w: Int, free: Long, start: Int, end: Int, path: IntArray?) {
        assertNotNull(path)
        assertEquals(start, path.first())
        assertEquals(end, path.last())
        assertEquals(free, mask(*path))
        assertEquals(java.lang.Long.bitCount(free), path.size)
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            val step = if (a / w == b / w) kotlin.math.abs(a - b) else if (a % w == b % w) kotlin.math.abs(a - b) / w else 0
            assertEquals(1, step, "cells $a and $b aren't neighbours")
        }
    }

    @Test fun iceFillTableFloor() {
        val free = mask(1, 2, 5, 4, 3, 6, 7, 10)
        assertContentEquals(intArrayOf(1, 2, 5, 4, 3, 6, 7, 10), IceFillPath.solve(3, 4, free, 1, 10))
    }

    @Test fun iceFillReroutesFromAnyCell() {
        val free = (0 until 25).fold(0L) { m, c -> if (c == 6 || c == 7) m else m or (1L shl c) } or (1L shl 27)
        assertCovers(5, free, 2, 27, IceFillPath.solve(5, 6, free, 2, 27))
    }

    @Test fun iceFillParityHasNoPath() {
        val free = (0 until 9).fold(0L) { m, c -> m or (1L shl c) } or (1L shl 10)
        assertNull(IceFillPath.solve(3, 4, free, 1, 10))
    }

    @Test fun boulderOpenBoardNeedsNoPush() {
        assertContentEquals(intArrayOf(), BoulderSearch.solve(0L) { true })
    }

    // Odin's fixed answers: board, its pushes (cell * 4 + dir), the fewest pushes
    private class Board(val board: Long, val table: IntArray, val fewest: Int)

    private val odin = listOf(
        Board(0x105e94e0b87L, intArrayOf(77, 129), 1),
        Board(0x20f7bb8ee80L, intArrayOf(78, 98, 126, 121), 3),
        Board(0x31dda33f8c1L, intArrayOf(70, 129), 2),
        Board(0x24a228a8a22L, intArrayOf(133), 1),
        Board(0x7e94e0b86L, intArrayOf(37), 1),
        Board(0x3e448bf80L, intArrayOf(54, 82, 110, 138, 133), 2),
        Board(0x5754d0500L, intArrayOf(105), 1),
        Board(0x25202a7d555L, intArrayOf(50, 133), 2),
    )

    @Test fun boulderReplaysOdinAndBeatsIt() {
        for (o in odin) {
            var b = o.board
            for (p in o.table) b = assertNotNull(BoulderSearch.push(b, BoulderSearch.reach(b), p), "push $p on ${o.board}")
            assertEquals(true, BoulderSearch.reach(b) and (0x7FL shl 35) != 0L)
            assertEquals(o.fewest, BoulderSearch.solve(o.board) { true }?.size)
        }
    }

    @Test fun boulderDeadBoards() {
        val row = 0x7FL shl 35
        assertNull(BoulderSearch.solve(row) { true })
        // only hole in the corner, boulder above it
        assertNull(BoulderSearch.solve((row and (1L shl 35).inv()) or (1L shl 28)) { true })
        assertNotNull(BoulderSearch.solve((row and (1L shl 36).inv()) or (1L shl 29)) { true })
    }

    @Test fun boulderWallTakesTwoPushes() {
        val wall = (7 until 14).fold(0L) { m, c -> m or (1L shl c) }
        assertEquals(2, BoulderSearch.solve(wall) { true }?.size)
    }
}
