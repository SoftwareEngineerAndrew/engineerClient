package com.engineerclient.dungeon

import com.engineerclient.party.PartyChat
import com.engineerclient.EngineerClient
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.BlockInteractEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.utils.Color
import com.adm.utils.FormatCache
import com.adm.utils.ServerUtils
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.render.drawText
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.item.MapItem
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

object TicTacToeSolver {
    enum class Target(private val label: String) {
        PARTY("Party"), SELF("Self");
        override fun toString() = label
    }

    private val dropdown = DropdownSetting("Tic Tac Toe", desc = "Shows settings for the Tic Tac Toe puzzle solver.")
    private val solver = BooleanSetting("Tic Tac Toe Solver", true, desc = "Highlights the best button to press.").withDependency { dropdown.value }
    private val bestColorSetting = ColorSetting("Tic Tac Toe Best Color", Color(0, 255, 0, 0.6f), true, desc = "The move to make.").withDependency { dropdown.value && solver.value }
    private val showNextSetting = BooleanSetting("Tic Tac Toe Show Next", true, desc = "Shows your next move while the room thinks.").withDependency { dropdown.value && solver.value }
    private val nextColorSetting = ColorSetting("Tic Tac Toe Next Color", Color(255, 255, 0, 0.6f), true, desc = "Used when your next move depends on the room's.").withDependency { dropdown.value && solver.value && showNextSetting.value }
    private val countdownSetting = BooleanSetting("Tic Tac Toe Countdown", false, desc = "Shows the time until the room answers.").withDependency { dropdown.value && solver.value }
    private val sendMessageSetting = BooleanSetting("Tic Tac Toe Send Message", false, desc = "Says \"Tic Tac Toe done\" once the game can't be lost.").withDependency { dropdown.value && solver.value }
    private val blockWrongSetting = BooleanSetting("Tic Tac Toe Block Wrong Clicks", true, desc = "Blocks clicks that would lose the game.").withDependency { dropdown.value }
    private val messageToSetting = SelectorSetting("Tic Tac Toe Message To", Target.PARTY, desc = "Party chat or only you.").withDependency { dropdown.value && solver.value && sendMessageSetting.value }

    private val bestColor get() = bestColorSetting.value
    private val showNext get() = showNextSetting.value
    private val nextColor get() = nextColorSetting.value
    private val countdown get() = countdownSetting.value
    private val sendMessage get() = sendMessageSetting.value
    private val messageTo get() = messageToSetting.value

    private val mc: Minecraft get() = Minecraft.getInstance()

    private const val ROOM = "Tic Tac Toe"
    private const val EMPTY = ' '
    // measured, not guessed: O button press -> X appears, 433 room replies in 2,537 lossless runs (1210): median 60, p25 59,
    // p75 60. A click that reaches the server before the reply is refused ("It isn't your turn!"), so only clicks landing after it count.
    private const val REPLY_TICKS = 60
    // tie counts as solved this long after the last press (measured)
    private const val TIE_SOLVE_TICKS = 60
    private var pressedAt = 0L
    private val LINES = arrayOf(
        intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
        intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
        intArrayOf(0, 4, 8), intArrayOf(2, 4, 6),
    )

    private var best: List<BlockPos> = emptyList()
    private var next: List<BlockPos> = emptyList()
    // the room-to-move board the answers were planned for (TicTacToeTable index), -1 none
    private var plannedFrom = -1
    private var plannedBoard = CharArray(9)
    private var cells: Map<BlockPos, Int> = emptyMap()
    private var above: Vec3? = null
    private var lastBoard = -1
    private var sent = false
    private val serverTicks get() = ServerUtils.serverTicks.toLong()
    private var replyAt = 0L
    private val countdownText = FormatCache(1) { "%.1f".format(it / 20.0) }
    // world switched off in; world load missed since -> start over
    private var offIn = java.lang.ref.WeakReference<Any?>(null)

