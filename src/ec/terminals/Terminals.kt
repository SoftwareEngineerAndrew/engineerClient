package com.engineerclient.terminals

import com.mojang.blaze3d.platform.InputConstants
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.*
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.Color.Companion.darker
import adm.ec.utils.Color.Companion.withAlpha
import adm.ec.utils.Colors
import adm.ec.utils.PersonalBest
import adm.ec.utils.createSoundSettings
import net.minecraft.world.inventory.Slot

// Visual style credit: Custom terminal GUI styles inspired by Odin by odtheking (github.com/odtheking/Odin), NoammAddons by Noamm9 (github.com/Noamm9/NoammAddons), and Soshimee Addons by soshimee (github.com/soshimee/soshimeeaddons). Clean-room implementation.
object Terminals : Module(
    name = "Terminal GUIs",
    key = null,
    category = Category.custom("Engineer Client", 860, 10),
    description = "Floor 7 terminal GUIs: solver, research-backed speed aids, terminal open guard, sounds, and simulator.",
    toggled = true,
) {
    private val solverDrop by DropdownSetting("Solver", true, desc = "The terminal solver.")
    val solver by BooleanSetting("Enable Solver", true, desc = "Shows what to click and only lets the right clicks through.").withDependency { solverDrop }
    val style by SelectorSetting("Solver Style", Style.CUSTOM, desc = "Odin, Noamm and Soshimee draw their own grid; Vanilla marks the slots in the normal window.").withDependency { solverDrop }
    val customSize by NumberSetting("Custom Size", 2f, 1.0..4.0, 0.1, desc = "Size of the custom grid.").withDependency { solverDrop && style == Style.CUSTOM }
    val melodySize by NumberSetting("Melody Size", 1.5f, 1.0..4.0, 0.1, desc = "Size of the custom melody grid.").withDependency { solverDrop && style == Style.CUSTOM }
    val gap by NumberSetting("Slot Gap", 2, 0..8, 1, desc = "Gap between custom grid slots.").withDependency { solverDrop && style == Style.CUSTOM }
    val roundness by NumberSetting("Roundness", 4f, 0.0..12.0, 1.0, desc = "Corner roundness of the custom grid.").withDependency { solverDrop && style == Style.CUSTOM }
    val noammScale by NumberSetting("Noamm Scale", 1f, 0.1..2.0, 0.01, desc = "Size of the Noamm grid.").withDependency { solverDrop && style == Style.NOAMM }
    val noammGap by NumberSetting("Noamm Slot Gap", 0f, 0.0..8.0, 0.5, desc = "Gap between Noamm grid slots.").withDependency { solverDrop && style == Style.NOAMM }
    val noammPadding by NumberSetting("Noamm Padding", 2f, 0.0..12.0, 0.5, desc = "Space around the Noamm grid.").withDependency { solverDrop && style == Style.NOAMM }
    val noammSlots by SelectorSetting("Noamm Slot Style", NoammSlot.RECT, desc = "How Noamm draws each slot.").withDependency { solverDrop && style == Style.NOAMM }
    val noammBorder by ColorSetting("Noamm Border", Colors.WHITE, true, desc = "Border around the Noamm grid.").withDependency { solverDrop && style == Style.NOAMM }
    val noammTitle by ColorSetting("Noamm Title", Colors.WHITE, true, desc = "The terminal's name above the Noamm grid.").withDependency { solverDrop && style == Style.NOAMM }
    val soshimeeScale by NumberSetting("Soshimee Scale", 1f, 0.5..4.0, 0.1, desc = "Size of the Soshimee grid.").withDependency { solverDrop && style == Style.SOSHIMEE }
    val soshimeeTitle by BooleanSetting("Soshimee Title", true, desc = "The terminal's name above the Soshimee grid.").withDependency { solverDrop && style == Style.SOSHIMEE }
    val vanillaScale by NumberSetting("Vanilla Scale", 3, 1..6, 1, desc = "GUI scale while a terminal is open (6 is auto).").withDependency { solverDrop && style == Style.VANILLA }
    val hideItems by BooleanSetting("Hide Items", true, desc = "Vanilla: only the slots to click are drawn.").withDependency { solverDrop && style == Style.VANILLA }
    val rubixMode by SelectorSetting("Rubix Mode", RubixMode.FEWEST_CLICKS, desc = "Fewest Clicks and Least Movement mix in right clicks (on high ping, Left Clicks Only avoids waiting on right-click confirmations); Least Movement marks the next pane on the fastest mouse path.").withDependency { solverDrop }
    val panesSolver by BooleanSetting("Panes Solver", true, desc = "Solves Correct all the panes terminals.").withDependency { solverDrop && solver }
    val rubixSolver by BooleanSetting("Rubix Solver", true, desc = "Solves Change all to same color terminals.").withDependency { solverDrop && solver }
    val numbersSolver by BooleanSetting("Numbers Solver", true, desc = "Solves Click in order terminals.").withDependency { solverDrop && solver }
    val startsWithSolver by BooleanSetting("Starts With Solver", true, desc = "Solves What starts with terminals.").withDependency { solverDrop && solver }
    val selectSolver by BooleanSetting("Select All Solver", true, desc = "Solves Select all the items terminals.").withDependency { solverDrop && solver }
    val melodySolver by BooleanSetting("Melody Solver", true, desc = "Solves melody too.").withDependency { solverDrop }
    val melodySkip by BooleanSetting("Melody Skip", false, desc = "After a row's click, lets you click the next row's button before it lights up, betting on the same column; wrong costs 1s.").withDependency { solverDrop && melodySolver }
    val melodyPingAdjust by BooleanSetting("Ping-Adjusted Melody Timing", true, desc = "Shifts the Melody approach bar and metronome ding earlier by your live ping, adapting to server TPS, so your manual clicks land on time at Hypixel.").withDependency { solverDrop && melodySolver }
    val numberText by BooleanSetting("Number Text", true, desc = "Numbers: each pane's number on it.").withDependency { solverDrop }
    private val hideNumbers by BooleanSetting("Hide Numbers' Numbers", false, desc = "Numbers: hides the 1-10, leaving only the order colours (/termsim too).").withDependency { solverDrop }
    private val numbersShown by NumberSetting("Show Next Numbers", 0, 0..10, 1, desc = "The next this many panes still show their number (0: none).").withDependency { solverDrop && hideNumbers }
    val eRightClick by BooleanSetting("E as Right Click", false, desc = "E right clicks instead of Ctrl + Q; E does nothing else in a terminal.").withDependency { solverDrop }
    val oneClickPerPress by BooleanSetting("One Click Per Press", true, desc = "Holding Q (or E) is one click, not one per repeat.").withDependency { solverDrop }
    private val firstClickOn by BooleanSetting("First Click Delay", false, desc = "No click goes out until this many server ticks after a terminal opens, then at most one per tick.").withDependency { solverDrop }
    private val firstClickTicks by NumberSetting("Delay", 4, 1..20, 1, desc = "Server ticks after a terminal opens before the first click goes out.", unit = "t").withDependency { solverDrop && firstClickOn }
    val queueEarly by BooleanSetting("Queue Early Clicks", true, desc = "Early clicks wait in line and go out one per tick instead of being dropped. Melody clicks are always dropped.").withDependency { solverDrop && firstClickOn }
    val queueRandom by NumberSetting("Random Delay", 30, 0..45, 1, desc = "Each queued click goes out a random 0 to this many ms after its tick.", unit = "ms").withDependency { solverDrop && firstClickOn && queueEarly }
    val firstClickDelay get() = if (firstClickOn) firstClickTicks else 0
    val clickLimit by BooleanSetting("Click Limit", true, desc = "Hypixel takes 5 terminal clicks per 10 server ticks; one it would drop isn't sent.").withDependency { solverDrop }
    val doneWaitingOverlay by BooleanSetting(
        "Done Waiting Overlay",
        true,
        desc = "Dims the grid with a \"Done — waiting on server...\" banner after your last click while waiting for Hypixel to close the terminal.",
    ).withDependency { solverDrop }
    val doneWaitingMelodyRounds by BooleanSetting(
        "Melody Early Rounds",
        false,
        desc = "Also shows the waiting overlay after clicking Melody rows 1 and 2 while waiting for Hypixel to advance to the next row.",
    ).withDependency { solverDrop && doneWaitingOverlay }
    val instantGui by BooleanSetting("Open GUI Instantly", false, desc = "A blank screen as soon as you click a terminal; the slots fill in as Hypixel sends them.").withDependency { solverDrop }
    val instantHoldKeys by BooleanSetting("Hold Keys Until Server Opens", false, desc = "Off: the blank screen lets go of your keys the moment you click, so you stop walking about one ping sooner than you would without this feature. On: keys you hold keep working until Hypixel's real window opens, exactly like vanilla, so your movement is not changed by the early screen.").withDependency { solverDrop && instantGui }
    val instantClickBuffer by BooleanSetting("First-Click Safety Buffer", true, desc = "Shows slots immediately as they load, but holds the very first click for 50–70ms after Hypixel's window opens so an accidental click right as the GUI pops up never looks like a bot.").withDependency { solverDrop && instantGui }
    val instantStyle by SelectorSetting("Style", InstantGui.Size.SELECT, desc = "Which terminal's size the blank screen takes.").withDependency { solverDrop && instantGui }
    private val instantOffS1 by StringSetting("Off in S1", "", 16, desc = "Section 1 terminals it skips, like 2 or 1,3.", placeholder = "none").withDependency { solverDrop && instantGui }
    private val instantOffS2 by StringSetting("Off in S2", "", 16, desc = "Section 2 terminals it skips, like 2 or 1,3.", placeholder = "none").withDependency { solverDrop && instantGui }
    private val instantOffS3 by StringSetting("Off in S3", "", 16, desc = "Section 3 terminals it skips, like 2 or 1,3.", placeholder = "none").withDependency { solverDrop && instantGui }
    private val instantOffS4 by StringSetting("Off in S4", "", 16, desc = "Section 4 terminals it skips, like 2 or 1,3.", placeholder = "none").withDependency { solverDrop && instantGui }

    private val colorsDrop by DropdownSetting("Solver Colors", false, desc = "Solver colors.").withDependency { solverDrop }
    private fun colors() = solverDrop && colorsDrop
    val backgroundColor by ColorSetting("Background", Colors.gray26.withAlpha(0.5f), true, desc = "Behind the grid.").withDependency { colors() }
    val panesColor by ColorSetting("Panes", Colors.MINECRAFT_GREEN, true, desc = "Correct all the panes.").withDependency { colors() }
    val selectColor by ColorSetting("Select", Colors.MINECRAFT_GREEN, true, desc = "Select all the items.").withDependency { colors() }
    val startsWithColor by ColorSetting("Starts With", Colors.MINECRAFT_GREEN, true, desc = "What starts with.").withDependency { colors() }
    val rubixText by ColorSetting("Rubix Text", Colors.WHITE, true, desc = "Rubix click counts.").withDependency { colors() }
    val rubix1 by ColorSetting("Rubix 1", Colors.MINECRAFT_GREEN, true, desc = "One left click.").withDependency { colors() }
    val rubix2 by ColorSetting("Rubix 2", Colors.MINECRAFT_GREEN.darker(0.5f), true, desc = "Two left clicks.").withDependency { colors() }
    val rubixMinus1 by ColorSetting("Rubix -1", Colors.MINECRAFT_DARK_RED, true, desc = "One right click.").withDependency { colors() }
    val rubixMinus2 by ColorSetting("Rubix -2", Colors.MINECRAFT_DARK_RED.darker(0.5f), true, desc = "Two right clicks.").withDependency { colors() }
    val numbersText by ColorSetting("Numbers Text", Colors.WHITE, true, desc = "Numbers' numbers.").withDependency { colors() }
    val numbers1 by ColorSetting("Numbers 1", Colors.MINECRAFT_GREEN, true, desc = "The next pane.").withDependency { colors() }
    val numbers2 by ColorSetting("Numbers 2", Colors.MINECRAFT_GREEN.darker(0.5f), true, desc = "The one after.").withDependency { colors() }
    val numbers3 by ColorSetting("Numbers 3", Colors.MINECRAFT_GREEN.darker(0.5f).darker(0.5f), true, desc = "Third.").withDependency { colors() }
    val numbers4 by ColorSetting("Numbers 4", Colors.MINECRAFT_GREEN.darker(0.5f).darker(0.5f).darker(0.5f), true, desc = "Fourth.").withDependency { colors() }
    val melodyColumn by ColorSetting("Melody Column", Colors.MINECRAFT_DARK_PURPLE, true, desc = "The marks above and below the column to click in.").withDependency { colors() }
    val melodyPointer by ColorSetting("Melody Pointer", Colors.MINECRAFT_GREEN, true, desc = "The moving pane, and the button when it lines up.").withDependency { colors() }
    val melodyBackground by ColorSetting("Melody Background", Colors.gray38, true, desc = "The lanes and the buttons.").withDependency { colors() }
    val melodyWrong by ColorSetting("Melody Wrong Button", Colors.MINECRAFT_RED, true, desc = "Noamm and Soshimee: the buttons not to press.").withDependency { colors() }
    val melodyFirstBackground by ColorSetting("Melody First Click Background", Colors.gray38, true, desc = "The lanes and the buttons while row 1 slot 1 can be clicked.").withDependency { colors() }

    private val researchDrop by DropdownSetting(
        "Research-Backed Speed Aids",
        false,
        desc = "Optional visual and sound aids based on human vision, hearing, and motor-control research (Fitts's Law, Hick-Hyman Law, saccadic lookahead, and auditory reaction time). Every toggle starts OFF and works in both real F7/M7 terminals and /termsim so you can test what makes you faster.",
    )
    val researchPathLines by BooleanSetting(
        "Next-Target Path Lines",
        false,
        desc = "Draws thin guide lines linking your next clicks (1→2→3 in Numbers; in Panes, Select All, Starts With, and Rubix, the fastest order over every target in the window by Fitts's Law, kept until you click off it). Why: your eyes jump to the next target before your hand finishes clicking—a path line removes the pause spent hunting for the next square. Works in /termsim.",
    ).withDependency { researchDrop }
    val pathLineColor by ColorSetting("Next Line Color", Colors.WHITE.withAlpha(0.9f), true, desc = "The line from this click to the next.").withDependency { researchDrop && researchPathLines }
    val pathLineColor2 by ColorSetting("Second Line Color", Colors.WHITE.withAlpha(0.47f), true, desc = "The line from the next click to the one after.").withDependency { researchDrop && researchPathLines }
    val pathLineWidth by NumberSetting("Path Line Thickness", 1.8f, 0.5..5.0, 0.1, desc = "Width of the next line; the second is two thirds of it.").withDependency { researchDrop && researchPathLines }
    val researchNextPopOut by BooleanSetting(
        "Highlight Next Target Only",
        false,
        desc = "Keeps the immediate next click bright while dimming later targets (Panes, Select All, Starts With, and Rubix). Why: picking between many equally bright squares adds a 50–100ms decision delay (Hick-Hyman Law)—making one target pop out turns choice into an instant reflex. Works in /termsim.",
    ).withDependency { researchDrop }
    val popOutNumbers by BooleanSetting("On Numbers", false, desc = "Also in Numbers: the next number stays bright and the rest dim.").withDependency { researchDrop && researchNextPopOut }
    val researchHoverOutline by BooleanSetting(
        "Hover Confirmation Outline",
        false,
        desc = "Draws a crisp border around the clickable slot your cursor is currently inside. Why: peripheral vision confirms 'cursor is on target' 30–50ms faster than tracking the pointer alone, reducing hesitation and edge misclicks (Fitts's Law). Works in /termsim.",
    ).withDependency { researchDrop }
    val hoverOutlineColor by ColorSetting("Hover Outline Color", Colors.WHITE, true, desc = "The border around the hovered slot.").withDependency { researchDrop && researchHoverOutline }
    val researchMelodyMetronome by BooleanSetting(
        "Melody Countdown Metronome",
        false,
        desc = "Plays a rising 2-beat countdown tick right before Melody lines up, synced to its 500ms step rhythm. Why: human hearing reacts ~40ms faster than vision (150ms vs 190ms), and timing a predictable beat cuts error to ~25ms instead of clicking late after seeing green. Works in /termsim.",
    ).withDependency { researchDrop }
    val metronomeVolume by NumberSetting("Metronome Volume", 1f, 0.1..3.0, 0.05f, desc = "Volume of the countdown ticks.").withDependency { researchDrop && researchMelodyMetronome }
    val researchMelodyApproach by BooleanSetting(
        "Melody Button Approach Bar",
        false,
        desc = "Shows a filling bar inside the active Melody button as the moving pane nears the target column, flashing bright on the hit step. Why: lets you keep your eyes locked on the button you are clicking instead of flicking back and forth to the lane. Works in /termsim.",
    ).withDependency { researchDrop }
    val researchContrastNumbers by BooleanSetting(
        "High-Contrast Numbers Colors",
        false,
        desc = "Replaces Numbers' 4 shades of green with distinct high-contrast colors (Bright Yellow → Cyan → Soft Blue → Dim Violet). Why: your brain separates distinct hues and brightnesses in parallel (<50ms), whereas telling shades of green apart requires slower double-checking. Works in /termsim.",
    ).withDependency { researchDrop }
    val threeNumberColors by BooleanSetting("Only 3 Colors", false, desc = "Colors the next three panes instead of four, in three colors further apart.").withDependency { researchDrop && researchContrastNumbers }
    val contrast1 by ColorSetting("Contrast 1", Color(0xFF, 0xFF, 0x33), true, desc = "The next pane.").withDependency { researchDrop && researchContrastNumbers && threeNumberColors }
    val contrast2 by ColorSetting("Contrast 2", Color(0x00, 0xBB, 0x99), true, desc = "The one after.").withDependency { researchDrop && researchContrastNumbers && threeNumberColors }
    val contrast3 by ColorSetting("Contrast 3", Color(0x99, 0x66, 0xFF), true, desc = "Third.").withDependency { researchDrop && researchContrastNumbers && threeNumberColors }
    val researchRisingPitch by BooleanSetting(
        "Rising Progress Click Pitch",
        false,
        desc = "Raises your click pitch step-by-step as you finish a terminal, with a crisp chime when 1 click remains. Why: your ears process pitch changes 30–50ms faster than your eyes count remaining squares, so you can prepare your next movement before the last click lands. Works in /termsim.",
    ).withDependency { researchDrop }
    val risingPitchVolume by NumberSetting("Rising Pitch Volume", 1f, 0.1..3.0, 0.05f, desc = "Volume of the rising clicks and chime.").withDependency { researchDrop && researchRisingPitch }
    val researchBgDim by BooleanSetting(
        "Dim Background Behind Terminal",
        false,
        desc = "Darkens the 3D world behind open terminals. Why: moving dungeon mobs, teammates, and particles behind the grid trigger involuntary peripheral eye reflexes that slow visual search by 50–100ms. Works in /termsim.",
    ).withDependency { researchDrop }
    val researchClickGauge by BooleanSetting(
        "Click-Limit Budget Bar",
        false,
        desc = "Shows a 5-segment bar with a smooth recharge bar and blocked-click cue under the terminal tracking Hypixel's 5 clicks per 500ms server cap. Why: seeing exactly when your next click is ready prevents rhythm-breaking dead clicks on Panes, Select All, and Starts With. Works in /termsim.",
    ).withDependency { researchDrop }

    private val soundsDrop by DropdownSetting("Sounds", false, desc = "Terminal sounds.")
    val sounds by BooleanSetting("Enable Sounds", false, desc = "Replaces terminal sounds.").withDependency { soundsDrop }
    val muteClicks by BooleanSetting("Mute Click Sounds", false, desc = "No sound at all when you click in a terminal.").withDependency { soundsDrop }
    val clickSounds by BooleanSetting("Click Sounds", true, desc = "Your own sound for every correct click.").withDependency { soundsDrop && !muteClicks }
    val clickSound = createSoundSettings("Click Sound", "entity.blaze.hurt") { soundsDrop && clickSounds && !muteClicks }
    val completeSounds by BooleanSetting("Complete Sounds", false, desc = "A sound when you finish a terminal.").withDependency { soundsDrop }
    val completeSound = createSoundSettings("Completion Sound", "entity.experience_orb.pickup") { soundsDrop && completeSounds }
    val melodyAlert by BooleanSetting("Melody Click Alert", false, desc = "A sound while melody's pane lines up: row 1 slot 1, and each row one slot right of the last.").withDependency { soundsDrop }
    val melodyVignette by BooleanSetting("Melody Alert Vignette", true, desc = "The screen's edges glow while the alert plays.").withDependency { soundsDrop && melodyAlert }
    val melodyVignetteColor by ColorSetting("Melody Vignette Color", Colors.MINECRAFT_GREEN.withAlpha(0.55f), true, desc = "The glow's color and strength.").withDependency { soundsDrop && melodyAlert && melodyVignette }
    val melodyRepeat by NumberSetting("Melody Alert Repeat", 2, 1..10, 1, desc = "While it can be clicked, the sound plays again this often.", unit = " ticks").withDependency { soundsDrop && melodyAlert }
    val melodySound = createSoundSettings("Melody Alert Sound", "block.note_block.pling", 3.0f) { soundsDrop && melodyAlert }

    private val termOpenDrop by DropdownSetting("Terminal Open", false, desc = "Plays a sound when your click will open a P3 terminal and optionally blocks repeat clicks until it opens.")
    val termOpen by BooleanSetting("Enable Terminal Open", true, desc = "Detects clicks that will open an active P3 terminal.").withDependency { termOpenDrop }
    val termOpenSoundOn by BooleanSetting("Custom Sound", false, desc = "Plays a customizable sound on the click that will open a P3 terminal (toggle off for no sound).").withDependency { termOpenDrop && termOpen }
    val termOpenSound = createSoundSettings("Terminal Open Sound", "entity.experience_orb.pickup") { termOpenDrop && termOpen && termOpenSoundOn }
    val termOpenBlockClicks by BooleanSetting("Block Repeat Clicks", true, desc = "Blocks additional clicks that would reopen the same terminal until it opens (re-enables after closing it).").withDependency { termOpenDrop && termOpen }
    val termOpenTimeout by NumberSetting("Unlock Timeout", 1500, 400..5000, 100, unit = "ms", desc = "Unlocks automatically if a dropped packet never opens the terminal.").withDependency { termOpenDrop && termOpen && termOpenBlockClicks }

    // Open GUI Instantly set to skip terminal n of section.
    fun instantSkips(section: Int, n: Int): Boolean {
        val list = when (section) { 1 -> instantOffS1; 2 -> instantOffS2; 3 -> instantOffS3; 4 -> instantOffS4; else -> return false }
        return list.split(',', ' ').any { it.trim().removePrefix("T").removePrefix("t").toIntOrNull() == n }
    }

    private val simDrop by DropdownSetting("Simulator", false, desc = "The terminal simulator (/termsim).")
    val simPing by NumberSetting("Simulator Ping", 0, 0..500, 10, desc = "Delay before the simulator answers a click.", unit = "ms").withDependency { simDrop }
    val simCloseOnFinish by BooleanSetting("Close Sim On Finish", true, desc = "Closes the terminal simulator GUI automatically after finishing a terminal.").withDependency { simDrop }
    val hoverTerms by BooleanSetting("Hover Terms", false, desc = "Hovering the slot to click clicks it (simulator only).").withDependency { simDrop }
    val simWorstRng by BooleanSetting("Worst RNG", false, desc = "Simulator only: forces realistic worst-case Hypixel boards (15/15 Panes, 10-click Rubix, zig-zag Numbers, 6 spread Select All, 12 Starts With, and longest Melody back-and-forth).").withDependency { simDrop }
    private val openSim by ActionSetting("Open Simulator", desc = "Opens the simulator.") { TermSimulator.open() }.withDependency { simDrop }
    private val openRandomSim by ActionSetting("Open Random Terminal", desc = "Instantly opens a random enabled terminal.") { TermSimulator.openRandomFromCommand() }.withDependency { simDrop }
    private val simKey by KeybindSetting("Simulator Key", InputConstants.UNKNOWN, "Opens the simulator.").onPress { TermSimulator.open() }.withDependency { simDrop }
    private val simRandomKey by KeybindSetting("Random Simulator Key", InputConstants.UNKNOWN, "Instantly opens a random enabled terminal.").onPress { TermSimulator.openRandomFromCommand() }.withDependency { simDrop }
    private val randomPoolDrop by DropdownSetting("Random Terminal Pool", true, desc = "Choose which terminal types can be rolled by /termsim random.").withDependency { simDrop }
    val simRandomPanes by BooleanSetting("Roll Panes (Correct all the panes)", true, desc = "Allow Correct all the panes! in /termsim random.").withDependency { simDrop && randomPoolDrop }
    val simRandomRubix by BooleanSetting("Roll Rubix (Change all to same color)", true, desc = "Allow Change all to same color! in /termsim random.").withDependency { simDrop && randomPoolDrop }
    val simRandomNumbers by BooleanSetting("Roll Numbers (Click in order)", true, desc = "Allow Click in order! in /termsim random.").withDependency { simDrop && randomPoolDrop }
    val simRandomStartsWith by BooleanSetting("Roll Starts With (What starts with)", true, desc = "Allow What starts with in /termsim random.").withDependency { simDrop && randomPoolDrop }
    val simRandomSelect by BooleanSetting("Roll Select All (Select all items)", true, desc = "Allow Select all the items in /termsim random.").withDependency { simDrop && randomPoolDrop }
    val simRandomMelody by BooleanSetting("Roll Melody (Click the button on time)", true, desc = "Allow Click the button on time! in /termsim random.").withDependency { simDrop && randomPoolDrop }

    val termSimPBs = PersonalBest(this, "TermsimPBs") { TermTimes.format(it) }

    val solverOn get() = enabled && solver

    fun isTypeEnabled(type: TerminalTypes): Boolean = when (type) {
        TerminalTypes.PANES -> panesSolver
        TerminalTypes.RUBIX -> rubixSolver
        TerminalTypes.NUMBERS -> numbersSolver
        TerminalTypes.STARTS_WITH -> startsWithSolver
        TerminalTypes.SELECT -> selectSolver
        TerminalTypes.MELODY -> melodySolver
    }

    fun isRandomRollEnabled(type: TerminalTypes): Boolean = when (type) {
        TerminalTypes.PANES -> simRandomPanes
        TerminalTypes.RUBIX -> simRandomRubix
        TerminalTypes.NUMBERS -> simRandomNumbers
        TerminalTypes.STARTS_WITH -> simRandomStartsWith
        TerminalTypes.SELECT -> simRandomSelect
        TerminalTypes.MELODY -> simRandomMelody
    }
    val soundsOn get() = enabled && sounds
    val mutesClicks get() = enabled && muteClicks
    val termOpenOn get() = enabled && termOpen

    @JvmStatic
    fun hidesTerminalNumbers(): Boolean = enabled && hideNumbers

    // Terminal's own slots only; inventory below keeps stack sizes.
    @JvmStatic
    fun hidesTerminalNumber(slot: Slot): Boolean {
        if (!hidesTerminalNumbers()) return false
        val term = TerminalUtils.currentTerm ?: return false
        return term.type == TerminalTypes.NUMBERS && slot.index < term.type.windowSize && !showsTerminalNumber(slot.index, term.solution)
    }

    @JvmStatic
    // slotIndex among next numbersShown Show Next Numbers clicks.
    fun showsTerminalNumber(slotIndex: Int, solution: List<Int>): Boolean = solution.indexOf(slotIndex) in 0 until numbersShown

    enum class Style(private val label: String) {
        CUSTOM("Odin"), VANILLA("Vanilla"), NOAMM("Noamm"), SOSHIMEE("Soshimee");
        override fun toString() = label
    }

    enum class NoammSlot(private val label: String) {
        RECT("Rect"), BORDERED("Bordered Rect"), BUTTON("Button");
        override fun toString() = label
    }

    enum class RubixMode(private val label: String) {
        FEWEST_CLICKS("Fewest Clicks"), LEFT_CLICKS_ONLY("Left Clicks Only"), LEAST_MOVEMENT("Least Movement"), LEFT_LEAST_MOVEMENT("Left Clicks, Least Movement");
        override fun toString() = label
    }

    // GUI-side subsystems only; section-side (times, status, warnings, party progress) via TerminalSection.install. Terminal Hitboxes stays here: its armour-stand tracking feeds Open GUI Instantly + Terminal Open (outline settings live in Terminal Section).
    fun install() {
        TerminalUtils.install()
        P3Terminals.install()
        TermSolver.install()
        ClickLimit.install()
        TermSounds.install()
        InstantGui.install()
        TermKeys.install()
        TermOpenGuard.install()
    }
}
