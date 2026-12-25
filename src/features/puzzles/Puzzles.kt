package adm.features.puzzles

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.WorldRender
import adm.line.ChatMsg
import adm.line.ChatPlain
import adm.line.Core
import adm.line.Encoder
import adm.line.Login
import adm.line.RoomPlaced
import adm.line.Run
import adm.line.TextPlain
import adm.line.World
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.decoration.ArmorStand

object Puzzles : Feature("puzzles") {
    val blaze by toggle("Blaze (Higher or Lower)", true)
    val quiz by toggle("Quiz", true)
    val threeWeirdos by toggle("Three Weirdos", true)
    val ticTacToe by toggle("Tic Tac Toe", true)
    val puzzleHud by toggle("Puzzle HUD", true, moveable = true)
    val creeperBeamsDing by toggle("Creeper Beams Ding", true)
    val creeperHitSound by choice("Beams Hit Sound", CreeperBeams.SOUND_NAMES, "iron_xylophone")
    val creeperLastSound by choice("Beams Last Sound", CreeperBeams.SOUND_NAMES, "level_up")
    val creeperMuteHurt by toggle("Mute Creeper Hurt", false)
    val creeperMuteExplosion by toggle("Mute Creeper Explosion", false)
    val creeperHitPitch = numVal("creeperHitPitch", "Beams Hit Pitch", 1.0, 0.5, 2.0, 0.05)
    val creeperHitVolume = numVal("creeperHitVolume", "Beams Hit Volume", 1.0, 0.1, 1.0, 0.05)
    val creeperLastPitch = numVal("creeperLastPitch", "Beams Last Pitch", 1.0, 0.5, 2.0, 0.05)
    val creeperLastVolume = numVal("creeperLastVolume", "Beams Last Volume", 1.0, 0.1, 1.0, 0.05)

    private val BLAZE_HP_RE = Regex("""Blaze\s+([\d,]+(?:\.\d+)?)([kKmM]?)\s*/""", RegexOption.IGNORE_CASE)

    private val QUIZ_ANSWERS: List<Pair<String, String>> = listOf(
        "What SkyBlock year is it?" to "Year",
        "Who is the Admin" to "",
        "Which NPC sells" to "",
        "What is the name of the Dungeon" to "The Catacombs",
        "Which floor" to "",
        "How many total Fairy Souls" to "247",
        "Which boss" to "",
        "What is the name of the Mayor" to "",
        "In what year" to "",
        "Which dragon is the strongest" to "Superior Dragon",
        "Which creature drops the Phoenix Pet" to "Any Mob",
        "How many heads does Cerberus" to "3",
        "What is the most common" to "",
        "What is the name of the blacksmith" to "Malik",
        "What color is the" to "",
        "Who is the founder of" to "",
    )

    private val WEIRDOS_TRUTH = listOf(
        "The reward is not in my chest!",
        "At least one of them is lying, and the reward is not in",
        "My chest doesn't have the reward we are all looking for",
        "My chest has the reward and I'm telling the truth!",
        "The reward isn't in any of our chests",
        "Both of them are telling the truth",
    )

    private val WIN_LINES = arrayOf(
        intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
        intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
        intArrayOf(0, 4, 8), intArrayOf(2, 4, 6),
    )

    var statusText = ""; private set
    private var version = 0
    private var lastServer = ""

    fun reset() {
        statusText = ""
        version++
        CreeperBeams.reset()
    }

