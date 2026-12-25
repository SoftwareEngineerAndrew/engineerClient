package com.engineerclient.dungeon

import java.io.DataInputStream

// The Tic Tac Toe room solved offline (test/dungeon/TicTacToeGenerator.kt; TicTacToeTableTest keeps the resource equal to it).
// One long per board, base-3 index (cell i: 0 empty, 1 X = room, 2 O = player, weight 3^i):
//   bits 0..8   moves: the player's best cells (player to move)
//   bits 9..17  loses: a click on cell i loses (when the room is thinking: against any of its best replies)
//   bits 18..53 answer per room reply cell r (4 bits each, NONE = no planned answer): the player's cell after that reply
// Loaded once off the render thread (preload at install); live play is lookups only.
object TicTacToeTable {
    const val BOARDS = 19683
    const val NONE = 15
    const val ANSWER_SHIFT = 18
    const val PATH = "/assets/engineerclient/tictactoe/table.bin"

    val table: LongArray by lazy {
        TicTacToeTable::class.java.getResourceAsStream(PATH)!!.use { s ->
            val d = DataInputStream(s.buffered())
            LongArray(BOARDS) { d.readLong() }
        }
    }

    fun preload() {
        Thread.ofVirtual().name("ec-tictactoe-table").start { table }
    }

    fun index(board: CharArray): Int {
        var v = 0
        for (i in 8 downTo 0) v = v * 3 + when (board[i]) { 'X' -> 1; 'O' -> 2; else -> 0 }
        return v
    }

    fun moves(board: Int): Int = (table[board] and 0x1FF).toInt()

    fun loses(board: Int, cell: Int): Boolean = table[board] and (1L shl (9 + cell)) != 0L

    fun answer(board: Int, reply: Int): Int = ((table[board] ushr (ANSWER_SHIFT + 4 * reply)) and 0xF).toInt()
}
