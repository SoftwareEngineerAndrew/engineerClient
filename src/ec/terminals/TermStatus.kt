package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import adm.ec.events.core.GateState
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.practice.TermInfo
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.utils.Colors
import adm.ec.utils.addVec
import adm.ec.utils.containsOneOf
import adm.ec.utils.render.*
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner

object TermStatus {
    enum class Show(private val label: String, val terminals: Boolean, val devices: Boolean, val levers: Boolean) {
        All("All", true, true, true),
        TermsAndLevers("Terms & Levers", true, false, true),
        Terminals("Terminals", true, false, false),
        Devices("Devices", false, true, false),
        Levers("Levers", false, false, true);
        override fun toString() = label
    }

    enum class Look(private val label: String, val box: Boolean, val text: Boolean, val beacon: Boolean) {
        Full("Box, Text & Beacon", true, true, true),
        BoxText("Box & Text", true, true, false),
        Box("Box", true, false, false),
        Text("Text", false, true, false);
        override fun toString() = label
    }

    private enum class Kind(val label: String?) {
        Terminal("Terminal"), Device("Device"), Lever("Lever"), Other(null);

        val shown get() = when (this) {
            Terminal -> TerminalSection.waypointsFor.terminals
            Device -> TerminalSection.waypointsFor.devices
            Lever -> TerminalSection.waypointsFor.levers
            Other -> false
        }

        companion object {
            fun entryOf(rawName: String): StationEntry? {
                val name = adm.line.TextPlain.strip(rawName).trim()
                return when (name) {
                    "Inactive Terminal" -> StationEntry(Terminal, active = false)
                    "Terminal Active" -> StationEntry(Terminal, active = true)
                    "Inactive" -> StationEntry(Device, active = false)
                    "Active" -> StationEntry(Device, active = true)
                    "Not Activated" -> StationEntry(Lever, active = false)
                    "Activated" -> StationEntry(Lever, active = true)
                    else -> if (name.containsOneOf("Inactive", "Not Activated", "CLICK HERE", ignoreCase = true)) StationEntry(Other, active = false) else null
                }
            }
        }
    }

    private data class StationEntry(val kind: Kind, val active: Boolean)

    private val tracked = hashMapOf<ArmorStand, StationEntry>()
    private var firstInSection = false
    private var shouldRender = false
    private var lastCompleted = 0
    private var device = false
    private var terminals = 0
    private var levers = 0
    private var wasOn = false
    private var namesHidden = false

    private val EXAMPLE_INFO = TermInfo.SectionInfo(1, 0, 0, 4, false, false)

    fun drawInfo(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val info = if (example) TermInfo.sectionInfo() ?: EXAMPLE_INFO
        else if (!TerminalSection.enabled) return 0 to 0
        else TermInfo.sectionInfo() ?: return 0 to 0
        val width = g.textDim("§6Levers ${if (info.levers >= 2) "§a" else "§c"}${info.levers}§8/§a2", 0, 0, Colors.WHITE).first
        val needed = info.terminalsNeeded
        g.text("§6Terms ${if (info.terminals >= needed) "§a" else "§c"}${info.terminals}§8/§a$needed", 0, 9, Colors.WHITE)
        g.text("§6Device ${if (info.device) "§a✔" else "§c✘"}", 0, 18, Colors.WHITE)
        g.text("§6Gate ${if (info.gate) "§a✔" else "§c✘"}", 0, 27, Colors.WHITE)
        return width to 36
    }

    fun drawSection(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val n = if (example) 1 else if (!TerminalSection.enabled) return 0 to 0 else TermInfo.sectionNumber() ?: return 0 to 0
        return g.line("§5Section: §f$n")
    }

    private fun fallbackProgress(): Pair<Int, Int>? {
        if (DungeonUtils.getF7Phase() != M7Phases.P3 && !P3Progress.running) return null
        val done = terminals + levers + (if (device) 1 else 0)
        val total = if (P3Progress.section == 2) 8 else 7
        return done to total
    }

