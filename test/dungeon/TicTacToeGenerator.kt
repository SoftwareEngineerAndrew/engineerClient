package com.engineerclient.dungeon

// Offline solver for the Tic Tac Toe room: the algorithm the runtime used to run live (TicTacToeSolver before 1210, verbatim
// logic over String boards; X = room, O = player). It now only produces TicTacToeTable's resource; TicTacToeTableTest
// regenerates it and fails if the checked-in table drifts.
object TicTacToeGenerator {
    private const val EMPTY = ' '
    private val LINES = arrayOf(
        intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
        intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
        intArrayOf(0, 4, 8), intArrayOf(2, 4, 6),
    )
    private val values = HashMap<String, Int>()
    private val chances = HashMap<String, Double>()
    private val plans = HashMap<String, Pair<Double, Int>>()

    fun won(b: String, p: Char) = LINES.any { (a, c, d) -> b[a] == p && b[c] == p && b[d] == p }
    private fun free(b: String) = b.indices.filter { b[it] == EMPTY }
    fun put(b: String, i: Int, p: Char) = b.replaceRange(i, i + 1, p.toString())

    fun loses(b: String, index: Int): Boolean {
        if (b.length != 9 || b[index] != EMPTY || won(b, 'X') || won(b, 'O')) return false
        if (b.count { it != EMPTY } % 2 == 1) return value(put(b, index, 'O')) == 1
        return replies(b).any { reply ->
            val after = put(b, reply, 'X')
            reply != index && !won(after, 'X') && value(put(after, index, 'O')) == 1
        }
    }

    // 1 room wins, 0 tie, -1 player wins. The side to move comes from the board (X, the room, moves first: X to move while
    // xs <= os), so the board-keyed cache can never hold a value computed for the other side. Until 1210 it took `turn` as a
    // parameter and cached by board only; table() asking moves() about room-to-move boards then stored wrong-turn values for
    // real boards (cp41-45: the table lost ~86% of games against a perfect room).
    private fun value(b: String): Int = values.getOrPut(b) {
        when {
            won(b, 'X') -> 1
            won(b, 'O') -> -1
            else -> {
                val turn = if (b.count { it == 'X' } <= b.count { it == 'O' }) 'X' else 'O'
                val results = free(b).map { value(put(b, it, turn)) }
                if (results.isEmpty()) 0 else if (turn == 'X') results.max() else results.min()
            }
        }
    }

    fun replies(b: String): List<Int> {
        val scores = free(b).associateWith { value(put(b, it, 'X')) }
        val top = scores.values.maxOrNull() ?: return emptyList()
        return scores.filterValues { it == top }.keys.toList()
    }

    private fun holds(b: String): List<Int> {
        val scores = free(b).associateWith { value(put(b, it, 'O')) }
        val low = scores.values.minOrNull() ?: return emptyList()
        return scores.filterValues { it == low }.keys.toList()
    }

    fun moves(b: String): List<Int> {
        val scores = holds(b).associateWith { plan(put(b, it, 'O')).first }
        val top = scores.values.maxOrNull() ?: return emptyList()
        return scores.filterValues { it >= top - 1e-9 }.keys.toList()
    }

    fun answers(b: String): Map<String, Int> {
        val spam = plan(b).second
        val picked = LinkedHashMap<String, Int>()
        for (reply in replies(b)) {
            val after = put(b, reply, 'X')
            if (won(after, 'X')) continue
            val options = moves(after)
            picked[after] = when {
                spam != reply && spam in holds(after) -> spam
                else -> options.firstOrNull { it in picked.values } ?: options.firstOrNull() ?: continue
            }
        }
        return picked
    }

    private fun chance(b: String): Double = chances.getOrPut(b) {
        if (won(b, 'X') || won(b, 'O')) 0.0 else holds(b).maxOfOrNull { plan(put(b, it, 'O')).first } ?: 0.0
    }

    private fun plan(b: String): Pair<Double, Int> = plans.getOrPut(b) {
        val replies = replies(b)
        if (won(b, 'O') || free(b).size < 2) return@getOrPut 0.0 to -1
        var top = replies.sumOf { chance(put(b, it, 'X')) } / replies.size to -1
        for (cell in free(b)) {
            val safe = replies.all { reply -> reply == cell || put(b, reply, 'X').let { !won(it, 'X') && cell in holds(it) } }
            if (!safe) continue
            val score = replies.sumOf { reply ->
                val after = put(b, reply, 'X')
                if (reply == cell) chance(after) else 1 + plan(put(after, cell, 'O')).first
            } / replies.size
            if (score > top.first + 1e-9) top = score to cell
        }
        top
    }

    fun board(index: Int): String {
        val c = CharArray(9); var v = index
        for (i in 0 until 9) { c[i] = when (v % 3) { 1 -> 'X'; 2 -> 'O'; else -> EMPTY }; v /= 3 }
        return String(c)
    }

    /** One long per base-3 board (TicTacToeTable's layout). Boards the room can't show: no moves, no losing clicks, every answer NONE. */
    fun table(): LongArray {
        var none = 0L
        for (r in 0 until 9) none = none or (TicTacToeTable.NONE.toLong() shl (TicTacToeTable.ANSWER_SHIFT + 4 * r))
        val out = LongArray(TicTacToeTable.BOARDS) { none }
        for (i in 0 until TicTacToeTable.BOARDS) {
            val b = board(i)
            val xs = b.count { it == 'X' }; val os = b.count { it == 'O' }
            // the room (X) moves first: legal boards have xs == os or xs == os + 1
            if (xs != os && xs != os + 1) continue
            var e = 0L
            // best moves only where the player is to move (the runtime reads them only there)
            if (xs == os + 1) for (m in moves(b)) e = e or (1L shl m)
            for (k in 0 until 9) if (loses(b, k)) e = e or (1L shl (9 + k))
            var ans = (0 until 9).associateWith { TicTacToeTable.NONE }.toMutableMap()
            if (!won(b, 'X') && !won(b, 'O') && b.count { it != EMPTY } % 2 == 0) {
                for ((after, move) in answers(b)) ans[(0 until 9).single { after[it] != b[it] }] = move
            }
            for (r in 0 until 9) e = e or (ans[r]!!.toLong() shl (TicTacToeTable.ANSWER_SHIFT + 4 * r))
            out[i] = e
        }
        return out
    }
}
