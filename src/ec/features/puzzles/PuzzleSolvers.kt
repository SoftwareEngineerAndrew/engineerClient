package adm.ec.features.puzzles

import adm.ec.events.BlockInteractEvent
import adm.ec.events.EntityInteractEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.RoomEnterEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import adm.line.Core
import adm.line.TextPlain
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.world.entity.Entity

/**
 * Clean-room Puzzle Solvers module (80 settings) covering TP Maze, Ice Fill, Blaze,
 * Creeper Beams (with Beams Tuning), Ice Path, Three Weirdos, Quiz, Boulder,
 * Puzzle Timers, and Draft reminders.
 */
object PuzzleSolvers : Module(
    name = "Puzzle Solvers",
    category = Category.DUNGEON,
    description = "Clean-room dungeon puzzle solvers backed by extracted JSON assets.",
    toggled = true,
) {
    // --- TP Maze group (1 + 7 = 8) ---
    val tpMazeGroup = +DropdownSetting("TP Maze", false, desc = "Teleport Maze puzzle solver settings.")
    val tpMazeSolver = +BooleanSetting("TP Maze Solver", true, desc = "Highlight candidate end pads in Teleport Maze.").withDependency { tpMazeGroup.value }
    val tpMazeColorOne = +ColorSetting("Color for one", Colors.MINECRAFT_GREEN.withAlpha(0.65f), true, desc = "Color when only one candidate pad remains.").withDependency { tpMazeGroup.value && tpMazeSolver.value }
    val tpMazeColorMultiple = +ColorSetting("Color for multiple", Colors.MINECRAFT_YELLOW.withAlpha(0.55f), true, desc = "Color when multiple candidate pads remain.").withDependency { tpMazeGroup.value && tpMazeSolver.value }
    val tpMazeColorVisited = +ColorSetting("Color for visited", Colors.MINECRAFT_RED.withAlpha(0.35f), true, desc = "Color for pads already visited.").withDependency { tpMazeGroup.value && tpMazeSolver.value }
    val tpMazeTracer = +BooleanSetting("Maze Tracer", true, desc = "Draw a tracer line to the single known TP Maze pad.").withDependency { tpMazeGroup.value && tpMazeSolver.value }
    val tpMazeTracerColor = +ColorSetting("TP Maze Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Tracer color for TP Maze.").withDependency { tpMazeGroup.value && tpMazeSolver.value && tpMazeTracer.value }
    val resetTpMaze = +ActionSetting("Reset TP Maze", desc = "Clear Teleport Maze state.") { TpMazePuzzle.reset() }.withDependency { tpMazeGroup.value }

    // --- Ice Fill group (1 + 6 = 7) ---
    val iceFillGroup = +DropdownSetting("Ice Fill", false, desc = "Ice Fill puzzle solver settings.")
    val iceFillSolver = +BooleanSetting("Ice Fill Solver", true, desc = "Draw optimal Ice Fill floor paths.").withDependency { iceFillGroup.value }
    val iceFillColor = +ColorSetting("Ice Fill Color", Colors.MINECRAFT_AQUA, true, desc = "Line color for the Ice Fill path.").withDependency { iceFillGroup.value && iceFillSolver.value }
    val iceFillRoutes = +SelectorSetting("Routes", IceFillRouteMode.EASY, desc = "Select Easy or Warp Ice Fill routes.").withDependency { iceFillGroup.value && iceFillSolver.value }
    val blockEtherwarpPackedIce = +BooleanSetting("Block Etherwarp On Packed Ice", false, desc = "Prevent etherwarping onto packed ice inside Ice Fill.").withDependency { iceFillGroup.value }
    val blockBreakingEtherwarps = +BooleanSetting("Block Breaking Etherwarps", false, desc = "Prevent etherwarps that break the Ice Fill route.").withDependency { iceFillGroup.value }
    val resetIceFill = +ActionSetting("Reset Ice Fill", desc = "Clear cached Ice Fill floor solutions.") { IceFillPuzzle.reset() }.withDependency { iceFillGroup.value }

    // --- Blaze group (1 + 17 = 18) ---
    val blazeGroup = +DropdownSetting("Blaze", false, desc = "Higher or Lower (Blaze) puzzle solver settings.")
    val blazeSolver = +BooleanSetting("Blaze Solver", true, desc = "Highlight the shooting order for Blazes.").withDependency { blazeGroup.value }
    val blazeNextLine = +BooleanSetting("Next Line", true, desc = "Draw a line between the 1st and 2nd Blaze.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeLine = +BooleanSetting("Line", true, desc = "Draw lines connecting the remaining Blaze order.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeLinesWidth = +NumberSetting("Lines Width", 2.5f, 0.5f..6.0f, 0.25f, desc = "Line thickness for Blaze highlights and chains.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeStyle = +SelectorSetting("Blaze Style", BoxStyle.FILLED_OUTLINE, desc = "Render style for Blaze bounding boxes.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeFirstColor = +ColorSetting("First Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the next Blaze to shoot.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeSecondColor = +ColorSetting("Second Color", Colors.MINECRAFT_YELLOW, true, desc = "Color for the 2nd Blaze to shoot.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeThirdColor = +ColorSetting("Third Color", Colors.ORANGE, true, desc = "Color for the 3rd Blaze to shoot.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeOtherColor = +ColorSetting("Other Color", Colors.MINECRAFT_RED.withAlpha(0.6f), true, desc = "Color for remaining Blazes.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeStandingSpot = +BooleanSetting("Standing Spot", false, desc = "Highlight the central standing spot in the Blaze room.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeStandingSpotColor = +ColorSetting("Standing Spot Color", Colors.MINECRAFT_AQUA.withAlpha(0.5f), true, desc = "Color for the Blaze standing spot.").withDependency { blazeGroup.value && blazeSolver.value && blazeStandingSpot.value }
    val blazeSendComplete = +BooleanSetting("Send Complete", false, desc = "Announce in party chat when Blaze is completed.").withDependency { blazeGroup.value && blazeSolver.value }
    val hideBlazes = +BooleanSetting("Hide Blazes", false, desc = "Hide non-target Blaze armor stands.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeTracer = +BooleanSetting("Blaze Tracer", true, desc = "Draw a tracer line to the next Blaze.").withDependency { blazeGroup.value && blazeSolver.value }
    val blazeTracerColor = +ColorSetting("Blaze Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Color for the Blaze tracer line.").withDependency { blazeGroup.value && blazeSolver.value && blazeTracer.value }
    val blazeBlockWrongShots = +BooleanSetting("Block Wrong Shots", false, desc = "Block attacks aimed at the wrong Blaze.").withDependency { blazeGroup.value && blazeSolver.value }
    val resetBlaze = +ActionSetting("Reset Blaze", desc = "Reset Blaze solver state.") { BlazePuzzle.reset() }.withDependency { blazeGroup.value }

    // --- Creeper Beams group (1 + 7 + 1 + 6 + 1 = 16) ---
    val beamsGroup = +DropdownSetting("Creeper Beams", false, desc = "Creeper Beams puzzle solver settings.")
    val beamsSolver = +BooleanSetting("Creeper Beams Solver", true, desc = "Highlight matching sea lantern pairs in Creeper Beams.").withDependency { beamsGroup.value }
    val beamsStyle = +SelectorSetting("Beams Style", BoxStyle.FILLED_OUTLINE, desc = "Render style for Creeper Beams lantern highlights.").withDependency { beamsGroup.value && beamsSolver.value }
    val beamsTracer = +BooleanSetting("Beams Tracer", true, desc = "Draw lines between paired lanterns.").withDependency { beamsGroup.value && beamsSolver.value }
    val beamsColorAlpha = +NumberSetting("Color Alpha", 0.65f, 0.1f..1.0f, 0.05f, desc = "Opacity for Creeper Beams pair highlights.").withDependency { beamsGroup.value && beamsSolver.value }
    val nextLanternTracer = +BooleanSetting("Next Lantern Tracer", true, desc = "Draw a tracer to the nearest unsolved lantern.").withDependency { beamsGroup.value && beamsSolver.value }
    val nextLanternTracerColor = +ColorSetting("Next Lantern Tracer Color", Colors.MINECRAFT_AQUA, true, desc = "Color for the next lantern tracer.").withDependency { beamsGroup.value && beamsSolver.value && nextLanternTracer.value }
    val beamsBlockWrongHits = +BooleanSetting("Beams Block Wrong Hits", false, desc = "Block clicks on sea lanterns that are not in the active solution.").withDependency { beamsGroup.value && beamsSolver.value }
    val beamsTuningGroup = +DropdownSetting("Beams Tuning", false, desc = "Advanced pair scoring and hit tolerance tuning.").withDependency { beamsGroup.value }
    val spreadSds = +NumberSetting("Spread SDs", 2.0, 0.5..5.0, 0.25, desc = "Standard deviation multiplier for pair line spread.").withDependency { beamsGroup.value && beamsTuningGroup.value }
    val spreadLines = +BooleanSetting("Spread Lines", true, desc = "Scale beam line widths slightly by spread setting.").withDependency { beamsGroup.value && beamsTuningGroup.value }
    val punchSlack = +NumberSetting("Punch Slack", 0.75, 0.0..2.5, 0.05, desc = "Allowed distance tolerance around target lanterns.").withDependency { beamsGroup.value && beamsTuningGroup.value }
    val arrowWindow = +NumberSetting("Arrow Window", 6, 1..20, 1, desc = "Tick window for associating arrow hits with lantern links.").withDependency { beamsGroup.value && beamsTuningGroup.value }
    val teammateReach = +NumberSetting("Teammate Reach", 5.5, 2.0..12.0, 0.5, desc = "Reach radius assumed for teammate lantern attributions.").withDependency { beamsGroup.value && beamsTuningGroup.value }
    val maxPairRisk = +NumberSetting("Max Pair Risk", 0.02, 0.0..0.5, 0.005, desc = "Maximum historical wrong probability allowed when picking pairs.").withDependency { beamsGroup.value && beamsTuningGroup.value }
    val resetBeams = +ActionSetting("Reset Beams", desc = "Reset Creeper Beams solver state.") { CreeperBeamsPuzzle.reset() }.withDependency { beamsGroup.value }

    // --- Ice Path group (1 + 4 = 5) ---
    val icePathGroup = +DropdownSetting("Ice Path", false, desc = "Ice Path (Silverfish) puzzle solver settings.")
    val icePathBlockWrongHits = +BooleanSetting("Ice Path Block Wrong Hits", false, desc = "Block silverfish hits that would push it off-route.").withDependency { icePathGroup.value }
    val icePathRoute = +BooleanSetting("Route", true, desc = "Draw the calculated sliding route for the silverfish.").withDependency { icePathGroup.value }
    val icePathRouteColor = +ColorSetting("Route Color", Colors.MINECRAFT_AQUA, true, desc = "Color for the planned Ice Path route.").withDependency { icePathGroup.value && icePathRoute.value }
    val icePathNextColor = +ColorSetting("Next Color", Colors.MINECRAFT_GREEN, true, desc = "Highlight color for the next stop tile.").withDependency { icePathGroup.value }

    // --- Three Weirdos group (1 + 8 = 9) ---
    val weirdosGroup = +DropdownSetting("Three Weirdos", false, desc = "Three Weirdos puzzle solver settings.")
    val weirdosSolver = +BooleanSetting("Three Weirdos Solver", true, desc = "Identify and highlight the correct chest in Three Weirdos.").withDependency { weirdosGroup.value }
    val weirdosCorrectColor = +ColorSetting("Correct Color", Colors.MINECRAFT_GREEN, true, desc = "Highlight color for the correct chest.").withDependency { weirdosGroup.value && weirdosSolver.value }
    val weirdosWrongColor = +ColorSetting("Wrong Color", Colors.MINECRAFT_RED.withAlpha(0.5f), true, desc = "Highlight color for wrong chests.").withDependency { weirdosGroup.value && weirdosSolver.value }
    val weirdosStyle = +SelectorSetting("Weirdos Style", BoxStyle.FILLED_OUTLINE, desc = "Render style for Three Weirdos chest highlights.").withDependency { weirdosGroup.value && weirdosSolver.value }
    val weirdosTracer = +BooleanSetting("Weirdos Tracer", true, desc = "Draw a tracer line to the correct chest.").withDependency { weirdosGroup.value && weirdosSolver.value }
    val weirdosTracerColor = +ColorSetting("Weirdos Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Tracer color for Three Weirdos.").withDependency { weirdosGroup.value && weirdosSolver.value && weirdosTracer.value }
    val weirdosBlockWrongClicks = +BooleanSetting("Weirdos Block Wrong Clicks", false, desc = "Prevent opening wrong Three Weirdos chests.").withDependency { weirdosGroup.value && weirdosSolver.value }
    val resetWeirdos = +ActionSetting("Reset Weirdos", desc = "Reset Three Weirdos solver state.") { ThreeWeirdosPuzzle.reset() }.withDependency { weirdosGroup.value }

    // --- Quiz group (1 + 8 = 9) ---
    val quizGroup = +DropdownSetting("Quiz", false, desc = "Trivia (Quiz) puzzle solver settings.")
    val quizSolver = +BooleanSetting("Quiz Solver", true, desc = "Highlight the correct trivia answer block.").withDependency { quizGroup.value }
    val quizColor = +ColorSetting("Quiz Color", Colors.MINECRAFT_GREEN, true, desc = "Highlight color for the correct Quiz answer.").withDependency { quizGroup.value && quizSolver.value }
    val quizDepth = +BooleanSetting("Depth", false, desc = "Enable depth testing on the Quiz highlight box.").withDependency { quizGroup.value && quizSolver.value }
    val quizTracer = +BooleanSetting("Quiz Tracer", true, desc = "Draw a tracer line to the correct Quiz answer.").withDependency { quizGroup.value && quizSolver.value }
    val quizTracerColor = +ColorSetting("Quiz Tracer Color", Colors.MINECRAFT_GREEN, true, desc = "Tracer color for Quiz.").withDependency { quizGroup.value && quizSolver.value && quizTracer.value }
    val quizBlockWrongClicks = +BooleanSetting("Quiz Block Wrong Clicks", false, desc = "Prevent clicking wrong Quiz answer blocks.").withDependency { quizGroup.value && quizSolver.value }
    val quizSplits = +BooleanSetting("Quiz Splits", false, desc = "Report per-question solve times in chat.").withDependency { quizGroup.value && quizSolver.value }
    val resetQuiz = +ActionSetting("Reset Quiz", desc = "Reset Quiz solver state.") { QuizPuzzle.reset() }.withDependency { quizGroup.value }

    // --- Boulder group (1 + 4 = 5) ---
    val boulderGroup = +DropdownSetting("Boulder", false, desc = "Boulder puzzle solver settings.")
    val boulderSolver = +BooleanSetting("Boulder Solver", true, desc = "Highlight button clicks that solve the Boulder puzzle.").withDependency { boulderGroup.value }
    val showAllBoulderClicks = +BooleanSetting("Show All Boulder Clicks", false, desc = "Show all remaining clicks instead of only the next one.").withDependency { boulderGroup.value && boulderSolver.value }
    val boulderStyle = +SelectorSetting("Boulder Style", BoxStyle.FILLED_OUTLINE, desc = "Render style for Boulder click highlights.").withDependency { boulderGroup.value && boulderSolver.value }
    val boulderColor = +ColorSetting("Boulder Color", Colors.MINECRAFT_GREEN, true, desc = "Highlight color for Boulder clicks.").withDependency { boulderGroup.value && boulderSolver.value }

    // --- Global (3) ---
    val puzzleTimers = +BooleanSetting("Puzzle Timers", false, desc = "Print puzzle solve durations when completed.")
    val draft = +BooleanSetting("Draft", false, desc = "Remind you to use Architect's First Draft on a failed puzzle.")
    val draftMode = +SelectorSetting("Draft Mode", DraftMode.CHAT, desc = "How the Architect's First Draft reminder is sent.").withDependency { draft.value }

    val timerTracker = PuzzleTimerTracker()
    private var lastRouteMode: IceFillRouteMode = iceFillRoutes.value

    private fun beamsTuning(): CreeperBeamsPuzzle.Tuning = CreeperBeamsPuzzle.Tuning(
        spreadSds = spreadSds.value,
        spreadLines = spreadLines.value,
        punchSlack = punchSlack.value,
        arrowWindow = arrowWindow.value,
        teammateReach = teammateReach.value,
        maxPairRisk = maxPairRisk.value,
    )

    init {
        on<LevelEvent.Load> { resetAll() }
        on<RoomEnterEvent> {
            val name = room?.name ?: RoomFrame.currentRoom()?.kind?.name ?: return@on
            if (puzzleTimers.value) timerTracker.enter(name)
        }
        on<TickEvent.End> {
            if (!enabled || !Core.inDungeon) return@on
            RoomFrame.currentRoom()?.kind?.name?.let { name ->
                if (puzzleTimers.value) timerTracker.enter(name)
            }
            if (tpMazeSolver.value) TpMazePuzzle.onTick(mc)
            if (iceFillSolver.value) {
                val mode = iceFillRoutes.value
                if (mode != lastRouteMode) {
                    lastRouteMode = mode
                    IceFillPuzzle.rebuild(mc, mode)
                } else {
                    IceFillPuzzle.onTick(mc, mode)
                }
            }
            if (blazeSolver.value) BlazePuzzle.onTick(mc, blazeSendComplete.value)
            if (beamsSolver.value) CreeperBeamsPuzzle.onTick(mc, beamsTuning())
            if (icePathRoute.value || icePathBlockWrongHits.value) IcePathPuzzle.onTick(mc)
            if (weirdosSolver.value) ThreeWeirdosPuzzle.onTick(mc)
            if (boulderSolver.value) BoulderPuzzle.onTick(mc)
        }
        onReceive<ClientboundPlayerPositionPacket> {
            if (enabled && Core.inDungeon && tpMazeSolver.value) TpMazePuzzle.onTeleportPacket(this)
        }
        onReceive<ClientboundSoundPacket> {
            if (enabled && Core.inDungeon && beamsSolver.value) CreeperBeamsPuzzle.onSound(this)
        }
        on<MessageEvent> {
            if (!enabled || !Core.inDungeon || overlay) return@on
            val clean = TextPlain.strip(text)
            if (weirdosSolver.value) ThreeWeirdosPuzzle.onChat(clean, mc)
            if (quizSolver.value) QuizPuzzle.onChat(clean, quizSplits.value)
            if (draft.value && isHypixelPuzzleFailLine(clean)) {
                DraftReminder.onPuzzleFailed(true, draftMode.value, RoomFrame.currentRoom()?.kind?.name ?: "Puzzle")
            }
        }
        on<BlockInteractEvent> {
            if (!enabled || !Core.inDungeon) return@on
            if (blocksBlockInteract(pos)) {
                cancel()
                return@on
            }
            if (boulderSolver.value) BoulderPuzzle.onBlockClick(pos)
        }
        on<EntityInteractEvent> {
            if (!enabled || !Core.inDungeon) return@on
            if (blazeSolver.value && blazeBlockWrongShots.value && BlazePuzzle.blocksWrongShot(mc)) {
                cancel()
                return@on
            }
            val playerPos = mc.player?.blockPosition() ?: return@on
            if (icePathBlockWrongHits.value && IcePathPuzzle.blocksWrongHit(entity, playerPos)) {
                cancel()
            }
        }
        on<RenderExtractEvent> {
            if (!enabled || !Core.inDungeon) return@on
            renderAll(context)
        }
    }

    fun renderAll(ctx: WorldRender.Context) {
        if (tpMazeSolver.value) {
            TpMazePuzzle.render(
                ctx,
                tpMazeColorOne.value,
                tpMazeColorMultiple.value,
                tpMazeColorVisited.value,
                tpMazeTracer.value,
                tpMazeTracerColor.value,
            )
        }
        if (iceFillSolver.value) {
            IceFillPuzzle.render(ctx, iceFillColor.value)
        }
        if (blazeSolver.value) {
            BlazePuzzle.render(
                ctx,
                blazeNextLine.value,
                blazeLine.value,
                blazeLinesWidth.value,
                blazeStyle.value,
                blazeFirstColor.value,
                blazeSecondColor.value,
                blazeThirdColor.value,
                blazeOtherColor.value,
                blazeStandingSpot.value,
                blazeStandingSpotColor.value,
                blazeTracer.value,
                blazeTracerColor.value,
            )
        }
        if (beamsSolver.value) {
            CreeperBeamsPuzzle.render(
                ctx,
                beamsStyle.value,
                beamsTracer.value,
                beamsColorAlpha.value,
                nextLanternTracer.value,
                nextLanternTracerColor.value,
                beamsTuning(),
            )
        }
        if (icePathRoute.value) {
            IcePathPuzzle.render(ctx, icePathRoute.value, icePathRouteColor.value, icePathNextColor.value)
        }
        if (weirdosSolver.value) {
            ThreeWeirdosPuzzle.render(
                ctx,
                weirdosCorrectColor.value,
                weirdosWrongColor.value,
                weirdosStyle.value,
                weirdosTracer.value,
                weirdosTracerColor.value,
            )
        }
        if (quizSolver.value) {
            QuizPuzzle.render(ctx, quizColor.value, quizDepth.value, quizTracer.value, quizTracerColor.value)
        }
        if (boulderSolver.value) {
            BoulderPuzzle.render(ctx, showAllBoulderClicks.value, boulderStyle.value, boulderColor.value)
        }
    }

    fun shouldHideBlaze(entity: Entity): Boolean =
        enabled && blazeSolver.value && hideBlazes.value && BlazePuzzle.shouldHideBlaze(entity)

    fun blocksEtherwarp(): Boolean =
        enabled && IceFillPuzzle.blocksEtherwarp(mc, blockEtherwarpPackedIce.value, blockBreakingEtherwarps.value)

    fun blocksBlockInteract(pos: BlockPos): Boolean {
        if (beamsSolver.value && beamsBlockWrongHits.value && CreeperBeamsPuzzle.blocksWrongPos(mc, pos, beamsTuning())) return true
        if (weirdosSolver.value && weirdosBlockWrongClicks.value && ThreeWeirdosPuzzle.blocksWrongClick(pos)) return true
        if (quizSolver.value && quizBlockWrongClicks.value && QuizPuzzle.blocksWrongClick(pos)) return true
        return false
    }

    fun blocksDig(pos: BlockPos): Boolean {
        if (!enabled || !Core.inDungeon) return false
        return beamsSolver.value && beamsBlockWrongHits.value && CreeperBeamsPuzzle.blocksWrongPos(mc, pos, beamsTuning())
    }

    private fun isHeldShortbow(): Pair<Boolean, Boolean> {
        val stack = mc.player?.mainHandItem ?: return false to false
        if (stack.isEmpty) return false to false
        val id = stack.itemId.uppercase()
        val isTerm = id == "TERMINATOR"
        if (isTerm || id == "JUJU_SHORTBOW" || id == "ITEM_SPIRIT_BOW" || id == "SPIRIT_SHORTBOW" ||
            id == "MOSQUITO_BOW" || id == "ARTISANAL_SHORTBOW" || id == "DRAGON_SHORTBOW"
        ) {
            return true to isTerm
        }
        if (stack.`is`(net.minecraft.world.item.Items.BOW)) {
            val hasShortbow = stack.loreString.any { it.contains("Shortbow", ignoreCase = true) }
            if (hasShortbow) return true to false
        }
        return false to false
    }

    fun blocksArrowUse(): Boolean {
        if (!enabled || !Core.inDungeon) return false
        if (blazeSolver.value && blazeBlockWrongShots.value && BlazePuzzle.isInRoom()) {
            val (shortbow, isTerm) = isHeldShortbow()
            if (shortbow && BlazePuzzle.blocksArrowShot(mc, speed = 3.0, tripleShot = isTerm)) return true
        }
        return false
    }

    fun blocksArrowAttack(): Boolean {
        if (!enabled || !Core.inDungeon) return false
        if (blazeSolver.value && blazeBlockWrongShots.value && BlazePuzzle.isInRoom()) {
            if (BlazePuzzle.blocksWrongShot(mc)) return true
            val (shortbow, isTerm) = isHeldShortbow()
            if (shortbow && BlazePuzzle.blocksArrowShot(mc, speed = 3.0, tripleShot = isTerm)) return true
        }
        if (icePathBlockWrongHits.value && IcePathPuzzle.isInRoom()) {
            val hit = mc.hitResult as? net.minecraft.world.phys.EntityHitResult
            val playerPos = mc.player?.blockPosition()
            if (hit != null && playerPos != null && IcePathPuzzle.blocksWrongHit(hit.entity, playerPos)) return true
        }
        if (beamsSolver.value && beamsBlockWrongHits.value && CreeperBeamsPuzzle.blocksWrongHit(mc, beamsTuning())) {
            return true
        }
        return false
    }

    fun blocksArrowRelease(): Boolean {
        if (!enabled || !Core.inDungeon) return false
        if (blazeSolver.value && blazeBlockWrongShots.value && BlazePuzzle.isInRoom()) {
            val player = mc.player ?: return false
            val stack = player.useItem
            if (stack.`is`(net.minecraft.world.item.Items.BOW)) {
                val power = net.minecraft.world.item.BowItem.getPowerForTime(player.ticksUsingItem)
                val speed = (power * 3.0).coerceAtLeast(0.3)
                if (BlazePuzzle.blocksArrowShot(mc, speed = speed, tripleShot = false)) return true
            }
        }
        return false
    }

    internal fun isHypixelPuzzleFailLine(clean: String): Boolean {
        val trimmed = clean.trim()
        if (trimmed.startsWith("[EC]", ignoreCase = true) || trimmed.startsWith("[ADM", ignoreCase = true)) return false
        return trimmed.startsWith("PUZZLE FAIL!", ignoreCase = true)
    }

    fun onPuzzleComplete(name: String) {
        timerTracker.complete(name, puzzleTimers.value)
        when (name.trim().lowercase()) {
            "teleport maze", "tp maze" -> TpMazePuzzle.markCompleted()
            "ice fill" -> IceFillPuzzle.markCompleted()
            "creeper beams" -> CreeperBeamsPuzzle.markCompleted()
            "ice path" -> IcePathPuzzle.markCompleted()
            "three weirdos" -> ThreeWeirdosPuzzle.markCompleted()
            "quiz" -> QuizPuzzle.markCompleted()
            "boulder" -> BoulderPuzzle.markCompleted()
        }
    }

    fun resetAll() {
        timerTracker.reset()
        TpMazePuzzle.reset()
        IceFillPuzzle.reset()
        BlazePuzzle.reset()
        CreeperBeamsPuzzle.reset()
        IcePathPuzzle.reset()
        ThreeWeirdosPuzzle.reset()
        QuizPuzzle.reset()
        BoulderPuzzle.reset()
    }
}