    fun drawProgress(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val (done, total) = if (example) 3 to 7
            else if (!TerminalSection.enabled) return 0 to 0
            else TermInfo.sectionProgress() ?: fallbackProgress() ?: return 0 to 0
        if (!TerminalSection.colorProgress) return g.line("§a(§c$done§a/$total)")
        val c = when {
            done >= total -> "§6§l"
            total - done == 1 -> "§a"
            done >= 3 -> "§e"
            else -> "§c"
        }
        return g.line("§f($c$done§f/§a$total§f)")
    }

    fun infoHash(): Long = infoHash(TerminalSection.enabled)

    fun sectionHash(): Long = sectionHash(TerminalSection.enabled)

    fun progressHash(): Long = progressHash(TerminalSection.enabled, TerminalSection.colorProgress)

    internal fun infoHash(enabled: Boolean): Long = if (!enabled) 0L else TermInfo.infoHash()

    internal fun sectionHash(enabled: Boolean): Long = if (!enabled) 0L else TermInfo.sectionNumber()?.toLong() ?: 0L

    internal fun progressHash(enabled: Boolean, colorProgress: Boolean): Long {
        if (!enabled) return 0L
        val h = TermInfo.progressHash(colorProgress)
        if (h != 0L) return h
        val (done, total) = fallbackProgress() ?: return 0L
        return ((done.toLong() shl 16) or (total.toLong() shl 8) or (if (colorProgress) 2L else 1L))
    }

    private fun GuiGraphicsExtractor.line(s: String): Pair<Int, Int> {
        text(s, 0, 0, Colors.WHITE, true)
        return mc.font.width(s) to 9
    }

