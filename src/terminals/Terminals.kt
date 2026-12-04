package com.engineerclient.terminals

import com.engineerclient.party.TermProgress
import com.engineerclient.practice.TerminalHitboxes
import com.mojang.blaze3d.platform.InputConstants
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.Color.Companion.darker
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Colors
import com.adm.utils.PersonalBest
import com.adm.utils.createSoundSettings
import com.adm.utils.modMessage
import net.minecraft.world.inventory.Slot

/** Every P3 terminal feature, one section each; the logic lives in the section objects ([TermSolver], [TermTimes], ...). */
object Terminals : Module(
    name = "Terminals",
    key = null,
    category = Category.custom("Engineer Client", 860, 10),
    description = "Floor 7 terminals: solver, times, party progress, sounds, status, titles, hitboxes and the simulator.",
    toggled = true,
) {
    // ------------------------------------------------------------------ Solver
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
    val rubixMode by SelectorSetting("Rubix Mode", RubixMode.FEWEST_CLICKS, desc = "Fewest Clicks and Least Movement mix in right clicks; Least Movement marks the next pane on the shortest mouse path.").withDependency { solverDrop }
    val melodySolver by BooleanSetting("Melody Solver", true, desc = "Solves melody too.").withDependency { solverDrop }
    val numberText by BooleanSetting("Number Text", true, desc = "Numbers: each pane's number on it.").withDependency { solverDrop }
    private val hideNumbers by BooleanSetting("Hide Numbers' Numbers", false, desc = "Numbers: hides the 1-10, leaving only the order colours (/termsim too).").withDependency { solverDrop }
    private val numbersShown by NumberSetting("Show Next Numbers", 0, 0..10, 1, desc = "The next this many panes still show their number (0: none).").withDependency { solverDrop && hideNumbers }
    val eRightClick by BooleanSetting("E as Right Click", false, desc = "E right clicks instead of Ctrl + Q; E does nothing else in a terminal.").withDependency { solverDrop }
    val oneClickPerPress by BooleanSetting("One Click Per Press", true, desc = "Holding Q (or E) is one click, not one per repeat.").withDependency { solverDrop }
    val clickLimit by BooleanSetting("Click Limit", true, desc = "Hypixel takes 5 terminal clicks per 10 server ticks; one it would drop isn't sent.").withDependency { solverDrop }
    val instantGui by BooleanSetting("Open GUI Instantly", false, desc = "A blank screen as soon as you click a terminal; the slots fill in as Hypixel sends them.").withDependency { solverDrop }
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

    // ------------------------------------------------------------------ Times
    private val timesDrop by DropdownSetting("Times", false, desc = "Terminal times and section splits.")
    val times by BooleanSetting("Enable Times", true, desc = "Times terminals and sections.").withDependency { timesDrop }
    val chatTimes by BooleanSetting("Chat Times", true, desc = "Each terminal's time and PB in chat.").withDependency { timesDrop }
    val sectionSplits by BooleanSetting("Section Splits", true, desc = "Section times on the completion lines, and every section's when terms end.").withDependency { timesDrop }
    val realTime by BooleanSetting("Real Time", true, desc = "Real time instead of server ticks.").withDependency { timesDrop }
    val twoDecimals by BooleanSetting("Two Decimals", false, desc = "Times as 5.12s, not 5.123s (PBs stay exact).").withDependency { timesDrop }
    private val resetPbs by ActionSetting("Reset PBs", desc = "Resets the terminal PBs.") {
        terminalPBs.reset()
        modMessage("§6Terminal PBs §fhave been reset.")
    }.withDependency { timesDrop }

    // ------------------------------------------------------------------ Progress
    private val progressDrop by DropdownSetting("Progress", false, desc = "Teammates' terminals and Simon Says as they do them.")
    val progress by BooleanSetting("Enable Progress", true, desc = "Shows teammates' terminal and Simon Says progress (shared over the party link).").withDependency { progressDrop }
    val progressLabels by BooleanSetting("Terminal Labels", true, desc = "Over each terminal a teammate has open: who, and the countdown.").withDependency { progressDrop }
    val progressLabelSize by NumberSetting("Label Size", 1.5f, 0.5..4.0, 0.1f, desc = "Size of the terminal labels.").withDependency { progressDrop }
    val progressChatMelody by BooleanSetting("Chat Melody", true, desc = "Teammates who only post melody progress in party chat get a row too.").withDependency { progressDrop }
    val progressCountdown by BooleanSetting("Countdown", true, desc = "A countdown to when each should be done, from ADR history.").withDependency { progressDrop }
    private val termProgressHud by HUD("Terminal Progress", "Each teammate on a terminal: name, progress and countdown.", true, 10, 200, 1f) { TermProgress.drawTerms(this, it) }
    private val ssProgressHud by HUD("Simon Says Progress", "Who's on Simon Says, how far and the countdown.", true, 10, 250, 1f) { TermProgress.drawSs(this, it) }

    // ------------------------------------------------------------------ Sounds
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
    val melodySound = createSoundSettings("Melody Alert Sound", "block.note_block.pling") { soundsDrop && melodyAlert }

    // ------------------------------------------------------------------ Status
    private val statusDrop by DropdownSetting("Status", false, desc = "Inactive terminals, devices and levers, and section progress.")
    val status by BooleanSetting("Enable Status", false, desc = "Marks what's left in P3 and counts each section.").withDependency { statusDrop }
    private val termInfoHud by HUD("Term Info", "The section's terms, levers, device and gate.", true, 10, 10, 1f) { TermStatus.drawInfo(this, it) }
    private val currentSectionHud by HUD("Current Section", "The terminal section you're on.", true, 900, 520, 1f) { TermStatus.drawSection(this, it) }
    private val sectionProgressHud by HUD("Section Progress", "The current section's tasks done.", true, 420, 180, 3.6f) { TermStatus.drawProgress(this, it) }
    val colorProgress by BooleanSetting("Color Progress", true, desc = "Section progress goes red, yellow, green, gold as it fills.").withDependency { statusDrop }
    val waypoints by BooleanSetting("Waypoints", true, desc = "Marks inactive terminals, devices and levers in the world.").withDependency { statusDrop }
    val waypointsFor by SelectorSetting("Waypoints For", TermStatus.Show.All, desc = "Which inactive ones to mark.").withDependency { statusDrop && waypoints }
    val waypointStyle by SelectorSetting("Waypoint Style", TermStatus.Look.Full, desc = "How they're drawn.").withDependency { statusDrop && waypoints }
    val waypointColor by ColorSetting("Waypoint Color", Colors.MINECRAFT_YELLOW, true, desc = "Waypoint color.").withDependency { statusDrop && waypoints }
    val waypointsThroughWalls by BooleanSetting("Waypoints Through Walls", true, desc = "Waypoints show through walls.").withDependency { statusDrop && waypoints }
    val waypointNumbers by BooleanSetting("Terminal Numbers", false, desc = "Each terminal's number on its waypoint: 1 is nearest the section's entrance.").withDependency { statusDrop && waypoints }
    val hideDefaultNames by BooleanSetting("Hide Default Names", true, desc = "Hides Hypixel's names over inactive ones.").withDependency { statusDrop }

    // ------------------------------------------------------------------ Gate Warning
    private val gateDrop by DropdownSetting("Gate Warning", false, desc = "A warning when a section is nearly done and its gate is still up.")
    val gateWarning by BooleanSetting("Enable Gate Warning", true, desc = "Warns in sections 1-3 when the gate isn't blown near the end.").withDependency { gateDrop }
    val gateWarningLeft by NumberSetting("Tasks Left", 2, 1..6, 1, desc = "Warns with this many tasks left (2: 5/7, 6/8).").withDependency { gateDrop }
    val gateWarningTime by NumberSetting("Warning Duration", 3f, 0.5..10.0, 0.5, desc = "How long it shows, unless the gate goes first.", unit = "s").withDependency { gateDrop }
    private val gateWarningHud by HUD("Gate Warning HUD", "The gate warning text.", true, 400, 150, 2f) { GateWarning.draw(this, it) }
    val gateWarningSound by BooleanSetting("Gate Warning Sound", true, desc = "A sound with the warning.").withDependency { gateDrop }
    val gateSound = createSoundSettings("Gate Sound", "block.note_block.pling") { gateDrop && gateWarningSound }

    // ------------------------------------------------------------------ Done Warning
    private val doneDrop by DropdownSetting("Done Warning", false, desc = "A warning when a chosen terminal is done (needs that teammate on ADM).")
    val doneWarning by BooleanSetting("Enable Done Warning", false, desc = "Warns when the terminal picked for a section is done.").withDependency { doneDrop }
    private val doneS1 by SelectorSetting("Section 1", TermDoneWarning.Pick.Off, "Which section 1 terminal.", TermDoneWarning.Pick.entries - TermDoneWarning.Pick.T5).withDependency { doneDrop }
    private val doneS2 by SelectorSetting("Section 2", TermDoneWarning.Pick.Off, "Which section 2 terminal.").withDependency { doneDrop }
    private val doneS3 by SelectorSetting("Section 3", TermDoneWarning.Pick.Off, "Which section 3 terminal.", TermDoneWarning.Pick.entries - TermDoneWarning.Pick.T5).withDependency { doneDrop }
    private val doneS4 by SelectorSetting("Section 4", TermDoneWarning.Pick.Off, "Which section 4 terminal.", TermDoneWarning.Pick.entries - TermDoneWarning.Pick.T5).withDependency { doneDrop }
    val doneWarningTime by NumberSetting("Done Warning Duration", 2f, 0.5..10.0, 0.5, desc = "How long it shows.", unit = "s").withDependency { doneDrop }
    private val doneWarningHud by HUD("Done Warning HUD", "The terminal done warning text.", false, 400, 170, 2f) { TermDoneWarning.draw(this, it) }
    val doneWarningSound by BooleanSetting("Done Warning Sound", true, desc = "A sound with the warning.").withDependency { doneDrop }
    val doneSound = createSoundSettings("Done Sound", "block.note_block.pling") { doneDrop && doneWarningSound }

    // ------------------------------------------------------------------ Last Warning
    private val lastDrop by DropdownSetting("Last Warning", false, desc = "A warning saying which terminal or device is the section's last.")
    val lastWarning by BooleanSetting("Enable Last Warning", false, desc = "Names the last terminal or device left in a section (levers aside).").withDependency { lastDrop }
    val lastWarningTime by NumberSetting("Last Warning Duration", 3f, 0.5..10.0, 0.5, desc = "How long it shows, unless it's done first.", unit = "s").withDependency { lastDrop }
    private val lastWarningHud by HUD("Last Warning HUD", "The last terminal or device text.", false, 400, 190, 2f) { LastWarning.draw(this, it) }
    val lastWarningSound by BooleanSetting("Last Warning Sound", true, desc = "A sound with the warning.").withDependency { lastDrop }
    val lastSound = createSoundSettings("Last Sound", "block.note_block.pling") { lastDrop && lastWarningSound }

    /** Whether Open GUI Instantly is set to skip terminal [n] of [section]. */
    fun instantSkips(section: Int, n: Int): Boolean {
        val list = when (section) { 1 -> instantOffS1; 2 -> instantOffS2; 3 -> instantOffS3; 4 -> instantOffS4; else -> return false }
        return list.split(',', ' ').any { it.trim().removePrefix("T").removePrefix("t").toIntOrNull() == n }
    }

    fun donePick(section: Int) = when (section) { 1 -> doneS1; 2 -> doneS2; 3 -> doneS3; 4 -> doneS4; else -> TermDoneWarning.Pick.Off }

    // ------------------------------------------------------------------ Titles
    private val titlesDrop by DropdownSetting("Titles", false, desc = "Custom completion titles.")
    val titles by BooleanSetting("Enable Titles", false, desc = "Replaces Hypixel's terminal, lever and device titles.").withDependency { titlesDrop }
    val selfOnly by BooleanSetting("Self Only", false, desc = "Only your own.").withDependency { titlesDrop }
    val hideOthers by BooleanSetting("Hide Others", false, desc = "Hides teammates' titles, keeps your own.").withDependency { titlesDrop }
    val hideAtPre4 by BooleanSetting("Hide At Pre4", false, desc = "No titles while standing on the 4th device.").withDependency { titlesDrop }
    val hideAtSs by BooleanSetting("Hide At SS", false, desc = "No titles while at Simon Says.").withDependency { titlesDrop }
    val titleDuration by NumberSetting("Title Duration", 20, 5..100, 5, desc = "How long a title stays.", unit = " ticks").withDependency { titlesDrop }
    val useSubtitle by BooleanSetting("Use Subtitle", true, desc = "As a subtitle instead of a title.").withDependency { titlesDrop }
    val replaceTerminal by BooleanSetting("Replace Terminal", true, desc = "Terminal titles.").withDependency { titlesDrop }
    val replaceLever by BooleanSetting("Replace Lever", true, desc = "Lever titles.").withDependency { titlesDrop }
    val replaceDevice by BooleanSetting("Replace Device", true, desc = "Device titles.").withDependency { titlesDrop }
    val replaceGate by BooleanSetting("Replace Gate", false, desc = "The gate's destroyed and opening titles.").withDependency { titlesDrop }
    val phaseDone by BooleanSetting("Phase Done", false, desc = "The title that finishes a section reads Phase Done.").withDependency { titlesDrop }
    val progressColor by BooleanSetting("Progress Color", false, desc = "{current} goes red, yellow, green as the section fills.").withDependency { titlesDrop }
    val customTitle by StringSetting("Custom Title", "&6{name} &8[&c{current}&8/&a{total}&8]", 128,
        "{name}, {class}, {action}, {type}, {current}, {total}; & color codes.", placeholder = "&6{name} &8[&c{current}&8/&a{total}&8]").withDependency { titlesDrop }

    // ------------------------------------------------------------------ Hitboxes
    private val hitboxesDrop by DropdownSetting("Hitboxes", false, desc = "Each terminal's clickable box.")
    val hitboxes by BooleanSetting("Enable Hitboxes", true, desc = "Outlines each P3 terminal's clickable box while terminals run.").withDependency { hitboxesDrop }
    val aimColor by ColorSetting("Section Aiming", Color(0, 255, 0, 1f), true, desc = "This section's, crosshair on it.").withDependency { hitboxesDrop }
    val readyColor by ColorSetting("Section In Range", Color(0, 140, 0, 1f), true, desc = "This section's, in reach.").withDependency { hitboxesDrop }
    val farColor by ColorSetting("Section Out Of Range", Color(255, 255, 0, 1f), true, desc = "This section's, out of reach.").withDependency { hitboxesDrop }
    val idleAimColor by ColorSetting("Other Section Aiming", Color(255, 0, 0, 1f), true, desc = "Another section's, crosshair on it.").withDependency { hitboxesDrop }
    val idleNearColor by ColorSetting("Other Section In Range", Color(140, 0, 0, 1f), true, desc = "Another section's, in reach.").withDependency { hitboxesDrop }
    val idleColor by ColorSetting("Other Section Out Of Range", Color(255, 128, 0, 1f), true, desc = "Another section's, out of reach.").withDependency { hitboxesDrop }
    val hitboxFill by BooleanSetting("Terminal Fill", false, desc = "Fills the boxes faintly.").withDependency { hitboxesDrop }
    val hitboxWalls by BooleanSetting("Terminals Through Walls", true, desc = "Drawn over blocks in the way.").withDependency { hitboxesDrop }

    // ------------------------------------------------------------------ Simulator
    private val simDrop by DropdownSetting("Simulator", false, desc = "The terminal simulator (/termsim).")
    val simPing by NumberSetting("Simulator Ping", 0, 0..500, 10, desc = "Delay before the simulator answers a click.", unit = "ms").withDependency { simDrop }
    val hoverTerms by BooleanSetting("Hover Terms", false, desc = "Hovering the slot to click clicks it (simulator only).").withDependency { simDrop }
    private val openSim by ActionSetting("Open Simulator", desc = "Opens the simulator.") { TermSimulator.open() }.withDependency { simDrop }
    private val simKey by KeybindSetting("Simulator Key", InputConstants.UNKNOWN, "Opens the simulator.").onPress { TermSimulator.open() }.withDependency { simDrop }

    val terminalPBs = PersonalBest(this, "TerminalPBs")
    val termSimPBs = PersonalBest(this, "TermsimPBs")

    val solverOn get() = enabled && solver
    val timesOn get() = enabled && times
    val progressOn get() = enabled && progress
    val soundsOn get() = enabled && sounds
    val mutesClicks get() = enabled && muteClicks
    val statusOn get() = enabled && status
    val titlesOn get() = enabled && titles
    val gateWarningOn get() = enabled && gateWarning
    val doneWarningOn get() = enabled && doneWarning
    val lastWarningOn get() = enabled && lastWarning
    val hitboxesOn get() = enabled && hitboxes

    @JvmStatic
    fun hidesTerminalNumbers(): Boolean = enabled && hideNumbers

    /** Only the terminal's own slots: the inventory below keeps its stack sizes. */
    @JvmStatic
    fun hidesTerminalNumber(slot: Slot): Boolean {
        if (!hidesTerminalNumbers()) return false
        val term = TerminalUtils.currentTerm ?: return false
        return term.type == TerminalTypes.NUMBERS && slot.index < term.type.windowSize && !showsTerminalNumber(slot.index, term.solution)
    }

    /** Whether [slotIndex] is one of the next Show Next Numbers clicks in [solution]. */
    @JvmStatic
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

    fun install() {
        TerminalUtils.install()
        P3Terminals.install()
        TermSolver.install()
        ClickLimit.install()
        TermTimes.install()
        TermSounds.install()
        TermStatus.install()
        GateWarning.install()
        TermDoneWarning.install()
        LastWarning.install()
        TermProgress.install()
        TerminalHitboxes.install()
        InstantGui.install()
        TermKeys.install()
    }
}
