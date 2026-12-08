package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.Setting
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.google.gson.reflect.TypeToken
import net.minecraft.core.*
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.*
import net.minecraft.world.level.block.*
import net.minecraft.world.phys.*
import java.io.File
import java.util.concurrent.*
import kotlin.math.abs

object PuzzleSolvers : Module("Puzzles", description = "Puzzle solvers, the puzzle overlay and the Creeper Beams ding.", key = null) {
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
    private val useOptimizedPatterns by BooleanSetting("Use Optimized Patterns", false, desc = "Use optimized patterns for the ice fill solver.").withDependency { iceFillSolver && iceFillDropDown }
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
    val beamsBlockWrong by BooleanSetting("Beams Block Wrong Hits", true, desc = "Blocks shots and punches on lanterns that aren't the solution's next one.").withDependency { beamsDropDown }
    private val beamsReset by ActionSetting("Reset Beams", desc = "Resets the solver.") { BeamsSolver.reset() }.withDependency { beamsSolver && beamsDropDown }

    private val icePathDropDown by DropdownSetting("Ice Path", desc = "Shows settings for the Ice Path puzzle.")
    val icePathBlockWrong by BooleanSetting("Ice Path Block Wrong Hits", true, desc = "Blocks hits and shots that push the silverfish off the shortest way out.").withDependency { icePathDropDown }
    private val icePathRoute by BooleanSetting("Ice Path Route", false, desc = "Draws the shortest way out from the silverfish.").withDependency { icePathDropDown }
    private val icePathColor by ColorSetting("Ice Path Route Color", Colors.WHITE.withAlpha(.6f), true, desc = "Color of the rest of the route.").withDependency { icePathRoute && icePathDropDown }
    private val icePathNextColor by ColorSetting("Ice Path Next Color", Colors.MINECRAFT_GREEN, true, desc = "Color of the next push.").withDependency { icePathRoute && icePathDropDown }