    fun install() {
        // counts tracked through F7 boss even w/ Status off -> enabling mid-P3 correct
        listen({ TerminalSection.statusOn || (DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7) }, { shouldRender = false; resetState() }) {
            on<P3Progress.Done> {
                val completed = task.done.also { if (it == 1) firstInSection = true }
                when (task.kind) {
                    P3Progress.Kind.Lever -> levers++
                    P3Progress.Kind.Terminal -> terminals++
                    P3Progress.Kind.Device -> if (!firstInSection || lastCompleted != completed) device = true
                }
                lastCompleted = completed
            }
            on<P3Progress.SectionEnd> { if (section < 4) newSection() }
            on<P3Progress.Start> { shouldRender = true; resetState() }
            on<P3Progress.Core> { clearTracked(); shouldRender = false; resetState() }

            on<LevelEvent.Load> { clearTracked(); shouldRender = false; resetState() }
        }
        Live.listen({ TerminalSection.statusOn && P3Terminals.inF7Boss() }, ::off) {
            on<EntityEvent.SetData>(gate = GateState.F7) {
                val stand = entity as? ArmorStand ?: return@on
                if (DungeonUtils.getF7Phase() == M7Phases.P3) track(stand)
            }
            on<EntityEvent.Remove> {
                val stand = entity as? ArmorStand ?: return@on
                tracked.remove(stand)
                stand.isCustomNameVisible = true
            }

            on<RenderExtractEvent> {
                val f7Phase = DungeonUtils.getF7Phase()
                val bossPhase = F7Boss.phase
                if (f7Phase != M7Phases.P3 || bossPhase == M7Phases.P1 || bossPhase == M7Phases.P2 || bossPhase == M7Phases.P4 || bossPhase == M7Phases.P5) {
                    if (tracked.isNotEmpty()) clearTracked()
                    return@on
                }
                if (!wasOn) {
                    wasOn = true
                    // stands named while Status off were never tracked
                    mc.level?.entitiesForRendering()?.forEach { (it as? ArmorStand)?.let(::track) }
                }
                if (tracked.isEmpty()) return@on
                val hide = TerminalSection.hideDefaultNames
                if (hide != namesHidden) {
                    namesHidden = hide
                    for (stand in tracked.keys) stand.isCustomNameVisible = !hide
                }
                if (!TerminalSection.waypoints) return@on
                val depth = !TerminalSection.waypointsThroughWalls
                val showDone = TerminalSection.showDoneTerminals
                val showLever = TerminalSection.showLeverState
                val showOthers = TerminalSection.showOtherSections
                val live = if (showOthers) 0 else P3Terminals.liveSection()
                val look = TerminalSection.waypointStyle
                fun visibleStand(stand: ArmorStand, entry: StationEntry): Boolean {
                    val kind = entry.kind
                    if (kind.label == null || !kind.shown) return false
                    if (kind == Kind.Lever && !showLever && entry.active) return false
                    if (kind != Kind.Lever && entry.active && !showDone) return false
                    if (!showOthers && kind == Kind.Terminal && live in 1..4) {
                        val idx = P3Terminals.of(stand)
                        if (idx >= 0 && P3Terminals.all[idx].section != live) return false
                    }
                    return true
                }
                // retained waypoint boxes (World Overlays)
                boxLayer.drawContent(this) { batch ->
                    if (!look.box) return@drawContent
                    tracked.forEach { (stand, entry) ->
                        if (!visibleStand(stand, entry)) return@forEach
                        val kind = entry.kind
                        val col = when {
                            kind == Kind.Lever -> if (entry.active) TerminalSection.leverOnColor else TerminalSection.leverOffColor
                            entry.active -> TerminalSection.doneColor
                            else -> TerminalSection.waypointColor
                        }
                        val box = if (kind == Kind.Lever) AABB.unitCubeFromLowerCorner(stand.position().addVec(-0.5, z = -0.5)) else stand.boundingBox
                        batch.outline(box, col, depth = depth)
                    }
                }
                tracked.forEach { (stand, entry) ->
                    if (!visibleStand(stand, entry)) return@forEach
                    val kind = entry.kind
                    val baseLabel = kind.label!!
                    val col = when {
                        kind == Kind.Lever -> if (entry.active) TerminalSection.leverOnColor else TerminalSection.leverOffColor
                        entry.active -> TerminalSection.doneColor
                        else -> TerminalSection.waypointColor
                    }
                    val n = if (TerminalSection.waypointNumbers && kind == Kind.Terminal) P3Terminals.of(stand) else -1
                    val number = if (n >= 0) P3Terminals.all[n].label.removePrefix("T") else null
                    val label = when {
                        kind == Kind.Lever && showLever -> if (entry.active) "§aLever ON" else "§cLever OFF"
                        entry.active && kind == Kind.Terminal -> if (number != null) "§aT$number ✔" else "§a✔ Done"
                        entry.active && kind == Kind.Device -> "§aDevice ✔"
                        kind == Kind.Terminal && number != null -> if (look.text) "§e$baseLabel $number" else "§e$number"
                        else -> "§e$baseLabel"
                    }
                    if (look.text || number != null || kind == Kind.Lever) {
                        drawText(label, stand.position().addVec(y = 2.0), 1.35f, depth)
                    }
                    if (look.beacon && !entry.active) drawBeaconBeam(stand.blockPosition(), col)
                }
            }
        }
    }

    private object Live

    private val boxLayer = OverlayLayer(OverlayOwner.TERM_STATUS, "waypoints")

    private fun clearTracked() {
        if (namesHidden || TerminalSection.hideDefaultNames) for (stand in tracked.keys) stand.isCustomNameVisible = true
        tracked.clear()
    }

    private fun off() {
        clearTracked()
        namesHidden = false
        wasOn = false
    }

    private fun track(stand: ArmorStand) {
        val entry = Kind.entryOf(stand.name.string) ?: run {
            if (tracked.remove(stand) != null) stand.isCustomNameVisible = true
            return
        }
        tracked[stand] = entry
        if (TerminalSection.hideDefaultNames) stand.isCustomNameVisible = false
    }

    private fun resetState() {
        newSection(); lastCompleted = 0
    }

    private fun newSection() {
        firstInSection = false; device = false; terminals = 0; levers = 0
    }
}
