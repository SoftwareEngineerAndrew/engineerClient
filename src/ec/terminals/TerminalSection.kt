package com.engineerclient.terminals

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.*
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.PersonalBest
import adm.ec.utils.createSoundSettings
import adm.ec.utils.modMessage
import com.engineerclient.party.TermProgress
import com.engineerclient.terminals.roles.StackClass
import com.engineerclient.terminals.roles.StackSet

object TerminalSection : Module(
    name = "Terminal Section",
    key = null,
    category = Category.custom("Engineer Client", 860, 10),
    description = "Floor 7 P3 terminal section: progress, status, times, gate/done warnings, titles, and hitboxes.",
    toggled = true,
) {
    private val timesDrop by DropdownSetting("Times", false, desc = "Terminal times and section splits.")
    val times by BooleanSetting("Enable Times", true, desc = "Times terminals and sections.").withDependency { timesDrop }
    val chatTimes by BooleanSetting("Chat Times", true, desc = "Each terminal's time and PB in chat.").withDependency { timesDrop }
    val sectionSplits by BooleanSetting("Section Splits", true, desc = "Section times on the completion lines, and every section's when terms end.").withDependency { timesDrop }
    val realTime by BooleanSetting("Real Time", true, desc = "Real time instead of server ticks.").withDependency { timesDrop }
    val twoDecimals by BooleanSetting("Two Decimals", false, desc = "Times as 5.12s, not 5.123s (PBs stay exact).").withDependency { timesDrop }
    private val resetPbs by ActionSetting("Reset PBs", desc = "Resets the terminal PBs.") {
        terminalPBs.clear()
        modMessage("§6Terminal PBs §fhave been reset.")
    }.withDependency { timesDrop }

    private val progressDrop by DropdownSetting("Progress", false, desc = "Teammates' terminals and Simon Says as they do them.")
    val progress by BooleanSetting("Enable Progress", true, desc = "Shows teammates' terminal and Simon Says progress (shared over the party link).").withDependency { progressDrop }
    val progressLabels by BooleanSetting("Terminal Labels", true, desc = "Over each terminal a teammate has open: who, and the countdown.").withDependency { progressDrop }
    val progressLabelSize by NumberSetting("Label Size", 1.5f, 0.5..4.0, 0.1f, desc = "Size of the terminal labels.").withDependency { progressDrop }
    val progressChatMelody by BooleanSetting("Chat Melody", true, desc = "Teammates who only post melody progress in party chat get a row too.").withDependency { progressDrop }
    val progressCountdown by BooleanSetting("Countdown", true, desc = "A countdown to when each should be done, from ADR history.").withDependency { progressDrop }
    private val termProgressHud by HUD("Terminal Progress", "Each teammate on a terminal: name, progress and countdown.", true, 10, 200, 1f) { TermProgress.drawTerms(this, it) }
        .withStateHash(p3TickWhile { progressOn && TermProgress.hasTermRows() })
        .withActiveWhen { progress }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { progressDrop }
    private val ssProgressHud by HUD("Simon Says Progress", "Who's on Simon Says, how far and the countdown.", true, 10, 250, 1f) { TermProgress.drawSs(this, it) }
        .withStateHash(p3TickWhile { progressOn && TermProgress.hasSs() })
        .withActiveWhen { progress }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { progressDrop }

    private val statusDrop by DropdownSetting("Status", false, desc = "Inactive/active terminals, devices and levers, and section progress.")
    val status by BooleanSetting("Enable Status", true, desc = "Marks what's done/left in P3 and counts each section.").withDependency { statusDrop }
    private val termInfoHud by HUD("Term Info", "The section's terms, levers, device and gate.", true, 10, 10, 1f) { TermStatus.drawInfo(this, it) }
        .withStateHash(p3Hash { TermStatus.infoHash() })
        .withActiveWhen { status }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { statusDrop }
    private val currentSectionHud by HUD("Current Section", "The terminal section you're on.", true, 900, 520, 1f) { TermStatus.drawSection(this, it) }
        .withStateHash(p3Hash { TermStatus.sectionHash() })
        .withActiveWhen { status }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { statusDrop }
    private val sectionProgressHud by HUD("Section Progress", "The current section's tasks done.", true, 420, 180, 3.6f) { TermStatus.drawProgress(this, it) }
        .withStateHash(p3Hash { TermStatus.progressHash() })
        .withActiveWhen { status }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { statusDrop }
    val colorProgress by BooleanSetting("Color Progress", true, desc = "Section progress goes red, yellow, green, gold as it fills.").withDependency { statusDrop }
    val waypoints by BooleanSetting("Waypoints", true, desc = "Marks terminals, devices and levers in the world.").withDependency { statusDrop }
    val waypointsFor by SelectorSetting("Waypoints For", TermStatus.Show.All, desc = "Which P3 stations to mark.").withDependency { statusDrop && waypoints }
    val waypointStyle by SelectorSetting("Waypoint Style", TermStatus.Look.BoxText, desc = "How they're drawn.").withDependency { statusDrop && waypoints }
    val waypointColor by ColorSetting("Waypoint Color", Colors.MINECRAFT_YELLOW, true, desc = "Undone terminal/device waypoint color.").withDependency { statusDrop && waypoints }
    val showDoneTerminals by BooleanSetting("Show Done Status", true, desc = "Marks completed terminals and devices in green so done vs undone is obvious.").withDependency { statusDrop && waypoints }
    val doneColor by ColorSetting("Done Color", Colors.MINECRAFT_GREEN, true, desc = "Color for completed terminals and devices.").withDependency { statusDrop && waypoints && showDoneTerminals }
    val showLeverState by BooleanSetting("Lever On/Off", true, desc = "Shows red Lever OFF / green Lever ON status boxes and labels in P3.").withDependency { statusDrop && waypoints }
    val leverOffColor by ColorSetting("Lever Off Color", Colors.MINECRAFT_RED, true, desc = "Color for inactive (OFF) levers.").withDependency { statusDrop && waypoints && showLeverState }
    val leverOnColor by ColorSetting("Lever On Color", Colors.MINECRAFT_GREEN, true, desc = "Color for activated (ON) levers.").withDependency { statusDrop && waypoints && showLeverState }
    val waypointsThroughWalls by BooleanSetting("Waypoints Through Walls", true, desc = "Waypoints show through walls.").withDependency { statusDrop && waypoints }
    val waypointNumbers by BooleanSetting("Terminal Numbers", true, desc = "Each terminal's number on its waypoint: 1 is nearest the section's entrance.").withDependency { statusDrop && waypoints }
    val hideDefaultNames by BooleanSetting("Hide Default Names", true, desc = "Hides Hypixel's names over P3 stations when replaced by clean status labels.").withDependency { statusDrop }

    private val gateDrop by DropdownSetting("Gate Warning", false, desc = "A warning when a section is nearly done and its gate is still up.")
    val gateWarning by BooleanSetting("Enable Gate Warning", true, desc = "Warns in sections 1-3 when the gate isn't blown near the end.").withDependency { gateDrop }
    val gateWarningLeft by NumberSetting("Tasks Left", 2, 1..6, 1, desc = "Warns with this many tasks left (2: 5/7, 6/8).").withDependency { gateDrop }
    val gateWarningTime by NumberSetting("Warning Duration", 3f, 0.5..10.0, 0.5, desc = "How long it shows, unless the gate goes first.", unit = "s").withDependency { gateDrop }
    private val gateWarningHud by HUD("Gate Warning HUD", "The gate warning text.", true, 400, 150, 2f) { GateWarning.draw(this, it) }
        .withStateHash(p3TickWhile { GateWarning.showing() })
        .withActiveWhen { gateWarning }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { gateDrop }
    val gateWarningSound by BooleanSetting("Gate Warning Sound", true, desc = "A sound with the warning.").withDependency { gateDrop }
    val gateSound = createSoundSettings("Gate Sound", "block.note_block.pling") { gateDrop && gateWarningSound }

    private val doneDrop by DropdownSetting("Done Warning", false, desc = "A warning when a chosen terminal is done (needs that teammate on ADM).")
    val doneWarning by BooleanSetting("Enable Done Warning", false, desc = "Warns when the terminal picked for a section is done.").withDependency { doneDrop }
    private val doneS1 by SelectorSetting("Section 1", TermDoneWarning.Pick.Off, TermDoneWarning.Pick.entries - TermDoneWarning.Pick.T5, desc = "Which section 1 terminal.").withDependency { doneDrop }
    private val doneS2 by SelectorSetting("Section 2", TermDoneWarning.Pick.Off, "Which section 2 terminal.").withDependency { doneDrop }
    private val doneS3 by SelectorSetting("Section 3", TermDoneWarning.Pick.Off, TermDoneWarning.Pick.entries - TermDoneWarning.Pick.T5, desc = "Which section 3 terminal.").withDependency { doneDrop }
    private val doneS4 by SelectorSetting("Section 4", TermDoneWarning.Pick.Off, TermDoneWarning.Pick.entries - TermDoneWarning.Pick.T5, desc = "Which section 4 terminal.").withDependency { doneDrop }
    val doneWarningTime by NumberSetting("Done Warning Duration", 2f, 0.5..10.0, 0.5, desc = "How long it shows.", unit = "s").withDependency { doneDrop }
    private val doneWarningHud by HUD("Done Warning HUD", "The terminal done warning text.", false, 400, 170, 2f) { TermDoneWarning.draw(this, it) }
        .withStateHash(p3TickWhile { TermDoneWarning.showing() })
        .withActiveWhen { doneWarning }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { doneDrop }
    val doneWarningSound by BooleanSetting("Done Warning Sound", true, desc = "A sound with the warning.").withDependency { doneDrop }
    val doneSound = createSoundSettings("Done Sound", "block.note_block.pling") { doneDrop && doneWarningSound }

    private val lastDrop by DropdownSetting("Last Warning", false, desc = "A warning saying which terminal or device is the section's last.")
    val lastWarning by BooleanSetting("Enable Last Warning", false, desc = "Names the last terminal or device left in a section (levers aside).").withDependency { lastDrop }
    val lastWarningTime by NumberSetting("Last Warning Duration", 3f, 0.5..10.0, 0.5, desc = "How long it shows, unless it's done first.", unit = "s").withDependency { lastDrop }
    private val lastWarningHud by HUD("Last Warning HUD", "The last terminal or device text.", false, 400, 190, 2f) { LastWarning.draw(this, it) }
        .withStateHash(p3TickWhile { LastWarning.showing() })
        .withActiveWhen { lastWarning }
        .withPhase(adm.kit.HudPhase.BOSS)
        .withDependency { lastDrop }
    val lastWarningSound by BooleanSetting("Last Warning Sound", true, desc = "A sound with the warning.").withDependency { lastDrop }
    val lastSound = createSoundSettings("Last Sound", "block.note_block.pling") { lastDrop && lastWarningSound }

    private fun inBossOrSim() = adm.ec.skyblock.DungeonUtils.inBoss || com.engineerclient.p3sim.P3Sim.inSim || com.engineerclient.dungeon.F7Boss.phase != adm.ec.skyblock.M7Phases.Unknown || com.engineerclient.practice.TermInfo.isActive()

    // Sampled at tick start like the old per-tick redraw, so shows/hides land on the same frames; 0 while it draws nothing.
    private fun p3TickWhile(shown: () -> Boolean) = com.engineerclient.hud.EngineerHudCache.oncePerTick {
        com.engineerclient.hud.EngineerHudCache.tickWhile(inBossOrSim() && shown())
    }

    // Output changes only with these values.
    private fun p3Hash(hash: () -> Long) = com.engineerclient.hud.EngineerHudCache.oncePerTick { if (inBossOrSim()) hash() else 0L }

    fun donePick(section: Int) = when (section) { 1 -> doneS1; 2 -> doneS2; 3 -> doneS3; 4 -> doneS4; else -> TermDoneWarning.Pick.Off }

    private val titlesDrop by DropdownSetting("Titles", false, desc = "Custom completion titles.")
    val titles by BooleanSetting("Enable Titles", false, desc = "Replaces Hypixel's terminal, lever and device titles.").withDependency { titlesDrop }
    val selfOnly by BooleanSetting("Self Only", false, desc = "Only your own.").withDependency { titlesDrop }
    val hideOthers by BooleanSetting("Hide Others", false, desc = "Hides teammates' titles, keeps your own.").withDependency { titlesDrop }
    val hideAtPre4 by BooleanSetting("Hide At Pre4", false, desc = "No titles on the 4th device but i4 Complete.").withDependency { titlesDrop }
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
        placeholder = "&6{name} &8[&c{current}&8/&a{total}&8]", desc = "{name}, {class}, {action}, {type}, {current}, {total}; & color codes.").withDependency { titlesDrop }

    private val stackDrop by DropdownSetting("Melody Stack", false, desc = "Tells you what to stack when melody lands on a terminal your role covers.")
    val stackAlert by BooleanSetting("Stack Alert", false, desc = "Alerts from your role once melody's terminal is known.").withDependency { stackDrop }
    val stackSet by SelectorSetting("Role Set", StackSet.PF, desc = "The roles to follow.").withDependency { stackDrop && stackAlert }
    val stackClass by SelectorSetting("Your Class", StackClass.Auto, desc = "Auto reads it from the tab list.").withDependency { stackDrop && stackAlert }
    val stackTitle by BooleanSetting("Stack Title", true, desc = "Shows what to stack.").withDependency { stackDrop && stackAlert }
    val stackSound by BooleanSetting("Stack Sound", true, desc = "Plays a sound with it.").withDependency { stackDrop && stackAlert }
    val stackRepeat by NumberSetting("Stack Repeat", 20, 0..40, 1, desc = "Again this often until it's done (0: once).", unit = " ticks").withDependency { stackDrop && stackAlert }
    val stackSoundSettings = createSoundSettings("Stack Alert Sound", "block.note_block.pling", 3.0f) { stackDrop && stackAlert && stackSound }

    private val hitboxesDrop by DropdownSetting("Hitboxes", false, desc = "Each terminal's clickable box.")
    val hitboxes by BooleanSetting("Enable Hitboxes", true, desc = "Outlines each P3 terminal's clickable box while terminals run.").withDependency { hitboxesDrop }
    val showOtherSections by BooleanSetting("Show Other Sections", false, desc = "Also outlines terminals belonging to future P3 sections.").withDependency { hitboxesDrop }
    val aimColor by ColorSetting("Section Aiming", Color(0, 255, 0, 1f), true, desc = "This section's, crosshair on it.").withDependency { hitboxesDrop }
    val readyColor by ColorSetting("Section In Range", Color(0, 140, 0, 1f), true, desc = "This section's, in reach.").withDependency { hitboxesDrop }
    val farColor by ColorSetting("Section Out Of Range", Color(255, 255, 0, 1f), true, desc = "This section's, out of reach.").withDependency { hitboxesDrop }
    val idleAimColor by ColorSetting("Other Section Aiming", Color(255, 0, 0, 1f), true, desc = "Another section's, crosshair on it.").withDependency { hitboxesDrop }
    val idleNearColor by ColorSetting("Other Section In Range", Color(140, 0, 0, 1f), true, desc = "Another section's, in reach.").withDependency { hitboxesDrop }
    val idleColor by ColorSetting("Other Section Out Of Range", Color(255, 128, 0, 1f), true, desc = "Another section's, out of reach.").withDependency { hitboxesDrop }
    val hitboxFill by BooleanSetting("Terminal Fill", false, desc = "Fills the boxes faintly.").withDependency { hitboxesDrop }
    val hitboxWalls by BooleanSetting("Terminals Through Walls", true, desc = "Drawn over blocks in the way.").withDependency { hitboxesDrop }
    val clickFlash by BooleanSetting("Click Flash", true, desc = "Flashes a box when you click it.").withDependency { hitboxesDrop }
    val clickFlashColor by ColorSetting("Click Flash Color", Color(255, 255, 255, 0.6f), true, desc = "Flash color.").withDependency { hitboxesDrop && clickFlash }
    val clickFlashTime by NumberSetting("Click Flash Duration", 150, 50..1000, 10, desc = "How long the flash fades over.", unit = "ms").withDependency { hitboxesDrop && clickFlash }
    val hitboxNumbers by BooleanSetting("Hitbox Numbers", false, desc = "Each terminal's number above its box: 1 is nearest the section's entrance.").withDependency { hitboxesDrop }
    val hitboxNumberSize by NumberSetting("Hitbox Number Size", 1.5f, 0.5..4.0, 0.25f, desc = "Size of the hitbox numbers.").withDependency { hitboxesDrop && hitboxNumbers }
    val tracer by BooleanSetting("Tracer", false, desc = "A line to your role's next terminal.").withDependency { hitboxesDrop }
    val tracerSet by SelectorSetting("Tracer Role Set", StackSet.PF, desc = "The roles to follow.").withDependency { hitboxesDrop && tracer }
    val tracerClass by SelectorSetting("Tracer Class", StackClass.Auto, desc = "Auto reads it from the tab list.").withDependency { hitboxesDrop && tracer }
    val tracerColor by ColorSetting("Tracer Color", Color(0, 255, 255, 1f), true, desc = "Tracer color.").withDependency { hitboxesDrop && tracer }

    val terminalPBs = PersonalBest(this, "TerminalPBs") { TermTimes.format(it) }

    val timesOn get() = enabled && times
    val progressOn get() = enabled && progress
    val statusOn get() = enabled && status
    val titlesOn get() = enabled && titles
    val pre4HideOn get() = enabled && hideAtPre4
    val ssHideOn get() = enabled && hideAtSs
    val gateWarningOn get() = enabled && gateWarning
    val doneWarningOn get() = enabled && doneWarning
    val lastWarningOn get() = enabled && lastWarning
    val hitboxesOn get() = enabled && hitboxes
    val tracerOn get() = enabled && tracer
    val stackAlertOn get() = enabled && stackAlert

    init {
        sectionProgressHud.enabled = true
    }

    // Called once from EngineerClient after Terminals.install (P3Terminals/TerminalUtils must exist).
    fun install() {
        TermTimes.install()
        TermStatus.install()
        GateWarning.install()
        TermDoneWarning.install()
        LastWarning.install()
        TermProgress.install()
        com.engineerclient.practice.TerminalHitboxes.install()
        adm.ec.events.core.SubscribeWhile.changed()
    }
}
