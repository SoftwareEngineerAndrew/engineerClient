package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.EventPriority
import com.adm.events.core.GateState
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.textDim
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Puzzle
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.TabPuzzles
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.Style
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.monster.Blaze
import net.minecraft.world.level.block.Blocks
import java.util.concurrent.ConcurrentHashMap

object PuzzleSolvers : Module(
    name = "Puzzles",
    description = "Puzzle solvers, the puzzle overlay and the Creeper Beams ding.",
    key = null
) {
    private val mazeDropDown by DropdownSetting("TP Maze", desc = "Shows settings for the TP maze puzzle solver.")
    private val tpMaze by BooleanSetting("TP Maze Solver", true, desc = "Shows you the solution for the TP maze puzzle.").withDependency { mazeDropDown }
    private val mazeColorOne by ColorSetting("Color for one", Colors.MINECRAFT_GREEN.withAlpha(.5f), true, desc = "Color for when there is a single solution.").withDependency { tpMaze && mazeDropDown }
    private val mazeColorMultiple by ColorSetting("Color for multiple", Colors.MINECRAFT_GOLD.withAlpha(.5f), true, desc = "Color for when there are multiple solutions.").withDependency { tpMaze && mazeDropDown }
    private val mazeColorVisited by ColorSetting("Color for visited", Colors.MINECRAFT_RED.withAlpha(.5f), true, desc = "Color for the already used TP pads.").withDependency { tpMaze && mazeDropDown }
    private val mazeShowTracer by BooleanSetting("Maze Tracer", true, desc = "Shows a tracer to the best next TP pad.").withDependency { tpMaze && mazeDropDown }
    private val mazeTracerColor by ColorSetting("Tracer Color", Colors.MINECRAFT_AQUA, true, desc = "Color for the TP maze tracer.").withDependency { mazeShowTracer && tpMaze && mazeDropDown }
    private val mazeReset by ActionSetting("Reset TP Maze", desc = "Resets the solver.") { TPMazeSolver.reset() }.withDependency { tpMaze && mazeDropDown }

    private val iceFillDropDown by DropdownSetting("Ice Fill", desc = "Shows settings for the ice fill puzzle solver.")
    private val iceFillSolver by BooleanSetting("Ice Fill Solver", true, desc = "Solver for the ice fill puzzle.").withDependency { iceFillDropDown }
    private val iceFillColor by ColorSetting("Ice Fill Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Color for the ice fill solver.").withDependency { iceFillSolver && iceFillDropDown }
    private val iceFillWarpRoutes by BooleanSetting("Etherwarp Routes", true, desc = "Routes start on a cell you can warp to from the entrance, with the fewest turns.").withDependency { iceFillSolver && iceFillDropDown }
    private val useOptimizedPatterns by BooleanSetting("Use Optimized Patterns", false, desc = "Use optimized patterns for the ice fill solver.").withDependency { iceFillSolver && iceFillDropDown && !iceFillWarpRoutes }
    private val iceFillFromEntrance by BooleanSetting("Line From Entrance", true, desc = "Starts each floor's line on its entrance block.").withDependency { iceFillSolver && iceFillDropDown }
    val iceFillBlockPacked by BooleanSetting("Block Etherwarp On Packed Ice", true, desc = "Blocks etherwarps and teleports onto packed ice while its floor isn't done.").withDependency { iceFillDropDown }
    val iceFillBlockBreak by BooleanSetting("Block Breaking Etherwarps", true, desc = "Blocks etherwarps and teleports that would drop the floor.").withDependency { iceFillDropDown }
    private val iceFillReset by ActionSetting("Reset Ice Fill", desc = "Resets the solver.") { IceFillSolver.reset() }.withDependency { iceFillSolver && iceFillDropDown }

    private val blazeDropDown by DropdownSetting("Blaze", desc = "Shows settings for the Blaze puzzle solver.")
    private val blazeSolver by BooleanSetting("Blaze Solver", true, desc = "Shows you the solution for the Blaze puzzle").withDependency { blazeDropDown }
    private val blazeLineNext by BooleanSetting("Blaze Solver Next Line", true, desc = "Shows the next line to click.").withDependency { blazeSolver && blazeDropDown }
    private val blazeLineAmount by NumberSetting("Blaze Solver Line", 2, 1..10, 1, desc = "Amount of lines to show.").withDependency { blazeSolver && blazeDropDown }
    private val blazeLineWidth by NumberSetting("Blaze Solver Lines Width", 2f, 0.5..5.0, 0.1, desc = "Width for blaze lines.").withDependency { blazeSolver && blazeDropDown }
    private val blazeStyle by SelectorSetting("Blaze Style", BoxStyle.FILLED_OUTLINE, desc = "Whether or not the box should be filled.").withDependency { blazeSolver && blazeDropDown }
    private val blazeFirstColor by ColorSetting("First Color", Colors.MINECRAFT_GREEN.withAlpha(.75f), true, desc = "Color for the first blaze.").withDependency { blazeSolver && blazeDropDown }
    private val blazeSecondColor by ColorSetting("Second Color", Colors.MINECRAFT_GOLD.withAlpha(.75f), true, desc = "Color for the second blaze.").withDependency { blazeSolver && blazeDropDown }
    private val blazeThirdColor by ColorSetting("Third Color", Colors.MINECRAFT_RED.withAlpha(.75f), true, desc = "Color for the third blaze.").withDependency { blazeSolver && blazeDropDown }
    private val blazeAllColor by ColorSetting("Other Color", Colors.WHITE.withAlpha(.3f), true, desc = "Color for the other blazes.").withDependency { blazeSolver && blazeDropDown }
    private val blazeSpot by BooleanSetting("Blaze Standing Spot", false, desc = "Marks the block to stand on, and in Higher Blaze to etherwarp to.").withDependency { blazeSolver && blazeDropDown }
    private val blazeSpotColor by ColorSetting("Standing Spot Color", Colors.MINECRAFT_AQUA.withAlpha(.5f), true, desc = "Color of the standing spot.").withDependency { blazeSolver && blazeDropDown && blazeSpot }
    private val blazeSendComplete by BooleanSetting("Send Complete", false, desc = "Send complete message.").withDependency { blazeSolver && blazeDropDown }
    private val hideBlazes by BooleanSetting("Hide Blazes", true, desc = "Hides the blazes while the solver is active.").withDependency { blazeSolver && blazeDropDown }
    private val blazeTracer by BooleanSetting("Blaze Tracer", false, desc = "Shows a tracer to the next blaze to shoot.").withDependency { blazeSolver && blazeDropDown }
    private val blazeTracerColor by ColorSetting("Blaze Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the blaze tracer.").withDependency { blazeTracer && blazeSolver && blazeDropDown }
    val blazeBlockWrong by BooleanSetting("Blaze Block Wrong Shots", true, desc = "Blocks bow shots that would hit a blaze out of order.").withDependency { blazeDropDown }
    private val blazeReset by ActionSetting("Reset Blaze", desc = "Resets the solver.") { BlazeSolver.reset() }.withDependency { blazeSolver && blazeDropDown }

    private val beamsDropDown by DropdownSetting("Creeper Beams", desc = "Shows settings for the Creeper Beams puzzle solver.")
    private val beamsSolver by BooleanSetting("Creeper Beams Solver", true, desc = "Shows you the solution for the Creeper Beams puzzle.").withDependency { beamsDropDown }
    private val beamStyle by SelectorSetting("Beams Style", BoxStyle.FILLED_OUTLINE, desc = "Whether or not the box should be filled.").withDependency { beamsSolver && beamsDropDown }
    private val beamsTracer by BooleanSetting("Beams Tracer", false, desc = "Draws a line between each lantern pair.").withDependency { beamsSolver && beamsDropDown }
    private val beamsAlpha by NumberSetting("Beams Color Alpha", .7f, 0.0..1.0, .05f, desc = "The alpha of the color.").withDependency { beamsSolver && beamsDropDown }
    private val beamsNextTracer by BooleanSetting("Next Lantern Tracer", false, desc = "Shows a tracer to the next lantern to hit.").withDependency { beamsSolver && beamsDropDown }
    private val beamsNextTracerColor by ColorSetting("Next Lantern Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the next lantern tracer.").withDependency { beamsNextTracer && beamsSolver && beamsDropDown }
    val beamsBlockWrong by BooleanSetting("Beams Block Wrong Hits", true, desc = "Blocks shots and punches that would select a lantern no beam can use, or link a pair that is not a solution. Never blocks re-hitting your selected lantern or hitting a partner of it.").withDependency { beamsDropDown }
    private val beamsDebugHud by HUD("Beams Debug Hud", "The Creeper Beams blocker: your selection as the server holds it, every block and let-through, the sounds it read and the tuning in use.") { example ->
        BeamsSolver.drawDebug(this, example)
    }.withStateHash { BeamsSolver.debugHash() }.withDependency { beamsDropDown }
    private val beamsTuningDropDown by DropdownSetting("Beams Tuning", desc = "The Creeper Beams blocker's guessed numbers (also on the Beams Debug Hud).").withDependency { beamsDropDown }
    val beamsSpread by NumberSetting("Beams Spread SDs", 3.0, 0.0..5.0, 0.25, desc = "A shot is blocked only when it would be wrong along every line this many spread deviations off your aim (Hypixel's arrow spread is 0.0075 per axis). Guessed.").withDependency { beamsTuningDropDown && beamsDropDown }
    val beamsSpreadLines by NumberSetting("Beams Spread Lines", 8, 4..16, 4, desc = "How many lines round your aim are checked at that spread. Guessed.").withDependency { beamsTuningDropDown && beamsDropDown }
    val beamsPunchSlack by NumberSetting("Beams Punch Slack", 2, 0..6, 1, desc = "Server ticks past your ping a punch's lantern sound may take and still count as yours. Guessed (1 tick was the most seen at 35 ms).").withDependency { beamsTuningDropDown && beamsDropDown }
    val beamsArrowTicks by NumberSetting("Beams Arrow Window", 3, 0..8, 1, desc = "Ticks before an arrow of yours reaches a lantern that its sound may still be matched to it. Guessed.").withDependency { beamsTuningDropDown && beamsDropDown }
    val beamsOthersReach by NumberSetting("Beams Teammate Reach", 32, 8..64, 4, desc = "A lantern sound with no arrow or punch seen is taken as possibly a teammate's when one stands this close to the lantern (blocks). Guessed: one room width.").withDependency { beamsTuningDropDown && beamsDropDown }
    val beamsMaxRisk by NumberSetting("Beams Max Pair Risk", 1.0, 0.0..10.0, 0.25, desc = "Draws a lantern pair only when the recorded runs leave at most this chance (percent) that it is not a solution. Among the most pairs that fit, the best-proven set is drawn. 1% is the bar the data list itself uses; raise it to also draw pairs seen staying only a few times.").withDependency { beamsTuningDropDown && beamsDropDown }
    private val beamsReset by ActionSetting("Reset Beams", desc = "Resets the solver.") { BeamsSolver.reset() }.withDependency { beamsSolver && beamsDropDown }

    private val icePathDropDown by DropdownSetting("Ice Path", desc = "Shows settings for the Ice Path puzzle.")
    val icePathBlockWrong by BooleanSetting("Ice Path Block Wrong Hits", true, desc = "Blocks hits and shots that push the silverfish off the shortest way out.").withDependency { icePathDropDown }
    private val icePathRoute by BooleanSetting("Ice Path Route", false, desc = "Draws the shortest way out from the silverfish.").withDependency { icePathDropDown }
    private val icePathColor by ColorSetting("Ice Path Route Color", Colors.WHITE.withAlpha(.6f), true, desc = "Color of the rest of the route.").withDependency { icePathRoute && icePathDropDown }
    private val icePathNextColor by ColorSetting("Ice Path Next Color", Colors.MINECRAFT_GREEN, true, desc = "Color of the next push.").withDependency { icePathRoute && icePathDropDown }

    private val weirdosDropDown by DropdownSetting("Three Weirdos", desc = "Shows settings for the Three Weirdos puzzle solver.")
    private val weirdosSolver by BooleanSetting("Weirdos Solver", true, desc = "Shows you the solution for the Weirdos puzzle.").withDependency { weirdosDropDown }
    private val weirdosColor by ColorSetting("Weirdos Correct Color", Colors.MINECRAFT_GREEN.withAlpha(0.7f), true, desc = "Color for the weirdos solver.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosWrongColor by ColorSetting("Weirdos Wrong Color", Colors.MINECRAFT_RED.withAlpha(.7f), true,  desc = "Color for the incorrect Weirdos.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosStyle by SelectorSetting("Weirdos Style", BoxStyle.FILLED_OUTLINE, desc = "Whether or not the box should be filled.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosTracer by BooleanSetting("Weirdos Tracer", false, desc = "Shows a tracer to the correct chest.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosTracerColor by ColorSetting("Weirdos Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the weirdos tracer.").withDependency { weirdosTracer && weirdosSolver && weirdosDropDown }
    private val weirdosBlockWrong by BooleanSetting("Weirdos Block Wrong Clicks", true, desc = "Blocks opening a chest that isn't the right one.").withDependency { weirdosDropDown }
    private val weirdosReset by ActionSetting("Reset Weirdos", desc = "Resets the solver.") { WeirdosSolver.reset() }.withDependency { weirdosSolver && weirdosDropDown }

    private val quizDropdown by DropdownSetting("Quiz", desc = "Shows settings for the trivia puzzle solver.")
    private val quizSolver by BooleanSetting("Quiz Solver", true, desc = "Solver for the trivia puzzle.").withDependency { quizDropdown }
    private val quizColor by ColorSetting("Quiz Color", Colors.MINECRAFT_GREEN.withAlpha(.75f), true, desc = "Color for the quiz solver.").withDependency { quizDropdown && quizSolver }
    private val quizDepth by BooleanSetting("Quiz Depth", false, desc = "Depth check for the trivia puzzle.").withDependency { quizDropdown && quizSolver }
    private val quizTimerHud by HUD("Quiz Timer Hud", "Displays a timer counting down until you must answer the quiz question.") { example ->
        val text = if (quizSolver) QuizSolver.timerText(example) else null
        if (text != null) textDim(text, 0, 0, Colors.WHITE) else 0 to 0
    }.withStateHash { EngineerHudCache.serverTickWhile(quizSolver && QuizSolver.timerText(false) != null) }.withDependency { quizDropdown && quizSolver }
    private val quizTracer by BooleanSetting("Quiz Tracer", false, desc = "Shows a tracer to the correct answer.").withDependency { quizDropdown && quizSolver }
    private val quizTracerColor by ColorSetting("Quiz Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the quiz tracer.").withDependency { quizDropdown && quizSolver && quizTracer }
    private val quizBlockWrong by BooleanSetting("Quiz Block Wrong Clicks", true, desc = "Blocks clicking an answer that isn't the right one.").withDependency { quizDropdown }
    private val quizSplits by BooleanSetting("Quiz Splits", true, desc = "Times each question from the question to its answer.").withDependency { quizDropdown }
    private val quizSplitsHud by HUD("Quiz Splits Hud", "Each quiz question's time, the current one counting.") { example ->
        if (!example && !QuizSolver.splitsShown()) return@HUD 0 to 0
        var w = 0
        var h = 0
        for (q in 0 until 3) {
            val line = QuizSolver.splitLine(q, example) ?: continue
            w = maxOf(w, textDim(line, 0, h, Colors.WHITE).first)
            h += mc.font.lineHeight + 1
        }
        w to h
    }.withStateHash {
        if (!quizSplits) 0L
        else EngineerHudCache.countWhile(QuizSolver.counting()) { if (QuizSolver.splitsShown()) QuizSolver.splitsHash() else 0L }
    }.withDependency { quizDropdown && quizSplits }
    private val quizReset by ActionSetting("Reset Quiz", desc = "Resets the solver.") { QuizSolver.reset() }.withDependency { quizDropdown && quizSolver }

    private val boulderDropDown by DropdownSetting("Boulder", desc = "Shows settings for the boulder puzzle solver.")
    private val boulderSolver by BooleanSetting("Boulder Solver", true, desc = "Solver for the boulder puzzle.").withDependency { boulderDropDown }
    private val showAllBoulderClicks by BooleanSetting("Show All Boulder Clicks", false, desc = "Shows all the clicks or only the first.").withDependency { boulderDropDown && boulderSolver }
    private val boulderStyle by SelectorSetting("Boulder Style", BoxStyle.OUTLINE, desc = "Whether or not the box should be filled.").withDependency { boulderDropDown && boulderSolver }
    private val boulderColor by ColorSetting("Boulder Color", Colors.MINECRAFT_GREEN, true, desc = "The color of the box.").withDependency { boulderDropDown && boulderSolver }

    private val puzzleTimers by BooleanSetting("Puzzle Timers", true, desc = "Shows the time it took to solve each puzzle.")
    private val draft by BooleanSetting("Draft", true, desc = "Architect's First Draft when a puzzle is failed.")
    private val draftMode by SelectorSetting("Draft Mode", DraftMode.PROMPT, desc = "Prompt: a chat line to click. Auto: fetched from your sacks at once.").withDependency { draft }

    private val blockedSound = createSoundSettings("Blocked Input Sound", "entity.villager.no") { true }

    fun blocked() = playSoundSettings(blockedSound())

    private enum class DraftMode(private val label: String) { PROMPT("Prompt"), AUTO("Auto"); override fun toString() = label }
    private val failRegex = Regex("^PUZZLE FAIL! (\\w{1,16}) .+$|^\\[STATUE] Oruo the Omniscient: (\\w{1,16}) chose the wrong answer! I shall never forget this moment of misrememberance\\.$")
    private val puzzleTimersMap = hashMapOf<String, PuzzleTimer>()
    private data class PuzzleTimer(val timeEntered: Long = System.currentTimeMillis(), var sentMessage: Boolean = false)
    private val tabDone: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val iceFillChests = HashSet<BlockPos>(2)
    private val weirdosRegex = Regex("\\[NPC] (.+): (.+).?")

    private const val DRAFT_COMMAND = "gfs architect's first draft 1"
    private const val BLAZE_TAB = "Higher Or Lower"
    private val ICE_FILL_CHESTS = arrayOf(BlockPos(14, 75, 29), BlockPos(16, 75, 29))
    private val BEAMS_CHEST = BlockPos(15, 69, 15)


    fun moveToEnd(names: List<String>) {
        val moved = names.mapNotNull { n -> settings.remove(n)?.let { n to it } }
        for ((n, s) in moved) settings[n] = s
    }

    fun insertSettings(after: String, add: () -> Unit) {
        val before = settings.keys.toSet()
        add()
        val added = settings.filterKeys { it !in before }
        val rebuilt = LinkedHashMap<String, com.adm.clickgui.settings.Setting<*>>()
        for ((k, v) in settings) {
            if (k in added) continue
            rebuilt[k] = v
            if (k == after) rebuilt.putAll(added)
        }
        if (after !in rebuilt) rebuilt.putAll(added)
        settings.clear(); settings.putAll(rebuilt)
    }

    private inline val isInPuzzle get() = DungeonUtils.currentRoom?.data?.type == RoomType.PUZZLE

    init {
        on<TickEvent.Server> {
            // boss (or out of dungeon) ends the quiz; returning without this froze its HUD timer mid-count
            if (!DungeonUtils.inClear) { QuizSolver.endClear(); return@on }
            QuizSolver.onServerTick()
        }

        on<LevelEvent.Load> {
            puzzleTimersMap.clear()
            tabDone.clear()
            iceFillChests.clear()
            IceFillSolver.reset()
            IcePathSolver.reset()
            WeirdosSolver.reset()
            BoulderSolver.reset()
            TPMazeSolver.reset()
            BlazeSolver.unload()
            BeamsSolver.reset()
            QuizSolver.unload()
        }

        on<RoomEnterEvent> {
            BoulderSolver.onRoomEnter(this)
            IceFillSolver.onRoomEnter(this, iceFillWarpRoutes, useOptimizedPatterns, iceFillFromEntrance)
            TPMazeSolver.onRoomEnter(this)
            BeamsSolver.onRoomEnter(this)
            BlazeSolver.onRoomEnter(this)
            val name = room?.data?.name ?: return@on
            // already ticked in tab = solved before you came in
            if (puzzleTimers && room.data?.type == RoomType.PUZZLE && name !in puzzleTimersMap && tabName(name) !in tabDone) puzzleTimersMap[name] = PuzzleTimer()
        }

        // gate CLEAR: BlazeSolver.consider returns unless inClear
        on<EntityEvent.SetData>(gate = GateState.CLEAR) {
            if (blazeSolver || puzzleTimers) BlazeSolver.onEntityData(this)
        }

        on<EntityEvent.Remove> {
            if (blazeSolver || puzzleTimers) BlazeSolver.onEntityRemove(this)
            BeamsSolver.onEntityRemove(entity)
        }

        // the Creeper Beams blocker tags Hypixel's ownerless side arrows to the volley they came from
        on<EntityEvent.Add>(gate = GateState.CLEAR) { BeamsSolver.onEntityAdd(entity) }

        on<TickEvent.ServerClient>(gate = GateState.CLEAR) { BeamsSolver.onServerTick(serverTick) }

        on<TickEvent.End>(gate = GateState.CLEAR) { if (iceFillBlockBreak) IceFillSolver.onTick() }
        onReceive<ClientboundPlayerPositionPacket>(gate = GateState.CLEAR) { IceFillSolver.onTeleport() }
        onReceive<ClientboundBlockUpdatePacket>(gate = GateState.CLEAR) { IceFillSolver.onBlockPacket(pos) }

        // a chunk of the Creeper Beams room came back after unloading: its lanterns changed unseen
        on<ChunkEvent.Load>(gate = GateState.CLEAR) { BeamsSolver.onChunkLoad(chunk) }

        // a dig start on a lantern is a hit the server counts: recorded only once it really goes out
        onSend<ServerboundPlayerActionPacket>(EventPriority.LOW, ignoreCancelled = true, gate = GateState.CLEAR) {
            if (action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) BeamsSolver.punched(pos)
        }

        on<EntityEvent.Event> {
            if (blazeSolver || puzzleTimers) BlazeSolver.onEntityDeath(this, blazeSolver && blazeSendComplete)
        }

        // gate CLEAR: handlers marked return at once unless inClear
        on<BlockUpdateEvent>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            // every lantern change, drawn or not: the selection the server holds for us depends on them, and switching the
            // solver or the blocker on mid-room must find the room as it is
            BeamsSolver.onBlockChange(this)
            IceFillSolver.onBlockChange(this)
            // chest appears 30 ticks after the fourth beam
            if (puzzleTimers && updated.block == Blocks.CHEST && old.isAir && DungeonUtils.currentRoomName == "Creeper Beams" &&
                pos == DungeonUtils.currentRoom?.getRealCoords(BEAMS_CHEST)) onPuzzleComplete("Creeper Beams")
        }

        // gate CLEAR: blaze rooms only exist in clear (inBlazeRoom implies it)
        on<ParticleEvent>(gate = GateState.CLEAR) {
            if (blazeSolver && hideBlazes && particle == ParticleTypes.LARGE_SMOKE && BlazeSolver.inBlazeRoom) cancel()
        }

        on<BlockInteractEvent>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            if ((weirdosBlockWrong && WeirdosSolver.isWrongClick(pos)) || (quizBlockWrong && QuizSolver.isWrongClick(pos))) { cancel(); blocked(); return@on }
            if (quizSolver || quizSplits || puzzleTimers) QuizSolver.onInput(pos)
            if (puzzleTimers && WeirdosSolver.isRight(pos)) onPuzzleComplete("Three Weirdos")
        }

        on<UseItemOnPostEvent>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear || hand == InteractionHand.OFF_HAND) return@on
            if (boulderSolver) BoulderSolver.playerInteract(this)
        }

        onReceive<ClientboundPlayerPositionPacket> {
            if (!isInPuzzle) return@onReceive
            if (tpMaze) TPMazeSolver.tpPacket(this)
        }

        on<MessageEvent.Chat>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            if (draft && isInPuzzle) failRegex.find(message)?.let {
                val failer = it.groupValues[1].ifEmpty { it.groupValues[2] }
                // only own fail pulls draft from sacks; teammate's fail still prompts
                if (draftMode == DraftMode.AUTO && failer == mc.player?.gameProfile?.name) sendCommand(DRAFT_COMMAND)
                else modMessage("§7Click §ehere §7to fetch architect's draft", chatStyle = Style.EMPTY
                    .withClickEvent(ClickEvent.RunCommand(DRAFT_COMMAND))
                    .withHoverEvent(HoverEvent.ShowText(Component.literal("Click to fetch the architect's draft"))))
            }
            if ((weirdosSolver || weirdosBlockWrong || puzzleTimers) && message.startsWith("[NPC] ") && DungeonUtils.currentRoomName == "Three Weirdos")
                weirdosRegex.find(message)?.destructured?.let { (npc, message) -> WeirdosSolver.onNPCMessage(npc, message, weirdosSolver) }
            if (quizSolver || quizSplits || puzzleTimers) QuizSolver.onMessage(message)
        }

        on<MessageEvent.ModifyChat>(gate = GateState.CLEAR) {
            if (quizSolver && DungeonUtils.inClear) QuizSolver.recolor(message)?.let { component = it }
        }

        // chest opened (action 1, viewers > 0); netty thread -> stamped here, counted on the client thread
        onReceive<ClientboundBlockEventPacket>(gate = GateState.CLEAR) {
            if (!puzzleTimers || b0 != 1 || b1 <= 0 || block != Blocks.CHEST || !DungeonUtils.inClear) return@onReceive
            val at = System.currentTimeMillis()
            val chest = pos
            mc.execute {
                val room = DungeonUtils.currentRoom?.takeIf { it.data?.type == RoomType.PUZZLE } ?: return@execute
                val name = room.data?.name ?: return@execute
                val rel = room.getRelativeCoords(chest)
                val solved = when (name) {
                    "Ice Fill"      -> rel in ICE_FILL_CHESTS && iceFillChests.add(rel) && iceFillChests.size == 2
                    "Teleport Maze" -> rel == BlockPos(15, 70, 20)
                    "Water Board"   -> rel == BlockPos(15, 56, 22)
                    "Boulder"       -> rel == BlockPos(15, 66, 29)
                    "Ice Path"      -> rel == BlockPos(15, 67, 28)
                    else            -> false
                }
                if (solved) onPuzzleComplete(name, at)
            }
        }

        // fallback: the tab list's puzzle line turns ✔ a while after the solve
        onReceive<ClientboundPlayerInfoUpdatePacket>(gate = GateState.DUNGEON) {
            if (!puzzleTimers || !DungeonUtils.inDungeons) return@onReceive
            val actions = actions()
            if (!actions.contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME) && !actions.contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)) return@onReceive
            for (entry in entries()) {
                val text = entry.displayName?.string ?: continue
                if ('✔' !in text) continue
                val slot = TabPuzzles.slotOf(text) ?: continue
                val name = slot.name?.takeIf { slot.status == TabPuzzles.Status.COMPLETED } ?: continue
                if (!tabDone.add(name)) continue
                mc.execute {
                    if (name == BLAZE_TAB) { onPuzzleComplete("Higher Blaze"); onPuzzleComplete("Lower Blaze") } else onPuzzleComplete(name)
                }
            }
        }

        on<TickEvent.End>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            if (icePathRoute) IcePathSolver.onTick()
            BlazeSolver.onTick(blazeSolver || puzzleTimers)
        }

        on<RenderExtractEvent>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            if (iceFillSolver) IceFillSolver.onRenderWorld(this, iceFillColor)
            if (weirdosSolver) WeirdosSolver.onRenderWorld(this, weirdosColor, weirdosWrongColor, weirdosStyle)
            if (boulderSolver) BoulderSolver.onRenderWorld(this, showAllBoulderClicks, boulderStyle, boulderColor)
            if (blazeSolver)   BlazeSolver.onRenderWorld(this, blazeLineNext, blazeLineAmount, blazeStyle, blazeFirstColor, blazeSecondColor, blazeThirdColor, blazeAllColor, blazeLineWidth)
            if (blazeSolver && blazeSpot) BlazeSolver.renderSpot(this, blazeSpotColor)
            if (weirdosSolver && weirdosTracer) WeirdosSolver.tracer(this, weirdosTracerColor)
            if (blazeSolver && blazeTracer) BlazeSolver.tracer(this, blazeTracerColor)
            if (beamsSolver && beamsNextTracer) BeamsSolver.tracer(this, beamsNextTracerColor)
            if (quizSolver && quizTracer) QuizSolver.tracer(this, quizTracerColor)
            if (beamsSolver)   BeamsSolver.onRenderWorld(this, beamStyle, beamsTracer, beamsAlpha)
            if (quizSolver)    QuizSolver.onRenderWorld(this, quizColor, quizDepth)
            if (icePathRoute)  IcePathSolver.onRenderWorld(this, icePathColor, icePathNextColor)
            if (tpMaze)        TPMazeSolver.onRenderWorld(this, mazeColorOne, mazeColorMultiple, mazeColorVisited, mazeShowTracer, mazeTracerColor)
        }
    }

    private val puzzlePBs = PersonalBest(this, "PuzzlePBs")

    @JvmStatic fun shouldHideBlaze(entity: Entity) = enabled && blazeSolver && hideBlazes && DungeonUtils.inClear && (entity is Blaze || BlazeSolver.isBlazeTag(entity))

    private fun tabName(room: String) = if (room == "Higher Blaze" || room == "Lower Blaze") BLAZE_TAB else room

    fun quizSplit(question: Int, seconds: Float) {
        if (quizSplits) puzzlePBs.time("Quiz Q$question", seconds, "s§7!", "§aQuiz Q$question §7answered in §6")
    }

    // at = when it was solved (the input, or a measured delay past it), may be ahead of now
    fun onPuzzleComplete(puzzleName: String, at: Long = System.currentTimeMillis()) {
        puzzleTimersMap[puzzleName]?.let { puzzleTimer ->
            if (puzzleTimer.sentMessage) return

            val puzzleTime = (at - puzzleTimer.timeEntered) / 1000f
            if (puzzleTime < (Puzzle.entries.find { it.displayName == puzzleName }?.timeToBeat ?: 0)) return@onPuzzleComplete

            puzzlePBs.time(puzzleName, puzzleTime, "s§7!", "§a${puzzleName} §7solved in §6")
            puzzleTimer.sentMessage = true
        }
    }
}