    fun parseBlazeHp(raw: String): Long? {
        val clean = TextPlain.strip(raw)
        val m = BLAZE_HP_RE.find(clean) ?: return null
        val n = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].lowercase()) {
            "k" -> 1_000.0
            "m" -> 1_000_000.0
            else -> 1.0
        }
        return (n * mult).toLong()
    }

    fun solveQuiz(question: String, choices: List<String>): String? {
        val q = TextPlain.strip(question).trim()
        for ((key, ans) in QUIZ_ANSWERS) {
            if (ans.isNotEmpty() && q.contains(key, ignoreCase = true)) {
                return choices.firstOrNull { it.contains(ans, ignoreCase = true) } ?: ans
            }
        }
        return null
    }

    fun solveWeirdos(speaker: String, message: String): Boolean {
        val m = TextPlain.strip(message).trim()
        return WEIRDOS_TRUTH.any { m.contains(it, ignoreCase = true) }
    }

    fun solveTicTacToe(board: CharArray, me: Char = 'X'): Int {
        require(board.size == 9) { "board must have 9 cells" }
        val opp = if (me == 'X') 'O' else 'X'
        var bestScore = Int.MIN_VALUE
        var bestMove = -1
        for (i in 0..8) {
            if (board[i] != ' ' && board[i] != '.') continue
            val saved = board[i]
            board[i] = me
            val score = minimax(board, false, me, opp)
            board[i] = saved
            if (score > bestScore) {
                bestScore = score
                bestMove = i
            }
        }
        return bestMove
    }

    private fun winner(b: CharArray): Char? {
        for (line in WIN_LINES) {
            val c = b[line[0]]
            if ((c == 'X' || c == 'O') && b[line[1]] == c && b[line[2]] == c) return c
        }
        return null
    }

    private fun minimax(b: CharArray, maxTurn: Boolean, me: Char, opp: Char): Int {
        when (winner(b)) {
            me -> return 10
            opp -> return -10
        }
        if (b.none { it == ' ' || it == '.' }) return 0
        var best = if (maxTurn) Int.MIN_VALUE else Int.MAX_VALUE
        for (i in 0..8) {
            if (b[i] != ' ' && b[i] != '.') continue
            val saved = b[i]
            b[i] = if (maxTurn) me else opp
            val s = minimax(b, !maxTurn, me, opp)
            b[i] = saved
            best = if (maxTurn) maxOf(best, s) else minOf(best, s)
        }
        return best
    }

    init {
        on<Login> { reset() }
        on<World> { reset() }
        Run.onChange {
            if (Run.server != lastServer) {
                lastServer = Run.server
                reset()
            }
        }
        on<ChatPlain> { e -> handleChat(e.text ?: "") }
        on<ChatMsg> { e -> if (e.overlay == 0) handleChat(TextPlain.blob(e.data)) }
        on<RoomPlaced> { CreeperBeams.syncRoom() }
        tick { CreeperBeams.onTick() }

        hudElement(
            id = "puzzles",
            label = "Puzzles",
            phase = HudPhase.CLEAR,
            x = 240,
            y = 300,
            enabledWhen = { puzzleHud },
            stateHash = {
                if (!Core.inDungeon || statusText.isEmpty()) 0L
                else HudEngine.mix(0x9988776655443322UL.toLong(), version)
            },
        ) { c, example ->
            val txt = if (example) "Weirdos: Correct NPC" else statusText
            c.text(txt, 0, 0, 0xFF55FF55.toInt(), shadow = true)
            c.width(txt) to c.line
        }

        WorldRender.register(this) { ctx ->
            if (!blaze || !Encoder.live || !Core.inDungeon || ecOn("puzzle solvers")) return@register
            val level = Minecraft.getInstance().level ?: return@register
            var lowest: Pair<Long, ArmorStand>? = null
            var highest: Pair<Long, ArmorStand>? = null
            for (e in level.entitiesForRendering()) {
                if (e !is ArmorStand) continue
                val hp = parseBlazeHp(e.customName?.string ?: continue) ?: continue
                if (lowest == null || hp < lowest.first) lowest = hp to e
                if (highest == null || hp > highest.first) highest = hp to e
            }
            lowest?.second?.let {
                ctx.outlineBox(it.x - 0.5, it.y - 2.0, it.z - 0.5, it.x + 0.5, it.y, it.z + 0.5, 0xFF55FF55.toInt(), 3f)
            }
            highest?.second?.let {
                ctx.outlineBox(it.x - 0.5, it.y - 2.0, it.z - 0.5, it.x + 0.5, it.y, it.z + 0.5, 0xFFFF5555.toInt(), 3f)
            }
        }
    }

    private fun handleChat(raw: String) {
        if (!Core.inDungeon || ecOn("puzzle solvers")) return
        val clean = TextPlain.strip(raw).trim()
        if (threeWeirdos && clean.startsWith("[NPC]")) {
            val speaker = clean.substringAfter("[NPC] ").substringBefore(":").trim()
            val msg = clean.substringAfter(":").trim()
            if (solveWeirdos(speaker, msg)) {
                statusText = "Weirdos: $speaker"
                version++
                Alert.chat("Three Weirdos → §a$speaker")
            }
        }
        if (quiz && clean.contains("?")) {
            solveQuiz(clean, emptyList())?.let { ans ->
                statusText = "Quiz: $ans"
                version++
                Alert.chat("Quiz answer → §a$ans")
            }
        }
    }
}