    fun install() {
        for (s in listOf(dropdown, solver, bestColorSetting, showNextSetting, nextColorSetting, countdownSetting, sendMessageSetting, messageToSetting, blockWrongSetting))
            PuzzleSolvers.registerSetting(s)
        TicTacToeTable.preload()
        on<LevelEvent.Load> { reset(); sent = false; pressedAt = 0L }
        on<TickEvent.End> {
            if (!PuzzleSolvers.enabled || !solver.value || !DungeonUtils.inClear || DungeonUtils.currentRoomName != ROOM) { reset(); return@on }
            EngineerClient.safely("tic tac toe") { scan() }
        }
        on<BlockInteractEvent> {
            if (!PuzzleSolvers.enabled || !DungeonUtils.inClear || DungeonUtils.currentRoomName != ROOM) return@on
            val index = cells[pos] ?: return@on
            val blocked = blockWrongSetting.value && lastBoard >= 0 && TicTacToeTable.loses(lastBoard, index)
            log("[PUZZLE][TTT][CLICK] cell={} board={} think={} blocked={} shown={} serverTick={} sinceBoardTicks={} pingTicks={}", index, text(lastBoard),
                lastBoard >= 0 && pieces(lastBoard) % 2 == 0, blocked, shownCells(), serverTicks, serverTicks - boardAt, ServerUtils.pingTicks)
            if (blocked) { cancel(); PuzzleSolvers.blocked(); return@on }
            pressedAt = System.currentTimeMillis()
        }
        on<RenderExtractEvent> {
            if (!PuzzleSolvers.enabled || !solver.value) return@on
            layer.draw(this, movesKey()) { batch ->
                if (showNext) for (pos in next) buttonBox(pos)?.let { batch.filled(it, if (next.size == 1) bestColor else nextColor, depth = true) }
                for (pos in best) buttonBox(pos)?.let { batch.filled(it, bestColor, depth = true) }
            }
            // click lands 1 ping after made; room reply sent 1 ping before it shows
            val left = replyAt - serverTicks - ServerUtils.pingTicks
            if (countdown && left > 0) above?.let { drawText(countdownText(left.toDouble()), it, 1.5f, false) }
        }
        SubscribeWhile.add(this, { if (offIn.get() !== mc.level) sent = false }, { reset(); offIn = java.lang.ref.WeakReference(mc.level) }) {
            PuzzleSolvers.enabled && solver.value
        }
    }

    private val layer = OverlayLayer(OverlayOwner.TIC_TAC_TOE, "moves")

    private fun reset() { clear(); plannedFrom = -1; cells = emptyMap(); lastBoard = -1; boardAt = 0L }

    private fun clear() { best = emptyList(); next = emptyList(); above = null; replyAt = 0 }

    // the boxes' inputs: moves, colours, and each button's block state (its pressed shape)
    private fun movesKey(): Long {
        val level = mc.level
        var k = OverlayKeys.versioned(OverlayKeys.L_TIC_TAC_TOE, OverlayKeys.pack(next.size, best.size),
            OverlayKeys.pack(bestColor.rgba, nextColor.rgba), OverlayKeys.bits(showNext, level != null))
        if (level == null) return k
        for (i in next.indices) { val pos = next[i]; k = BoxBatchKeys.mix(BoxBatchKeys.mix(k, pos.asLong()), Block.getId(level.getBlockState(pos))) }
        for (i in best.indices) { val pos = best[i]; k = BoxBatchKeys.mix(BoxBatchKeys.mix(k, pos.asLong()), Block.getId(level.getBlockState(pos))) }
        return k
    }

    private fun buttonBox(pos: BlockPos): AABB? {
        val level = mc.level ?: return null
        val state = level.getBlockState(pos)
        if (!state.`is`(Blocks.STONE_BUTTON)) return null
        val shape = state.getShape(level, pos)
        return if (shape.isEmpty) null else shape.bounds().move(pos).inflate(0.01)
    }

