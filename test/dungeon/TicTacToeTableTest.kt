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
            assertEquals(TicTacToeGenerator.moves(b).fold(0) { m, c -> m or (1 shl c) }, TicTacToeTable.moves(i), b)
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

    @Test
    fun theRuntimeNoLongerSearches() {
        val src = Files.readString(Path.of("src/dungeon/TicTacToeSolver.kt"))
        for (gone in listOf("getOrPut", "replaceRange", "HashMap<String")) assertTrue(gone !in src, gone)
    }
}
