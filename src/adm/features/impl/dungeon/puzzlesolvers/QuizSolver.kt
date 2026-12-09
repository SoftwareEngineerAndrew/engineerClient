package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod
import com.adm.events.RenderExtractEvent
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.Color
import com.adm.utils.JsonResourceLoader
import com.adm.utils.render.drawBeaconBeam
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.toFixed
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.AABB
import com.google.gson.reflect.TypeToken
import java.io.File

object QuizSolver {
    private const val START_TICKS = 220
    private const val QUESTION_TICKS = 100
    private const val ORUO = "[STATUE] Oruo the Omniscient: "

    private val answers: MutableMap<String, List<String>> =
        (JsonResourceLoader.loadJson<MutableMap<String, List<String>>>(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/quiz-answers.json")) ?: mutableMapOf())
            .also { it.putAll(extraAnswers()) }

    // config/adm/quiz-answers.json (bundled-file shape) adds/replaces questions w/o update.
    private fun extraAnswers(): Map<String, List<String>> = try {
        val file = File(AdmMod.configFile, "quiz-answers.json")
        if (!file.exists()) emptyMap()
        else JsonResourceLoader.defaultGson.fromJson<Map<String, List<String>>>(file.readText(), object : TypeToken<Map<String, List<String>>>() {}.type) ?: emptyMap()
    } catch (e: Exception) {
        e.printStackTrace()
        emptyMap()
    }
    private val shortest = answers.keys.minOfOrNull { it.length } ?: 0
    private var triviaAnswers: List<String>? = null

    private val triviaOptions = arrayOfNulls<BlockPos>(3)
    private val below = arrayOfNulls<BlockPos>(3)
    private val belowBox = arrayOfNulls<AABB>(3)
    private val correct = BooleanArray(3)

    // [t left, stage start t, stage 1..3]
    private val timer = IntArray(3)

    // per question: question line -> answer (own correct click if any, else the answer line)
    private val splits = FloatArray(3) { -1f }
    private var asked = 0
    private var askedAt = 0L
    private var inputAt = 0L

    private var shownKey = -1L
    private var shownText = ""
    private val exampleText by lazy { format(START_TICKS, START_TICKS, 1) }

    private fun startTimer(ticks: Int, stage: Int) {
        timer[0] = ticks; timer[1] = ticks; timer[2] = stage
    }

    fun onServerTick() {
        if (timer[0] > 0) timer[0]--
    }

    fun timerText(example: Boolean): String? {
        if (example) return exampleText
        val tick = timer[0]
        if (tick <= 0 || !DungeonUtils.inClear) return null
        val key = (tick.toLong() shl 32) or (timer[1].toLong() shl 2) or timer[2].toLong()
        if (key != shownKey) { shownKey = key; shownText = format(tick, timer[1], timer[2]) }
        return shownText
    }

    private fun format(tick: Int, length: Int, stage: Int): String {
        val color = if (tick.toFloat() >= length * 0.66) "§a" else if (tick.toFloat() >= length * 0.33) "§6" else "§c"
        return "§5Quiz §8(§f$stage§8/§f3§8): $color${(tick / 20f).toFixed()}s"
    }

    fun onMessage(msg: String) {
        if (msg.startsWith(ORUO)) {
            when (msg) {
                "${ORUO}I am Oruo the Omniscient. I have lived many lives. I have learned all there is to know." -> { startTimer(START_TICKS, 1); clearSplits() }
                "${ORUO}2 questions left... Then you will have proven your worth to me!" -> if (timer[2] != 2) startTimer(QUESTION_TICKS, 2)
                "${ORUO}One more question!" -> if (timer[2] != 3) startTimer(QUESTION_TICKS, 3)
            }
            if (msg.endsWith("correctly!")) {
                if ("answered the final question" in msg) {
                    val at = inputAt.takeIf { it > 0 } ?: System.currentTimeMillis()
                    answered(2)
                    PuzzleSolvers.onPuzzleComplete("Quiz", at)
                    reset()
                    return
                }
                if ("answered Question #" in msg) {
                    answered(if ("Question #1 " in msg) 0 else 1)
                    correct.fill(false)
                    // Oruo remark = right answer +40t (39t before "One more question!") -> timer starts here.
                    if ("Question #1 " in msg) startTimer(QUESTION_TICKS + 40, 2) else startTimer(QUESTION_TICKS + 39, 3)
                }
            }
        }
        // Not gated on room: Hypixel sends questions to players rooms away, and chat can beat the room switch.
        if (!DungeonUtils.inClear) return
        placeIfNeeded()

        val line = msg.trim()
        val slot = slotOf(line)
        if (slot >= 0 && isRight(msg)) correct[slot] = true

        if (line == "What SkyBlock year is it?") {
            asked(listOf("Year ${(((System.currentTimeMillis() / 1000) - 1560276000) / 446400).toInt() + 1}"))
            return
        }
        answers[line]?.let { asked(it); return }
        if (msg.length < shortest) return
        for ((question, right) in answers) if (question in msg) { asked(right); return }
    }

    private fun asked(right: List<String>) {
        triviaAnswers = right
        if (asked < 3) asked++
        askedAt = System.currentTimeMillis()
        inputAt = 0L
    }

    private fun answered(q: Int) {
        if (askedAt == 0L || q != asked - 1) return
        val t = ((inputAt.takeIf { it > 0 } ?: System.currentTimeMillis()) - askedAt) / 1000f
        askedAt = 0L
        splits[q] = t
        PuzzleSolvers.quizSplit(q + 1, t)
    }

    fun onInput(pos: BlockPos) {
        if (askedAt == 0L || inputAt != 0L) return
        for (i in 0 until 3) if (correct[i] && triviaOptions[i]?.let { it.distSqr(pos) <= 2.0 } == true) inputAt = System.currentTimeMillis()
    }

    fun counting() = askedAt != 0L && DungeonUtils.inClear

    fun splitsShown() = DungeonUtils.inClear && (askedAt != 0L || (splits[0] >= 0f && DungeonUtils.currentRoomName == "Quiz"))

    fun splitsHash(): Long {
        var h = asked.toLong()
        for (t in splits) h = EngineerHudCache.mix(h, java.lang.Float.floatToRawIntBits(t))
        return h
    }

    private val exampleSplits = floatArrayOf(4.85f, 3.2f, -1f)

    // live = running time of the question being asked
    fun splitLine(q: Int, example: Boolean): String? {
        val t = if (example) exampleSplits[q] else splits[q]
        if (t >= 0f) return "§5Q${q + 1}§8: §f${t.toFixed(2)}s"
        val live = if (example) q == 2 else askedAt != 0L && q == asked - 1
        if (!live) return null
        val running = if (example) 1.5f else (System.currentTimeMillis() - askedAt) / 1000f
        return "§5Q${q + 1}§8: §e${running.toFixed(2)}s"
    }

    private fun clearSplits() {
        splits.fill(-1f)
        asked = 0
        askedAt = 0L
        inputAt = 0L
    }

    private fun slotOf(line: String) = when (line.firstOrNull()) {
        'ⓐ' -> 0
        'ⓑ' -> 1
        'ⓒ' -> 2
        else -> -1
    }

    private fun isRight(msg: String) = triviaAnswers?.any { msg.endsWith(it) } == true

    fun recolor(msg: String): Component? {
        // Hypixel prints every option's text green -> wrong ones greyed, else right one barely stands out.
        if (slotOf(msg.trim()) < 0 || triviaAnswers == null) return null
        return Component.literal(if (isRight(msg)) "§a$msg" else "§8$msg")
    }

    private fun quizRoom(): DungeonRoom? = DungeonScan.rooms.firstOrNull { it.name == "Quiz" }

    private fun placeIfNeeded() {
        if (triviaOptions[0] != null) return
        val quiz = quizRoom() ?: return
        if (quiz.clayPos == null || quiz.rotation == null) return
        place(0, quiz.getRealCoords(BlockPos(20, 70, 6)))
        place(1, quiz.getRealCoords(BlockPos(15, 70, 9)))
        place(2, quiz.getRealCoords(BlockPos(10, 70, 6)))
    }

    private fun place(i: Int, pos: BlockPos) {
        val under = pos.below()
        triviaOptions[i] = pos; below[i] = under; belowBox[i] = AABB(under)
    }

    private val layer = OverlayLayer(OverlayOwner.PUZZLES, "quiz")
    private val tracerLayers = Array(3) { OverlayTracer(OverlayOwner.PUZZLES, "quizTracer$it") }

    fun onRenderWorld(event: RenderExtractEvent, quizColor: Color, quizDepth: Boolean) {
        if (triviaAnswers == null) return
        placeIfNeeded()
        var key = OverlayKeys.versioned(OverlayKeys.L_QUIZ, 0L, quizColor.rgba.toLong(), OverlayKeys.bits(quizDepth, correct[0], correct[1], correct[2]))
        for (i in 0 until 3) key = BoxBatchKeys.mix(key, System.identityHashCode(belowBox[i]).toLong())
        layer.draw(event, key) { batch ->
            for (i in 0 until 3) {
                if (!correct[i]) continue
                val box = belowBox[i] ?: continue
                batch.filled(box, quizColor, depth = quizDepth)
            }
        }
        // beams stay vanilla (animated beacon renderer)
        for (i in 0 until 3) {
            if (!correct[i] || belowBox[i] == null) continue
            event.drawBeaconBeam(below[i]!!, quizColor)
        }
    }

    fun tracer(event: RenderExtractEvent, color: Color) {
        if (triviaAnswers == null || DungeonUtils.currentRoomName != "Quiz") return
        for (i in 0 until 3) if (correct[i]) belowBox[i]?.let { tracerLayers[i].draw(event, it.center, color, false) }
    }

    fun isWrongClick(pos: BlockPos): Boolean {
        if (!correct[0] && !correct[1] && !correct[2]) return false
        if (DungeonUtils.currentRoomName != "Quiz" || AdmMod.mc.player?.isShiftKeyDown == true) return false
        for (i in 0 until 3) {
            val at = triviaOptions[i] ?: continue
            if (at.distSqr(pos) <= 2.0) return !correct[i]
        }
        return false
    }

    fun endClear() {
        if (timer[0] > 0 || triviaAnswers != null) reset()
    }

    fun reset() {
        correct.fill(false)
        triviaAnswers = null
        timer.fill(0)
    }

    fun unload() {
        reset()
        clearSplits()
        triviaOptions.fill(null); below.fill(null); belowBox.fill(null)
    }
}
