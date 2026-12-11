package com.engineerclient.dungeon

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// S03 (spikes.py 1210-200752: 6.3 ms inside one tick): the room is solved offline. Regenerate the resource with
// EC_REGEN_TICTACTOE=1 on this test after changing TicTacToeGenerator.
class TicTacToeTableTest {
    private val resource = Path.of("src/resources" + TicTacToeTable.PATH)

    private fun bytes(t: LongArray): ByteArray = ByteArrayOutputStream().also { b -> DataOutputStream(b).use { d -> t.forEach(d::writeLong) } }.toByteArray()

    @Test
    fun checkedInTableEqualsTheGenerator() {
        val fresh = bytes(TicTacToeGenerator.table())
        if (System.getenv("EC_REGEN_TICTACTOE") == "1") Files.write(resource, fresh)
        assertArrayEquals(fresh, Files.readAllBytes(resource), "table.bin drifted from TicTacToeGenerator: regenerate (EC_REGEN_TICTACTOE=1)")
    }

    @Test
    fun runtimeDecodingAgreesWithTheGeneratorOnEveryBoard() {
        for (i in 0 until TicTacToeTable.BOARDS) {
            val b = TicTacToeGenerator.board(i)
            val xs = b.count { it == 'X' }; val os = b.count { it == 'O' }
            if (xs != os && xs != os + 1) continue
            assertEquals(i, TicTacToeTable.index(b.toCharArray()))
            assertEquals(if (xs == os + 1) TicTacToeGenerator.moves(b).fold(0) { m, c -> m or (1 shl c) } else 0, TicTacToeTable.moves(i), b)
            for (k in 0 until 9) assertEquals(TicTacToeGenerator.loses(b, k), TicTacToeTable.loses(i, k), "$b $k")
            if (!TicTacToeGenerator.won(b, 'X') && !TicTacToeGenerator.won(b, 'O') && (xs + os) % 2 == 0) {
                val ans = TicTacToeGenerator.answers(b)
                for (r in 0 until 9) {
                    val after = if (b[r] == ' ') TicTacToeGenerator.put(b, r, 'X') else null
                    assertEquals(after?.let { ans[it] } ?: TicTacToeTable.NONE, TicTacToeTable.answer(i, r), "$b reply $r")
                }
            }
        }
    }

    // ---- independent of TicTacToeGenerator: a plain minimax whose side to move comes from the board (the room, X, moves first).
    // cp41-cp45 shipped a table whose generator cached values by board only while asking about room-to-move boards with O to
    // move; the poisoned values lost 86% of real games (the user's 1210 22:20 loss: corner opening, table said cell 8). The old
    // test only compared the table with that same generator.
    private val clean = HashMap<String, Int>()

    private fun xs(b: String) = b.count { it == 'X' }
    private fun os(b: String) = b.count { it == 'O' }
    private fun legal(b: String) = xs(b) == os(b) || xs(b) == os(b) + 1
    private fun over(b: String) = TicTacToeGenerator.won(b, 'X') || TicTacToeGenerator.won(b, 'O') || ' ' !in b

    // 1 room wins, 0 tie, -1 player wins; legal boards only
    private fun minimax(b: String): Int = clean.getOrPut(b) {
        when {
            TicTacToeGenerator.won(b, 'X') -> 1
            TicTacToeGenerator.won(b, 'O') -> -1
            ' ' !in b -> 0
            xs(b) == os(b) -> b.indices.filter { b[it] == ' ' }.maxOf { minimax(TicTacToeGenerator.put(b, it, 'X')) }
            else -> b.indices.filter { b[it] == ' ' }.minOf { minimax(TicTacToeGenerator.put(b, it, 'O')) }
        }
    }

    private fun bestPlayer(b: String): Set<Int> {
        val free = b.indices.filter { b[it] == ' ' }
        val low = free.minOf { minimax(TicTacToeGenerator.put(b, it, 'O')) }
        return free.filter { minimax(TicTacToeGenerator.put(b, it, 'O')) == low }.toSet()
    }

    private fun bestRoom(b: String): List<Int> {
        val free = b.indices.filter { b[it] == ' ' }
        val top = free.maxOf { minimax(TicTacToeGenerator.put(b, it, 'X')) }
        return free.filter { minimax(TicTacToeGenerator.put(b, it, 'X')) == top }
    }

    private fun mask(cells: Iterable<Int>) = cells.fold(0) { m, c -> m or (1 shl c) }

    @Test
    fun everyHighlightIsAMinimaxBestMoveAndEveryLosingClickIsBlocked() {
        for (i in 0 until TicTacToeTable.BOARDS) {
            val b = TicTacToeGenerator.board(i)
            if (!legal(b) || over(b)) continue
            if (xs(b) == os(b) + 1) {
                val moves = TicTacToeTable.moves(i)
                assertTrue(moves != 0 && moves and mask(bestPlayer(b)).inv() == 0, "player to move on '$b': table ${moves.toString(2)} best ${bestPlayer(b)}")
                for (k in 0 until 9) {
                    val loses = b[k] == ' ' && minimax(TicTacToeGenerator.put(b, k, 'O')) == 1
                    assertEquals(loses, TicTacToeTable.loses(i, k), "'$b' click $k")
                }
            } else {
                for (r in bestRoom(b)) {
                    val after = TicTacToeGenerator.put(b, r, 'X')
                    val a = TicTacToeTable.answer(i, r)
                    if (TicTacToeGenerator.won(after, 'X') || ' ' !in after) { assertEquals(TicTacToeTable.NONE, a, "'$b' reply $r ends the game"); continue }
                    assertTrue(a != TicTacToeTable.NONE && a in bestPlayer(after), "'$b' reply $r: answer $a, best ${bestPlayer(after)}")
                }
            }
        }
    }

    // follow exactly what the runtime would highlight, against every line a perfect room can choose: never a loss
    @Test
    fun followingTheTableNeverLosesAgainstAPerfectRoom() {
        fun play(b: String, plannedFrom: String?): Int {
            if (TicTacToeGenerator.won(b, 'X')) return 1
            if (TicTacToeGenerator.won(b, 'O') || ' ' !in b) return 0
            if (xs(b) == os(b)) return bestRoom(b).maxOf { play(TicTacToeGenerator.put(b, it, 'X'), b) }
            val from = plannedFrom?.let { TicTacToeTable.index(it.toCharArray()) }
            val reply = plannedFrom?.let { p -> (0 until 9).single { b[it] != p[it] } }
            val planned = if (from != null && reply != null) TicTacToeTable.answer(from, reply) else TicTacToeTable.NONE
            val pick = if (planned != TicTacToeTable.NONE) planned else (0 until 9).first { TicTacToeTable.moves(TicTacToeTable.index(b.toCharArray())) and (1 shl it) != 0 }
            return play(TicTacToeGenerator.put(b, pick, 'O'), null)
        }
        assertEquals(0, play("         ", null), "a perfect room beat the table")
        assertEquals(setOf(4), (0 until 9).filter { TicTacToeTable.moves(TicTacToeTable.index("X        ".toCharArray())) and (1 shl it) != 0 }.toSet(), "corner opening: centre only")
    }

    @Test
    fun theRuntimeNoLongerSearches() {
        val src = Files.readString(Path.of("src/dungeon/TicTacToeSolver.kt"))
        for (gone in listOf("getOrPut", "replaceRange", "HashMap<String")) assertTrue(gone !in src, gone)
    }
}