    private val weirdosDropDown by DropdownSetting("Three Weirdos", desc = "Shows settings for the Three Weirdos puzzle solver.")
    private val weirdosSolver by BooleanSetting("Weirdos Solver", true, desc = "Shows you the solution for the Weirdos puzzle.").withDependency { weirdosDropDown }
    private val weirdosColor by ColorSetting("Weirdos Correct Color", Colors.MINECRAFT_GREEN.withAlpha(0.7f), true, desc = "Color for the weirdos solver.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosWrongColor by ColorSetting("Weirdos Wrong Color", Colors.MINECRAFT_RED.withAlpha(.7f), true, desc = "Color for the incorrect Weirdos.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosStyle by SelectorSetting("Weirdos Style", BoxStyle.FILLED_OUTLINE, desc = "Whether or not the box should be filled.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosTracer by BooleanSetting("Weirdos Tracer", false, desc = "Shows a tracer to the correct chest.").withDependency { weirdosSolver && weirdosDropDown }
    private val weirdosTracerColor by ColorSetting("Weirdos Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the weirdos tracer.").withDependency { weirdosTracer && weirdosSolver && weirdosDropDown }
    private val weirdosBlockWrong by BooleanSetting("Weirdos Block Wrong Clicks", true, desc = "Blocks opening a chest that isn't the right one.").withDependency { weirdosDropDown }
    private val weirdosReset by ActionSetting("Reset Weirdos", desc = "Resets the solver.") { WeirdosSolver.reset() }.withDependency { weirdosSolver && weirdosDropDown }

    private val quizDropdown by DropdownSetting("Quiz", desc = "Shows settings for the trivia puzzle solver.")
    private val quizSolver by BooleanSetting("Quiz Solver", true, desc = "Solver for the trivia puzzle.").withDependency { quizDropdown }
    private val quizColor by ColorSetting("Quiz Color", Colors.MINECRAFT_GREEN.withAlpha(.75f), true, desc = "Color for the quiz solver.").withDependency { quizDropdown && quizSolver }
    private val quizDepth by BooleanSetting("Quiz Depth", false, desc = "Depth check for the trivia puzzle.").withDependency { quizDropdown && quizSolver }
    private val quizTimerHud by HUD("Quiz Timer Hud", "Displays a timer counting down until you must answer the quiz question.") { ex ->
        (if (quizSolver) QuizSolver.timerText(ex) else null)?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(quizSolver && QuizSolver.timerText(false) != null) }.withDependency { quizDropdown && quizSolver }
    private val quizTracer by BooleanSetting("Quiz Tracer", false, desc = "Shows a tracer to the correct answer.").withDependency { quizDropdown && quizSolver }
    private val quizTracerColor by ColorSetting("Quiz Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the quiz tracer.").withDependency { quizDropdown && quizSolver && quizTracer }
    private val quizBlockWrong by BooleanSetting("Quiz Block Wrong Clicks", true, desc = "Blocks clicking an answer that isn't the right one.").withDependency { quizDropdown }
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
    private val weirdosRegex = Regex("\\[NPC] (.+): (.+).?")
    private val puzzleTimersMap = hashMapOf<String, PuzzleTimer>()
    private class PuzzleTimer(val timeEntered: Long = System.currentTimeMillis(), var sentMessage: Boolean = false)
    private val puzzlePBs = PersonalBest(this, "PuzzlePBs")

    fun moveToEnd(names: List<String>) = names.mapNotNull { n -> settings.remove(n)?.let { n to it } }.forEach { (n, s) -> settings[n] = s }
    fun insertSettings(after: String, add: () -> Unit) {
        val before = settings.keys.toSet(); add(); val added = settings.filterKeys { it !in before }; val rebuilt = LinkedHashMap<String, Setting<*>>()
        for ((k, v) in settings) if (k !in added) { rebuilt[k] = v; if (k == after) rebuilt.putAll(added) }
        if (after !in rebuilt) rebuilt.putAll(added); settings.clear(); settings.putAll(rebuilt)
    }
    private inline val isInPuzzle get() = DungeonUtils.currentRoom?.data?.type == RoomType.PUZZLE

    init {
        on<TickEvent.Server> { if (!DungeonUtils.inClear) { QuizSolver.endClear(); return@on }; QuizSolver.onServerTick() }
        on<LevelEvent.Load> { puzzleTimersMap.clear(); IceFillSolver.reset(); IcePathSolver.reset(); WeirdosSolver.reset(); BoulderSolver.reset(); TPMazeSolver.reset(); BlazeSolver.unload(); BeamsSolver.reset(); QuizSolver.unload() }
        on<RoomEnterEvent> {
            BoulderSolver.onRoomEnter(this); IceFillSolver.onRoomEnter(this, useOptimizedPatterns); TPMazeSolver.onRoomEnter(this); BeamsSolver.onRoomEnter(this); BlazeSolver.onRoomEnter(this)
            val name = room?.data?.name ?: return@on; if (puzzleTimers && room.data?.type == RoomType.PUZZLE && name !in puzzleTimersMap) puzzleTimersMap[name] = PuzzleTimer()
        }
        on<EntityEvent.SetData> { if (blazeSolver) BlazeSolver.onEntityData(this) }
        on<EntityEvent.Remove> { if (blazeSolver) BlazeSolver.onEntityRemove(this) }
        on<EntityEvent.Event> { if (blazeSolver) BlazeSolver.onEntityDeath(this, blazeSendComplete) }
        on<BlockUpdateEvent> { if (DungeonUtils.inClear) { if (beamsSolver) BeamsSolver.onBlockChange(this); IceFillSolver.onBlockChange(this) } }
        on<ParticleEvent> { if (blazeSolver && hideBlazes && particle == ParticleTypes.LARGE_SMOKE && BlazeSolver.inBlazeRoom) cancel() }
        onReceive<ClientboundSoundPacket> { BeamsSolver.onSound(this) }
        on<BlockInteractEvent> { if (DungeonUtils.inClear && ((weirdosBlockWrong && WeirdosSolver.isWrongClick(pos)) || (quizBlockWrong && QuizSolver.isWrongClick(pos)))) { cancel(); blocked() } }
        on<UseItemOnPostEvent> { if (DungeonUtils.inClear && hand != InteractionHand.OFF_HAND && boulderSolver) BoulderSolver.playerInteract(this) }
        onReceive<ClientboundPlayerPositionPacket> { if (isInPuzzle && tpMaze) TPMazeSolver.tpPacket(this) }
        on<MessageEvent.Chat> {
            if (!DungeonUtils.inClear) return@on
            if (draft && isInPuzzle) failRegex.find(message)?.let { val f = it.groupValues[1].ifEmpty { it.groupValues[2] }; val cmd = "gfs architect's first draft 1"; if (draftMode == DraftMode.AUTO && f == mc.player?.gameProfile?.name) sendCommand(cmd) else modMessage("§7Click §ehere §7to fetch architect's draft", chatStyle = Style.EMPTY.withClickEvent(ClickEvent.RunCommand(cmd)).withHoverEvent(HoverEvent.ShowText(Component.literal("Click to fetch the architect's draft")))) }
            if (weirdosSolver && message.startsWith("[NPC] ") && DungeonUtils.currentRoomName == "Three Weirdos") weirdosRegex.find(message)?.destructured?.let { (npc, m) -> WeirdosSolver.onNPCMessage(npc, m) }
            if (quizSolver) QuizSolver.onMessage(message)
        }
        on<MessageEvent.ModifyChat> { if (quizSolver && DungeonUtils.inClear) QuizSolver.recolor(message)?.let { component = it } }
        onReceive<ClientboundBlockEventPacket> {
            if (!DungeonUtils.inClear || block != Blocks.CHERRY_LOG) return@onReceive; val room = DungeonUtils.currentRoom?.takeIf { it.data?.type == RoomType.PUZZLE } ?: return@onReceive
            val done = when (room.data?.name) {
                "Three Weirdos" -> pos.equalsOneOf(room.getRealCoords(BlockPos(18, 69, 24)), room.getRealCoords(BlockPos(16, 69, 25)), room.getRealCoords(BlockPos(14, 69, 24)))
                "Ice Fill" -> pos.equalsOneOf(room.getRealCoords(BlockPos(14, 75, 29)), room.getRealCoords(BlockPos(16, 75, 29)))
                "Teleport Maze" -> pos == room.getRealCoords(BlockPos(15, 70, 20)); "Water Board" -> pos == room.getRealCoords(BlockPos(15, 56, 22))
                "Boulder" -> pos == room.getRealCoords(BlockPos(15, 66, 29)); "Ice Path" -> pos == room.getRealCoords(BlockPos(15, 67, 28)); else -> false
            }; if (done) onPuzzleComplete(room.data?.name ?: return@onReceive)
        }
        on<TickEvent.End> { if (DungeonUtils.inClear) { if (icePathRoute) IcePathSolver.onTick(); BlazeSolver.onTick(blazeSolver) } }
        on<RenderExtractEvent> {
            if (!DungeonUtils.inClear) return@on
            if (iceFillSolver) IceFillSolver.onRenderWorld(this, iceFillColor); if (weirdosSolver) WeirdosSolver.onRenderWorld(this, weirdosColor, weirdosWrongColor, weirdosStyle)
            if (boulderSolver) BoulderSolver.onRenderWorld(this, showAllBoulderClicks, boulderStyle, boulderColor)
            if (blazeSolver) { BlazeSolver.onRenderWorld(this, blazeLineNext, blazeLineAmount, blazeStyle, blazeFirstColor, blazeSecondColor, blazeThirdColor, blazeAllColor, blazeLineWidth); if (blazeSpot) BlazeSolver.renderSpot(this, blazeSpotColor); if (blazeTracer) BlazeSolver.tracer(this, blazeTracerColor) }
            if (weirdosSolver && weirdosTracer) WeirdosSolver.tracer(this, weirdosTracerColor); if (beamsSolver && beamsNextTracer) BeamsSolver.tracer(this, beamsNextTracerColor)
            if (quizSolver && quizTracer) QuizSolver.tracer(this, quizTracerColor); if (beamsSolver) BeamsSolver.onRenderWorld(this, beamStyle, beamsTracer, beamsAlpha)
            if (quizSolver) QuizSolver.onRenderWorld(this, quizColor, quizDepth); if (icePathRoute) IcePathSolver.onRenderWorld(this, icePathColor, icePathNextColor)
            if (tpMaze) TPMazeSolver.onRenderWorld(this, mazeColorOne, mazeColorMultiple, mazeColorVisited, mazeShowTracer, mazeTracerColor)
        }
    }

    @JvmStatic fun shouldHideBlaze(entity: Entity) = enabled && blazeSolver && hideBlazes && DungeonUtils.inClear && (entity is Blaze || BlazeSolver.isBlazeTag(entity))
    fun onPuzzleComplete(puzzleName: String) {
        val t = puzzleTimersMap[puzzleName]?.takeIf { !it.sentMessage } ?: return; val sec = (System.currentTimeMillis() - t.timeEntered) / 1000f
        if (sec >= (Puzzle.entries.find { it.displayName == puzzleName }?.timeToBeat ?: 0)) { puzzlePBs.time(puzzleName, sec, "s§7!", "§a${puzzleName} §7solved in §6"); t.sentMessage = true }
    }
}

object WeirdosSolver {
    private var correctPos: BlockPos? = null; private val wrongPositions = CopyOnWriteArraySet<BlockPos>()
    private val solutions = arrayOf(Regex("The reward is not in my chest!"), Regex("At least one of them is lying, and the reward is not in .+'s chest.?"), Regex("My chest doesn't have the reward. We are all telling the truth.?"), Regex("My chest has the reward and I'm telling the truth!"), Regex("The reward isn't in any of our chests.?"), Regex("Both of them are telling the truth. Also, .+ has the reward in their chest.?"))
    private val wrong = arrayOf(Regex("One of us is telling the truth!"), Regex("They are both telling the truth. The reward isn't in .+'s chest."), Regex("We are all telling the truth!"), Regex(".+ is telling the truth and the reward is in his chest."), Regex("My chest doesn't have the reward. At least one of the others is telling the truth!"), Regex("One of the others is lying."), Regex("They are both telling the truth, the reward is in .+'s chest."), Regex("They are both lying, the reward is in my chest!"), Regex("The reward is in my chest."), Regex("The reward is not in my chest. They are both lying."), Regex(".+ is telling the truth."), Regex("My chest has the reward."))
    fun onNPCMessage(npc: String, msg: String) {
        val isSol = solutions.any { it.matches(msg) }; if (!isSol && wrong.none { it.matches(msg) }) return
        val npcE = mc.level?.entitiesForRendering()?.find { it is ArmorStand && it.name.string == npc } ?: return; val room = DungeonUtils.currentRoom ?: return
        val pos = room.getRealCoords(room.getRelativeCoords(BlockPos(npcE.x.toInt() - 1, 69, npcE.z.toInt() - 1)).offset(1, 0, 0))
        if (isSol) { correctPos = pos; playSoundAtPlayer(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 2f, 1f) } else wrongPositions.add(pos)
    }
    fun onRenderWorld(e: RenderExtractEvent, cOk: Color, cWrong: Color, s: BoxStyle) { if (DungeonUtils.currentRoomName == "Three Weirdos") { correctPos?.let { e.drawStyledBox(AABB(it), cOk, s) }; for (p in wrongPositions) e.drawStyledBox(AABB(p), cWrong, s) } }
    fun tracer(e: RenderExtractEvent, color: Color) { if (DungeonUtils.currentRoomName == "Three Weirdos") correctPos?.let { e.drawTracer(it.center, color, false) } }
    fun isWrongClick(pos: BlockPos) = DungeonUtils.currentRoomName == "Three Weirdos" && mc.level?.getBlockState(pos)?.block == Blocks.CHEST && (correctPos?.let { it != pos } ?: (pos in wrongPositions))
    fun reset() { correctPos = null; wrongPositions.clear() }
}

object BoulderSolver {
    private class BoxPosition(val render: AABB, val click: BlockPos); private var currentPositions = mutableListOf<BoxPosition>()
    private val solutions: Map<String, List<List<Int>>> = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/boulder-solutions.json")) ?: emptyMap()
    fun onRoomEnter(event: RoomEnterEvent) {
        val room = event.room?.takeIf { it.data?.name == "Boulder" } ?: return reset()
        val str = buildString { for (z in 24 downTo 9 step 3) for (x in 24 downTo 6 step 3) append(if (mc.level?.getBlockState(room.getRealCoords(BlockPos(x, 66, z)))?.isAir == true) '0' else '1') }
        currentPositions = solutions[str]?.mapTo(mutableListOf()) { BoxPosition(AABB(room.getRealCoords(BlockPos(it[0], 65, it[1]))), room.getRealCoords(BlockPos(it[2], 65, it[3]))) } ?: return
    }
    fun onRenderWorld(e: RenderExtractEvent, showAll: Boolean, style: BoxStyle, color: Color) { if (DungeonUtils.currentRoomName == "Boulder") if (showAll) currentPositions.forEach { e.drawStyledBox(it.render, color, style, false) } else currentPositions.firstOrNull()?.let { e.drawStyledBox(it.render, color, style, false) } }
    fun playerInteract(event: UseItemOnPostEvent) { currentPositions.removeIf { it.click == event.hitResult.blockPos } }; fun reset() { currentPositions = mutableListOf() }
}

object BlazeSolver {
    private class Target(val stand: ArmorStand, var hp: Int); private val blazes = ArrayList<Target>(10); private val hpOf = NameMemo({ maxHealth(it.string) })
    private var roomFound = false; private var spotRoom: DungeonRoom? = null; private var spotBox: AABB? = null
    val inBlazeRoom get() = DungeonUtils.currentRoom?.data?.name.let { it == "Lower Blaze" || it == "Higher Blaze" }
    fun isBlazeTag(e: Entity) = e is ArmorStand && blazes.isNotEmpty() && inBlazeRoom && blazes.any { it.stand.id == e.id }
    private fun inBlazeTile(e: Entity) = ((Mth.floor(e.x) + 201) shr 5).let { c -> ((Mth.floor(e.z) + 201) shr 5).let { r -> c in 0..5 && r in 0..5 && DungeonScan.tiles[r * 6 + c].room?.data?.name.let { it == "Lower Blaze" || it == "Higher Blaze" } } }
    fun onTick(solving: Boolean) { if (!roomFound && DungeonScan.tiles.any { it.room?.data?.name.let { n -> n == "Lower Blaze" || n == "Higher Blaze" } }) { roomFound = true; if (solving) mc.level?.entitiesForRendering()?.forEach { if (it is ArmorStand) consider(it) } } }
    fun onEntityData(event: EntityEvent.SetData) { (event.entity as? ArmorStand)?.let(::consider) }
    private fun consider(stand: ArmorStand) {
        if (!DungeonUtils.inClear || stand.isDeadOrDying) return; val custom = stand.customName ?: return; if (!inBlazeTile(stand)) return
        val hp = hpOf[stand, custom] ?: return; val known = blazes.firstOrNull { it.stand.uuid == stand.uuid }
        if (known != null) { if (known.hp == hp) return; known.hp = hp } else blazes.add(Target(stand, hp)); order(DungeonUtils.currentRoom?.data?.name)
    }
    private fun maxHealth(tag: String): Int? {
        if (!tag.endsWith('❤') || !tag.startsWith("[Lv") || " Blaze " !in tag) return null
        val slash = tag.lastIndexOf('/'); if (slash < 0 || slash + 1 >= tag.length - 1) return null; var hp = 0
        for (i in slash + 1 until tag.length - 1) { val c = tag[i]; if (c == ',') continue; if (c !in '0'..'9') return null; hp = hp * 10 + (c - '0') }; return hp
    }
    private fun order(room: String?) { if (room == "Lower Blaze") blazes.sortByDescending { it.hp } else blazes.sortBy { it.hp } }
    fun onRoomEnter(event: RoomEnterEvent) { if (blazes.size > 1) order(event.room?.data?.name) }
    fun onEntityRemove(event: EntityEvent.Remove) { if (blazes.isNotEmpty()) blazes.removeIf { it.stand.id == event.entity.id } }
    fun onEntityDeath(event: EntityEvent.Event, sendComplete: Boolean) {
        if (event.id != 3.toByte() || event.entity !is Blaze || blazes.isEmpty() || !blazes.removeIf { it.stand.id == event.entity.id + 1 } || blazes.isNotEmpty() || !inBlazeRoom) return
        DungeonListener.puzzles.find { it == Puzzle.BLAZE }?.status = PuzzleStatus.Completed; PuzzleSolvers.onPuzzleComplete(DungeonUtils.currentRoomName); if (sendComplete) PartyChat.say("Blaze puzzle solved!")
    }
    fun renderSpot(event: RenderExtractEvent, color: Color) {
        val room = DungeonUtils.currentRoom ?: return; val name = room.data?.name; if ((name != "Lower Blaze" && name != "Higher Blaze") || Puzzle.BLAZE.status == PuzzleStatus.Completed) return
        if (spotRoom !== room || spotBox == null) { if (room.clayPos == null) return; spotBox = AABB(room.getRealCoords(if (name == "Higher Blaze") BlockPos(9, 95, 18) else BlockPos(21, 56, 15))); spotRoom = room }
        event.drawStyledBox(spotBox!!, color, BoxStyle.FILLED_OUTLINE, depth = false)
    }
    private fun box(s: ArmorStand) = s.boundingBox.inflate(0.5, 1.0, 0.5).move(0.0, -1.0, 0.0)
    fun onRenderWorld(e: RenderExtractEvent, nextLine: Boolean, lineAmt: Int, style: BoxStyle, c1: Color, c2: Color, c3: Color, cOther: Color, lineW: Float) {
        if (blazes.isEmpty() || !inBlazeRoom) return
        for (i in blazes.indices) { val c = when (i) { 0 -> c1; 1 -> c2; 2 -> c3; else -> cOther }; val aabb = box(blazes[i].stand); e.drawStyledBox(aabb, c, style, depth = true); if (nextLine && i in 1..lineAmt) e.drawLine(listOf(blazes[i - 1].stand.boundingBox.center, aabb.center), color = c, thickness = lineW, depth = true) }
    }
    fun tracer(e: RenderExtractEvent, color: Color) { if (blazes.isNotEmpty() && inBlazeRoom) e.drawTracer(box(blazes[0].stand).center, color, false) }
    fun wantsShots() = PuzzleSolvers.enabled && PuzzleSolvers.blazeBlockWrong && DungeonUtils.inClear && blazes.isNotEmpty() && inBlazeRoom
    fun blocksShot(shot: List<PuzzleArrows.Flight>): Boolean {
        if (!wantsShots()) return false; val level = mc.level ?: return false
        val boxes = blazes.map { (level.getEntity(it.stand.id - 1) as? Blaze)?.boundingBox?.inflate(0.3) ?: box(it.stand) }; val firstHit = IntArray(boxes.size) { Int.MAX_VALUE }
        for (arrow in PuzzleArrows.flying(false)) PuzzleArrows.land(arrow, boxes)?.let { if (it.box >= 0 && it.tick < firstHit[it.box]) firstHit[it.box] = it.tick }
        return shot.any { arrow -> PuzzleArrows.land(arrow, boxes)?.let { it.box >= 0 && (0 until it.box).any { i -> firstHit[i] >= it.tick } } == true }
    }
    fun unload() { reset(); roomFound = false }; fun reset() { blazes.clear(); hpOf.clear(); spotRoom = null; spotBox = null }
}

object BeamsSolver {
    private var lanternPairs: List<List<Int>> = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/creeper-beams-solutions.json")) ?: emptyList()
    private val currentLanternPairs = ConcurrentHashMap<BlockPos, Pair<BlockPos, Color>>(); private val partners = ConcurrentHashMap<BlockPos, BlockPos>(); private val mine = ConcurrentHashMap<BlockPos, Long>()
    private var selected: BlockPos? = null; private var boxes = emptyArray<AABB>(); private var fills = emptyArray<AABB>(); private var tracers = emptyArray<List<Vec3>>()
    private var baseColors = emptyArray<Color>(); private var drawColors = emptyArray<Color>(); private var drawAlpha = Float.NaN; private val batch = BoxBatch()
    private val colors = arrayOf(Colors.MINECRAFT_GOLD, Colors.MINECRAFT_GREEN, Colors.MINECRAFT_LIGHT_PURPLE, Colors.MINECRAFT_DARK_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_DARK_RED, Colors.WHITE, Colors.MINECRAFT_DARK_PURPLE)

    fun onRoomEnter(event: RoomEnterEvent) = event.room.let { if (it?.data?.name != "Creeper Beams") reset() else recalculateLanternPairs(it) }
    private fun recalculateLanternPairs(room: DungeonRoom) {
        val level = mc.level; currentLanternPairs.clear(); partners.clear()
        lanternPairs.forEachIndexed { idx, l ->
            val a = room.getRealCoords(BlockPos(l[0], l[1], l[2])); val b = room.getRealCoords(BlockPos(l[3], l[4], l[5])); val ba = level?.getBlockState(a)?.block; val bb = level?.getBlockState(b)?.block
            if (ba == Blocks.SEA_LANTERN && bb == Blocks.SEA_LANTERN) currentLanternPairs[a] = b to colors[idx % colors.size]
            if (ba.isBeamEnd() && bb.isBeamEnd()) { partners[a] = b; partners[b] = a }
        }
        val pairs = currentLanternPairs.entries.toList(); boxes = Array(pairs.size * 2) { AABB(if (it % 2 == 0) pairs[it / 2].key else pairs[it / 2].value.first) }
        fills = Array(boxes.size) { boxes[it].inflate(0.00005) }; tracers = Array(pairs.size) { listOf(pairs[it].key.center, pairs[it].value.first.center) }
        baseColors = Array(pairs.size) { pairs[it].value.second }; drawAlpha = Float.NaN
    }
    private fun Block?.isBeamEnd() = this == Blocks.SEA_LANTERN || this == Blocks.PRISMARINE
    fun onRenderWorld(event: RenderExtractEvent, beamStyle: BoxStyle, beamsTracer: Boolean, beamsAlpha: Float) {
        if (boxes.isEmpty() || DungeonUtils.currentRoomName != "Creeper Beams") return
        if (drawAlpha != beamsAlpha || drawColors.size != baseColors.size) { drawColors = Array(baseColors.size) { baseColors[it].withAlpha(beamsAlpha) }; drawAlpha = beamsAlpha }
        batch.clear()
        for (i in boxes.indices) { val c = drawColors[i / 2]; if (beamStyle != BoxStyle.OUTLINE) if (beamStyle == BoxStyle.FILLED) batch.filled(boxes[i], c, true) else batch.filled(fills[i], c.multiplyAlphaRgba(0.5f), true); if (beamStyle != BoxStyle.FILLED) batch.outline(boxes[i], c, depth = true) }
        event.drawBoxes(batch); if (beamsTracer) for (i in tracers.indices) event.drawLine(tracers[i], color = drawColors[i], depth = false)
    }
    fun tracer(event: RenderExtractEvent, color: Color) {
        if (DungeonUtils.currentRoomName != "Creeper Beams") return; val level = mc.level ?: return; val player = mc.player ?: return
        var to = selected?.let { partners[it] }?.takeIf { level.getBlockState(it).block == Blocks.SEA_LANTERN }
        if (to == null) { var best = Double.MAX_VALUE; for ((a, pair) in currentLanternPairs) { player.distanceToSqr(a.center).let { if (it < best) { best = it; to = a } }; player.distanceToSqr(pair.first.center).let { if (it < best) { best = it; to = pair.first } } } }
        event.drawTracer((to ?: return).center, color, false)
    }
    fun onBlockChange(event: BlockUpdateEvent) {
        if (DungeonUtils.currentRoomName != "Creeper Beams") return
        if (event.old.isAir && event.updated.block == Blocks.CHEST && event.pos == DungeonUtils.currentRoom?.getRealCoords(BlockPos(15, 69, 15))) PuzzleSolvers.onPuzzleComplete("Creeper Beams")
        if (event.pos == selected && event.updated.block == Blocks.PRISMARINE) selected = null
        if (event.old.block.isBeamEnd() && event.updated.block.isBeamEnd()) mc.execute { recalculateLanternPairs(DungeonUtils.currentRoom ?: return@execute) }
    }
    fun onSound(packet: ClientboundSoundPacket) {
        if (packet.sound.value() != SoundEvents.ELDER_GUARDIAN_HURT || DungeonUtils.currentRoomName != "Creeper Beams") return
        val pos = BlockPos.containing(packet.x, packet.y, packet.z); mc.execute { if ((mine.remove(pos) ?: 0L) >= System.currentTimeMillis()) selected = if (packet.pitch > 1.9f) null else pos }
    }
    fun blocksPunch(): Boolean {
        if (!active()) return false; val pos = (mc.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }?.blockPos ?: return false
        if (!isLantern(pos)) return false; if (wrong(landings(PuzzleArrows.flying(true), false) + Hit(pos, 0, false, true))) { PuzzleSolvers.blocked(); return true }
        mine[pos] = System.currentTimeMillis() + 3000L; return false
    }
    fun wantsShots() = active(); fun blocksShot(shot: List<PuzzleArrows.Flight>) = active() && wrong(landings(PuzzleArrows.flying(true), false) + landings(shot, true))
    fun fired(shot: List<PuzzleArrows.Flight>) { if (active()) for (h in landings(shot, true)) mine[h.pos] = System.currentTimeMillis() + 3000L }
    private class Hit(val pos: BlockPos, val tick: Int, val arrow: Boolean, val new: Boolean)
    private fun active() = PuzzleSolvers.enabled && PuzzleSolvers.beamsBlockWrong && DungeonUtils.inClear && DungeonUtils.currentRoomName == "Creeper Beams" && partners.isNotEmpty()
    private fun landings(flights: List<PuzzleArrows.Flight>, new: Boolean) = (mc.player?.let { p -> mc.level?.getEntitiesOfClass(Mob::class.java, p.boundingBox.inflate(32.0))?.map { it.boundingBox.inflate(0.3) } } ?: emptyList()).let { stops ->
        flights.mapNotNull { f -> PuzzleArrows.land(f, emptyList(), stops)?.let { l -> l.block?.takeIf(::isLantern)?.let { Hit(it, l.tick, true, new) } } }
    }
    private fun isLantern(pos: BlockPos) = (mc.level?.getBlockState(pos)?.block to DungeonUtils.currentRoom?.getRelativeCoords(pos)?.y).let { (b, y) -> y != null && ((b == Blocks.SEA_LANTERN && y >= 68) || (b == Blocks.PRISMARINE && partners.containsKey(pos))) }
    private fun wrong(hits: List<Hit>): Boolean {
        val level = mc.level ?: return false; var sel = selected; var lastArrow = -5; val linked = HashSet<BlockPos>(); fun lit(p: BlockPos) = p !in linked && level.getBlockState(p).block == Blocks.SEA_LANTERN
        for (h in hits.sortedBy { it.tick }) {
            if (h.arrow) { if (h.tick - lastArrow < 10) continue; lastArrow = h.tick }
            val ok = if (lit(h.pos)) { val s = sel; val g = if (s == null) partners.containsKey(h.pos) else partners[s] == h.pos; if (s == null) sel = h.pos else { if (g) { linked += s; linked += h.pos }; sel = null }; g } else partners[h.pos]?.let { lit(it) } ?: true
            if (!ok && h.new) return true
        }
        return false
    }
    fun reset() { currentLanternPairs.clear(); boxes = emptyArray(); fills = emptyArray(); tracers = emptyArray(); baseColors = emptyArray(); partners.clear(); mine.clear(); selected = null }
}

object QuizSolver {
    private const val ORUO = "[STATUE] Oruo the Omniscient: "
    private val answers: MutableMap<String, List<String>> = (JsonResourceLoader.loadJson<MutableMap<String, List<String>>>(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/quiz-answers.json")) ?: mutableMapOf()).also {
        runCatching { val f = File(AdmMod.configFile, "quiz-answers.json"); if (f.exists()) JsonResourceLoader.defaultGson.fromJson<Map<String, List<String>>>(f.readText(), object : TypeToken<Map<String, List<String>>>() {}.type)?.let(it::putAll) }
    }
    private val shortest = answers.keys.minOfOrNull { it.length } ?: 0; private var triviaAnswers: List<String>? = null
    private val triviaOptions = arrayOfNulls<BlockPos>(3); private val below = arrayOfNulls<BlockPos>(3); private val belowBox = arrayOfNulls<AABB>(3)
    private val correct = BooleanArray(3); private val timer = IntArray(3); private var shownKey = -1L; private var shownText = ""; private val exampleText by lazy { format(220, 220, 1) }
    private fun startTimer(ticks: Int, stage: Int) { timer[0] = ticks; timer[1] = ticks; timer[2] = stage }; fun onServerTick() { if (timer[0] > 0) timer[0]-- }
    fun timerText(example: Boolean): String? {
        if (example) return exampleText; val tick = timer[0]; if (tick <= 0 || !DungeonUtils.inClear) return null; val key = (tick.toLong() shl 32) or (timer[1].toLong() shl 2) or timer[2].toLong()
        if (key != shownKey) { shownKey = key; shownText = format(tick, timer[1], timer[2]) }; return shownText
    }
    private fun format(tick: Int, len: Int, stage: Int) = "§5Quiz §8(§f$stage§8/§f3§8): ${if (tick >= len * 0.66f) "§a" else if (tick >= len * 0.33f) "§6" else "§c"}${(tick / 20f).toFixed()}s"
    fun onMessage(msg: String) {
        if (msg.startsWith(ORUO)) {
            when (msg) { "${ORUO}I am Oruo the Omniscient. I have lived many lives. I have learned all there is to know." -> startTimer(220, 1); "${ORUO}2 questions left... Then you will have proven your worth to me!" -> if (timer[2] != 2) startTimer(100, 2); "${ORUO}One more question!" -> if (timer[2] != 3) startTimer(100, 3) }
            if (msg.endsWith("correctly!")) { if ("answered the final question" in msg) { PuzzleSolvers.onPuzzleComplete("Quiz"); return reset() }; if ("answered Question #" in msg) { correct.fill(false); startTimer(if ("Question #1 " in msg) 140 else 139, if ("Question #1 " in msg) 2 else 3) } }
        }
        if (!DungeonUtils.inClear) return; placeIfNeeded(); val line = msg.trim(); val slot = slotOf(line); if (slot >= 0 && isRight(msg)) correct[slot] = true
        if (line == "What SkyBlock year is it?") { triviaAnswers = listOf("Year ${(((System.currentTimeMillis() / 1000) - 1560276000) / 446400).toInt() + 1}"); return }
        answers[line]?.let { triviaAnswers = it; return }; if (msg.length >= shortest) answers.entries.firstOrNull { it.key in msg }?.let { triviaAnswers = it.value }
    }
    private fun slotOf(line: String) = when (line.firstOrNull()) { 'ⓐ' -> 0; 'ⓑ' -> 1; 'ⓒ' -> 2; else -> -1 }
    private fun isRight(msg: String) = triviaAnswers?.any { msg.endsWith(it) } == true
    fun recolor(msg: String): Component? = if (slotOf(msg.trim()) < 0 || triviaAnswers == null) null else Component.literal(if (isRight(msg)) "§a$msg" else "§8$msg")
    private fun quizRoom() = DungeonScan.rooms.firstOrNull { it.name == "Quiz" }
    private fun placeIfNeeded() {
        if (triviaOptions[0] != null) return; val quiz = quizRoom()?.takeIf { it.clayPos != null && it.rotation != null } ?: return
        val xs = intArrayOf(20, 15, 10); val zs = intArrayOf(6, 9, 6); for (i in 0..2) { val p = quiz.getRealCoords(BlockPos(xs[i], 70, zs[i])); val u = p.below(); triviaOptions[i] = p; below[i] = u; belowBox[i] = AABB(u) }
    }
    fun onRenderWorld(e: RenderExtractEvent, c: Color, d: Boolean) { if (triviaAnswers != null && DungeonUtils.currentRoomName == "Quiz") { placeIfNeeded(); for (i in 0..2) if (correct[i]) belowBox[i]?.let { e.drawFilledBox(it, c, depth = d); e.drawBeaconBeam(below[i]!!, c) } } }
    fun tracer(e: RenderExtractEvent, c: Color) { if (triviaAnswers != null && DungeonUtils.currentRoomName == "Quiz") for (i in 0..2) if (correct[i]) belowBox[i]?.let { e.drawTracer(it.center, c, false) } }
    fun isWrongClick(pos: BlockPos) = (correct[0] || correct[1] || correct[2]) && DungeonUtils.currentRoomName == "Quiz" && mc.player?.isShiftKeyDown != true && (0..2).any { i -> triviaOptions[i]?.let { it.distSqr(pos) <= 2.0 && !correct[i] } == true }
    fun endClear() { if (timer[0] > 0 || triviaAnswers != null) reset() }
    fun reset() { correct.fill(false); triviaAnswers = null; timer.fill(0) }; fun unload() { reset(); triviaOptions.fill(null); below.fill(null); belowBox.fill(null) }
}

object IcePathSolver {
    private val DIRS = arrayOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)
    private var pending: BlockPos? = null; private var pendingUntil = 0L; private var lastAlert = 0L; private var cached: Map<BlockPos, Int>? = null; private var cachedAt = 0L
    private var routeFish: Silverfish? = null; private var routeFrom: BlockPos? = null; private var routeKey = -1L; private var routeMoving = false
    private var route = DoubleArray(0); private var routeLen = 0; private val nextStep = DoubleArray(6); private var hasNext = false
    private fun room() = DungeonUtils.currentRoom?.takeIf { it.data?.name == "Ice Path" }
    private fun fish(r: DungeonRoom) = mc.level?.getEntitiesOfClass(Silverfish::class.java, AABB(r.getRealCoords(BlockPos(15, 67, 16))).inflate(12.0, 4.0, 12.0))?.firstOrNull { it.isAlive }
    private fun free(r: DungeonRoom, c: BlockPos) = ((c.x in 7..23 && c.z in 8..24) || (c.x in 14..16 && c.z in 25..28)) && mc.level?.getBlockState(r.getRealCoords(BlockPos(c.x, 67, c.z)))?.isAir == true
    private fun slide(r: DungeonRoom, c: BlockPos, d: Direction): Pair<BlockPos, Boolean> { var at = c; while (free(r, at.relative(d))) at = at.relative(d); return at to (d == Direction.SOUTH && at.x in 14..16 && at.z >= 24) }
    private fun distances(room: DungeonRoom): Map<BlockPos, Int> {
        cached?.takeIf { System.currentTimeMillis() - cachedAt < 1000 }?.let { return it }; val into = HashMap<BlockPos, MutableList<BlockPos>>(); val dist = HashMap<BlockPos, Int>(); val q = ArrayDeque<BlockPos>()
        for (x in 7..23) for (z in 8..28) { val c = BlockPos(x, 67, z); if (free(room, c)) for (d in DIRS) { val (to, out) = slide(room, c, d); if (out) { if (dist.put(c, 1) == null) q.add(c) } else if (to != c) into.getOrPut(to) { ArrayList() }.add(c) } }
        while (q.isNotEmpty()) { val c = q.removeFirst(); val d = dist.getValue(c) + 1; for (f in into[c].orEmpty()) if (f !in dist) { dist[f] = d; q.add(f) } }
        return dist.also { cached = it; cachedAt = System.currentTimeMillis() }
    }
    private fun moving(f: Silverfish) = (f.x - f.xo).let { dx -> (f.z - f.zo).let { dz -> dx * dx + dz * dz >= 1e-4 } }
    private fun restCell(room: DungeonRoom, fish: Silverfish): BlockPos {
        pending?.takeIf { System.currentTimeMillis() < pendingUntil }?.let { return it }; val now = room.getRelativeCoords(BlockPos.containing(fish.x, 67.0, fish.z)).atY(67); if (!moving(fish)) return now
        val dx = fish.x - fish.xo; val dz = fish.z - fish.zo; val real = room.getRealCoords(now)
        val step = if (abs(dx) > abs(dz)) real.offset(if (dx > 0) 1 else -1, 0, 0) else real.offset(0, 0, if (dz > 0) 1 else -1)
        val rel = room.getRelativeCoords(step).atY(67); return DIRS.firstOrNull { now.relative(it) == rel }?.let { slide(room, now, it).first } ?: now
    }
    private fun judge(room: DungeonRoom, from: BlockPos, landMs: Long): Boolean {
        val real = mc.player?.direction ?: return false; val a = room.getRelativeCoords(BlockPos.ZERO.atY(67)); val b = room.getRelativeCoords(BlockPos.ZERO.relative(real).atY(67))
        val d = DIRS.firstOrNull { a.relative(it) == b } ?: return false; val dist = distances(room); val here = dist[from] ?: return false; val (to, out) = slide(room, from, d)
        if (!out && to != from && dist[to] != here - 1) { if (System.currentTimeMillis() - lastAlert > 1000) { lastAlert = System.currentTimeMillis(); modMessage("§cBlocked: that push isn't on the shortest way out") }; return true }
        if (to != from) { pending = to; pendingUntil = System.currentTimeMillis() + landMs + 400 }; return false
    }
    private fun active() = PuzzleSolvers.enabled && PuzzleSolvers.icePathBlockWrong && DungeonUtils.inClear
    fun blocksPunch(): Boolean { if (!active()) return false; val r = room() ?: return false; val f = (mc.hitResult as? EntityHitResult)?.entity as? Silverfish ?: return false; if (moving(f) || !judge(r, restCell(r, f), 0)) return false; PuzzleSolvers.blocked(); return true }
    fun wantsShots() = active()
    fun blocksShot(shot: List<PuzzleArrows.Flight>): Boolean {
        if (!active()) return false; val r = room() ?: return false; val f = fish(r) ?: return false; val from = restCell(r, f); val rest = r.getRealCoords(from)
        val boxes = listOf(f.boundingBox.inflate(0.3), AABB(rest).setMaxY(rest.y + 1.0).deflate(0.3, 0.0, 0.3).inflate(0.3))
        return judge(r, from, (shot.mapNotNull { PuzzleArrows.land(it, boxes)?.takeIf { l -> l.box >= 0 }?.tick }.minOrNull() ?: return false) * 50L)
    }
    fun onTick() {
        val r = room() ?: return clearRoute(); val f = routeFish?.takeIf { it.isAlive && !it.isRemoved } ?: fish(r)?.also { routeFish = it } ?: return clearRoute()
        val key = f.blockPosition().asLong(); val mov = moving(f); val pend = pending?.takeIf { System.currentTimeMillis() < pendingUntil }; if (key == routeKey && mov == routeMoving && routeFrom == pend) return
        routeKey = key; routeMoving = mov; routeFrom = pend; val dist = distances(r); routeLen = 0; hasNext = false; var at = restCell(r, f); var left = dist[at] ?: return
        while (left > 0) {
            val next = DIRS.firstNotNullOfOrNull { d -> slide(r, at, d).let { (to, out) -> to.takeIf { to != at && (if (left == 1) out else dist[to] == left - 1) } } } ?: return
            if (routeLen + 6 > route.size) route = route.copyOf(maxOf(24, route.size * 2))
            val ra = r.getRealCoords(at); val rb = r.getRealCoords(next); route[routeLen++] = ra.x + 0.5; route[routeLen++] = 67.05; route[routeLen++] = ra.z + 0.5; route[routeLen++] = rb.x + 0.5; route[routeLen++] = 67.05; route[routeLen++] = rb.z + 0.5; at = next; left--
        }
        if (routeLen >= 6) { System.arraycopy(route, 0, nextStep, 0, 6); System.arraycopy(route, 6, route, 0, routeLen - 6); routeLen -= 6; hasNext = true }
    }
    private fun clearRoute() { routeFish = null; routeFrom = null; routeKey = -1L; routeLen = 0; hasNext = false }
    fun onRenderWorld(e: RenderExtractEvent, c: Color, nc: Color) { if (hasNext) { e.drawSegments(nextStep, 6, nc.rgba, depth = true); e.drawSegments(route, routeLen, c.rgba, depth = true) } }
    fun reset() { pending = null; cached = null; clearRoute() }
}