    private fun scan() {
        val level = mc.level ?: return
        val me = mc.player ?: return
        val cx = Math.floorDiv(me.blockX + 200, 32) * 32 - 185
        val cz = Math.floorDiv(me.blockZ + 200, 32) * 32 - 185
        val frames = level.getEntitiesOfClass(ItemFrame::class.java, AABB(cx - 9.0, 65.0, cz - 9.0, cx + 10.0, 74.0, cz + 10.0)) {
            it.item.item is MapItem && it.item.has(DataComponents.MAP_ID)
        }

        val board = CharArray(9) { EMPTY }
        var corner: BlockPos? = null
        var alongX = true
        var sign = 1
        for (frame in frames) {
            val data = level.getMapData(frame.item.get(DataComponents.MAP_ID) ?: continue) ?: continue
            sign = if (frame.direction == Direction.SOUTH || frame.direction == Direction.WEST) -1 else 1
            val at = frame.blockPosition()
            alongX = frame.x % 0.5 == 0.0
            var column = 0
            for (i in 2 downTo 0) {
                val pos = if (alongX) at.offset(i * sign, 0, 0) else at.offset(0, 0, i * sign)
                val state = level.getBlockState(pos)
                if (state.`is`(Blocks.STONE_BUTTON) || state.isAir) { corner = pos; column = i; break }
            }
            val row = (72 - frame.y.toInt()).takeIf { it in 0..2 } ?: continue
            when (data.colors[8256].toInt() and 0xFF) {
                114 -> board[row * 3 + column] = 'X'
                33 -> board[row * 3 + column] = 'O'
            }
        }

        if (board.count { it != EMPTY } != frames.size) return
        val now = TicTacToeTable.index(board)
        if (now == lastBoard) return
        log("[PUZZLE][TTT][BOARD] board={} was={} pieces={} serverTick={} sinceLastTicks={} pingTicks={}", text(now), text(lastBoard), frames.size, serverTicks,
            if (boardAt == 0L) -1 else serverTicks - boardAt, ServerUtils.pingTicks)
        lastBoard = now
        boardAt = serverTicks

        if (frames.size == 8 || won(board, 'X') || won(board, 'O')) {
            log("[PUZZLE][TTT][RESULT] board={} result={}", text(now), if (won(board, 'X')) "ROOM_WON" else if (won(board, 'O')) "PLAYER_WON" else if (frames.size == 8) "TIE" else "?")
        }
        if (frames.size == 8) {
            if (!won(board, 'X')) {
                done()
                PuzzleSolvers.onPuzzleComplete(ROOM, (pressedAt.takeIf { it > 0 } ?: System.currentTimeMillis()) + TIE_SOLVE_TICKS * 50L)
            }
            clear()
            return
        }
        if (won(board, 'O')) PuzzleSolvers.onPuzzleComplete("Tic Tac Toe")
        val origin = corner
        if (origin == null || frames.isEmpty() || won(board, 'X') || won(board, 'O')) { clear(); return }

        fun toPos(index: Int) = BlockPos(
            if (alongX) origin.x - sign * (index % 3) else origin.x,
            72 - index / 3,
            if (alongX) origin.z else origin.z - sign * (index % 3),
        )

        cells = (0..8).associateBy(::toPos)

        if (frames.size % 2 == 0) {
            plannedFrom = now
            board.copyInto(plannedBoard)
            best = emptyList()
            // answers in reply-cell order, each button once (the generator reuses a button across replies when it can)
            next = (0..8).map { TicTacToeTable.answer(now, it) }.filter { it != TicTacToeTable.NONE }.distinct().map(::toPos)
            above = toPos(1).let { Vec3(it.x + 0.5, it.y + 1.5, it.z + 0.5) }
            replyAt = serverTicks + REPLY_TICKS
            log("[PUZZLE][TTT][PLAN] board={} answers={} prefire={} replyAt={}", text(now),
                (0..8).filter { TicTacToeTable.answer(now, it) != TicTacToeTable.NONE }.joinToString(" ") { "$it->${TicTacToeTable.answer(now, it)}" },
                (0..8).map { TicTacToeTable.answer(now, it) }.filter { it != TicTacToeTable.NONE }.distinct().joinToString(","), replyAt)
            return
        }
        val answer = plannedAnswer(board)
        best = (if (answer != TicTacToeTable.NONE) listOf(answer) else bits(TicTacToeTable.moves(now))).map(::toPos)
        // a room reply the plan has no answer for: not one of its best moves (or a planned board that was missed)
        log("[PUZZLE][TTT][MOVE] board={} plannedFrom={} roomReply={} plannedAnswer={} best={} offPlan={}", text(now), text(plannedFrom), roomReply(board),
            if (answer == TicTacToeTable.NONE) "none" else answer, bits(TicTacToeTable.moves(now)).joinToString(","), plannedFrom >= 0 && answer == TicTacToeTable.NONE)
        next = emptyList()
        replyAt = 0
    }

    // the planned answer for this board: it is the planned board plus exactly one room (X) move
    private fun plannedAnswer(board: CharArray): Int {
        if (plannedFrom < 0) return TicTacToeTable.NONE
        var reply = -1
        for (c in 0 until 9) {
            if (board[c] == plannedBoard[c]) continue
            if (reply >= 0 || board[c] != 'X' || plannedBoard[c] != EMPTY) return TicTacToeTable.NONE
            reply = c
        }
        return if (reply < 0) TicTacToeTable.NONE else TicTacToeTable.answer(plannedFrom, reply)
    }

    private fun bits(mask: Int): List<Int> = (0 until 9).filter { mask and (1 shl it) != 0 }

    // ---- [PUZZLE][TTT] log helpers (only in the room, a few lines per game)
    private var boardAt = 0L

    private fun log(fmt: String, vararg args: Any?) = EngineerClient.logger.info(fmt, *args)

    private fun text(index: Int): String {
        if (index < 0) return "none"
        val c = CharArray(9); var v = index
        for (i in 0 until 9) { c[i] = when (v % 3) { 1 -> 'X'; 2 -> 'O'; else -> '.' }; v /= 3 }
        return String(c)
    }

    private fun pieces(index: Int): Int { var v = index; var n = 0; repeat(9) { if (v % 3 != 0) n++; v /= 3 }; return n }

    private fun roomReply(board: CharArray): Int {
        if (plannedFrom < 0) return -1
        var reply = -1
        for (c in 0 until 9) if (board[c] == 'X' && plannedBoard[c] == EMPTY) reply = if (reply < 0) c else -2
        return reply
    }

    private fun shownCells(): String {
        val ids = ArrayList<Int>(4)
        for (pos in next) cells[pos]?.let { ids += it }
        for (pos in best) cells[pos]?.let { ids += it }
        return if (ids.isEmpty()) "none" else ids.joinToString(",")
    }

    private fun done() {
        if (sent || !sendMessage) return
        sent = true
        if (messageTo == Target.PARTY) PartyChat.say("Tic Tac Toe done") else EngineerClient.chat("§aTic Tac Toe done")
    }

    private fun won(b: CharArray, p: Char) = LINES.any { (a, c, d) -> b[a] == p && b[c] == p && b[d] == p }
}
