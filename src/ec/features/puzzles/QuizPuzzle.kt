package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.PersonalBest
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import adm.line.TextPlain
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

/**
 * Clean-room Quiz (Trivia) solver backed by `/assets/engineerclient/puzzles/quiz-answers.json`.
 * Tracks the active question and options `ⓐ`/`ⓑ`/`ⓒ` from chat, highlights the matching
 * answer block in rotated room space, blocks wrong clicks, and tracks per-question splits.
 */
object QuizPuzzle {
    private const val ROOM_NAME = "Quiz"

    private val OPTION_RE = Regex("""^\s*([ⓐⓑⓒ]|[abc]\)|\[[abc]])\s*(.+)$""", RegexOption.IGNORE_CASE)

    // Canonical block positions for answers A, B, C pedestals inside the Quiz room (facing south).
    // Verified against Hypixel Quiz room geometry: A=(20,69,6), B=(15,69,9), C=(10,69,6).
    internal val ANSWER_SLOTS = mapOf(
        0 to GridPoint(20, 69, 6),
        1 to GridPoint(15, 69, 9),
        2 to GridPoint(10, 69, 6),
    )

    private var activeQuestion: String? = null
    private var correctSlot: Int = -1
    private var correctAnswerText: String? = null
    private var questionStartMs: Long = 0L
    private var completed = false
    private val splitPb = PersonalBest(this, "Quiz Splits")

    fun reset() {
        activeQuestion = null
        correctSlot = -1
        correctAnswerText = null
        questionStartMs = 0L
        completed = false
    }

    fun markCompleted() {
        completed = true
    }

    fun isInRoom(): Boolean = RoomFrame.currentRoom()?.kind?.name.equals(ROOM_NAME, ignoreCase = true)

    fun matchAnswers(question: String): List<String>? {
        val cleanQ = TextPlain.strip(question).trim()
        val dict = PuzzleAssets.quizAnswers
        dict[cleanQ]?.let { return it }
        for ((key, answers) in dict) {
            if (cleanQ.contains(key, ignoreCase = true) || key.contains(cleanQ, ignoreCase = true)) {
                return answers
            }
        }
        return null
    }

    fun onChat(rawMessage: String, reportSplits: Boolean) {
        if (completed) return
        val clean = TextPlain.strip(rawMessage).trim()
        if (clean.isEmpty()) return

        if (clean.contains("answered correctly", ignoreCase = true) || clean.contains("Congratulations!", ignoreCase = true)) {
            if (reportSplits && questionStartMs > 0L) {
                val elapsed = (System.currentTimeMillis() - questionStartMs) / 1000.0
                splitPb.time(activeQuestion ?: "question", elapsed, message = "§dQuiz split:")
            }
            activeQuestion = null
            correctSlot = -1
            correctAnswerText = null
            questionStartMs = 0L
            return
        }

        val optionMatch = OPTION_RE.matchEntire(clean)
        val question = activeQuestion
        if (optionMatch != null && question != null) {
            val marker = optionMatch.groupValues[1]
            val choiceText = optionMatch.groupValues[2].trim()
            val slot = when {
                marker.contains('ⓐ') || marker.startsWith('a', ignoreCase = true) || marker.startsWith("[a", ignoreCase = true) -> 0
                marker.contains('ⓑ') || marker.startsWith('b', ignoreCase = true) || marker.startsWith("[b", ignoreCase = true) -> 1
                marker.contains('ⓒ') || marker.startsWith('c', ignoreCase = true) || marker.startsWith("[c", ignoreCase = true) -> 2
                else -> -1
            }
            val expected = matchAnswers(question)
            if (slot >= 0 && expected != null && expected.any { choiceText.equals(it, ignoreCase = true) || choiceText.contains(it, ignoreCase = true) }) {
                correctSlot = slot
                correctAnswerText = choiceText
            }
            return
        }

        val strippedQ = clean.replace(Regex("""^\[STATUE]\s*Oruo the Omniscient:\s*""", RegexOption.IGNORE_CASE), "").trim()
        if (strippedQ.isNotEmpty() && matchAnswers(strippedQ) != null) {
            activeQuestion = strippedQ
            correctSlot = -1
            correctAnswerText = null
            questionStartMs = System.currentTimeMillis()
        }
    }

    fun correctBlockPos(): BlockPos? {
        if (correctSlot !in ANSWER_SLOTS) return null
        val frame = RoomFrame.findRoom(ROOM_NAME)?.second ?: return null
        return frame.toWorld(ANSWER_SLOTS.getValue(correctSlot))
    }

    fun blocksWrongClick(pos: BlockPos): Boolean {
        if (completed || !isInRoom() || correctSlot !in ANSWER_SLOTS) return false
        val frame = RoomFrame.findRoom(ROOM_NAME)?.second ?: return false
        for ((slot, pt) in ANSWER_SLOTS) {
            if (slot == correctSlot) continue
            val block = frame.toWorld(pt)
            if (block.x == pos.x && block.z == pos.z && kotlin.math.abs(block.y - pos.y) <= 2) {
                return true
            }
        }
        return false
    }

    fun render(
        ctx: WorldRender.Context,
        color: Color,
        depth: Boolean,
        showTracer: Boolean,
        tracerColor: Color,
    ) {
        if (completed || !isInRoom() || correctSlot !in ANSWER_SLOTS) return
        val pos = correctBlockPos() ?: return
        PuzzleDraw.block(ctx, pos, color, BoxStyle.FILLED_OUTLINE, depth = depth, lineWidth = 2.5f)
        if (showTracer) {
            PuzzleDraw.tracer(ctx, Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5), tracerColor, 2f)
        }
        correctAnswerText?.let { ctx.label(pos.x + 0.5, pos.y + 2.2, pos.z + 0.5, "§a$it") }
    }
}
